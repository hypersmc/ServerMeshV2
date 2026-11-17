package com.servermesh.gateway.test;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

/** Atomic text and JSON persistence for guided validation reports. */
final class CoreGameplayReportStore {
    record SavedReport(Path textPath, Path jsonPath, Path latestTextPath, Path latestJsonPath) {
        String textDisplay() {
            return textPath.toString();
        }

        String jsonDisplay() {
            return jsonPath.toString();
        }
    }

    private static final DateTimeFormatter FILE_TIMESTAMP = DateTimeFormatter
            .ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.ROOT)
            .withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter DISPLAY_TIMESTAMP = DateTimeFormatter
            .ofPattern("yyyy-MM-dd HH:mm:ss z", Locale.ROOT)
            .withZone(ZoneId.systemDefault());

    private final ObjectMapper mapper = new ObjectMapper();
    private final Path directory;
    private final int keepPerPlayer;

    CoreGameplayReportStore(String directory, int keepPerPlayer) {
        this.directory = Path.of(directory == null || directory.isBlank() ? "test-reports" : directory);
        this.keepPerPlayer = Math.max(0, keepPerPlayer);
    }

    synchronized SavedReport save(CoreGameplayReport report) throws IOException {
        Files.createDirectories(directory);
        String stem = reportStem(report);
        Path textPath = directory.resolve(stem + ".txt");
        Path jsonPath = directory.resolve(stem + ".json");
        Path latestTextPath = directory.resolve("latest.txt");
        Path latestJsonPath = directory.resolve("latest.json");
        Path playerLatestTextPath = directory.resolve(safeFilePart(report.username()) + "-core-latest.txt");
        Path playerLatestJsonPath = directory.resolve(safeFilePart(report.username()) + "-core-latest.json");

        String text = renderText(report);
        String json = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(report) + System.lineSeparator();
        writeAtomically(textPath, text);
        writeAtomically(jsonPath, json);
        writeAtomically(latestTextPath, text);
        writeAtomically(latestJsonPath, json);
        writeAtomically(playerLatestTextPath, text);
        writeAtomically(playerLatestJsonPath, json);
        prune(report.username());
        return new SavedReport(textPath, jsonPath, latestTextPath, latestJsonPath);
    }

    synchronized List<Path> recentTextReports(int limit) {
        if (limit <= 0 || !Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(directory)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".txt"))
                    .filter(path -> !path.getFileName().toString().equals("latest.txt"))
                    .filter(path -> !path.getFileName().toString().endsWith("-core-latest.txt"))
                    .sorted(Comparator.comparing(this::lastModified).reversed())
                    .limit(limit)
                    .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    synchronized Optional<SavedReport> latest() {
        Path latestText = directory.resolve("latest.txt");
        Path latestJson = directory.resolve("latest.json");
        if (!Files.isRegularFile(latestText) && !Files.isRegularFile(latestJson)) {
            return Optional.empty();
        }
        return Optional.of(new SavedReport(latestText, latestJson, latestText, latestJson));
    }

    Path directory() {
        return directory;
    }

    private String reportStem(CoreGameplayReport report) {
        return safeFilePart(report.username()) + "-core-"
                + FILE_TIMESTAMP.format(Instant.ofEpochMilli(report.startedAtMillis()))
                + "-" + shortId(report.playerId());
    }

    private String renderText(CoreGameplayReport report) {
        StringBuilder text = new StringBuilder(4096);
        text.append("ServerMesh one-world core validation").append(System.lineSeparator());
        text.append("Player: ").append(report.username()).append(" (").append(report.playerId()).append(')')
                .append(System.lineSeparator());
        text.append("Suite: ").append(report.suite()).append(" version ").append(report.suiteVersion())
                .append(System.lineSeparator());
        text.append("Started: ").append(DISPLAY_TIMESTAMP.format(Instant.ofEpochMilli(report.startedAtMillis())))
                .append(System.lineSeparator());
        text.append("Updated: ").append(DISPLAY_TIMESTAMP.format(Instant.ofEpochMilli(report.updatedAtMillis())))
                .append(System.lineSeparator());
        if (report.completedAtMillis() != null) {
            text.append(report.cancelled() ? "Cancelled: " : "Completed: ")
                    .append(DISPLAY_TIMESTAMP.format(Instant.ofEpochMilli(report.completedAtMillis())))
                    .append(System.lineSeparator());
        }
        text.append("Checkpoint: ").append(nullToEmpty(report.checkpointReason())).append(System.lineSeparator());
        CoreGameplayReport.Counts counts = report.counts();
        text.append("Result: passed=").append(counts.passed())
                .append(" partial=").append(counts.partial())
                .append(" failed=").append(counts.failed())
                .append(" skipped=").append(counts.skipped())
                .append(" pending=").append(counts.pending())
                .append(System.lineSeparator());
        text.append("Current step: ").append(report.currentStepNumber()).append('/').append(report.totalSteps())
                .append(System.lineSeparator());
        if (report.runtime() != null) {
            text.append("Runtime: dimension=").append(nullToEmpty(report.runtime().dimension()))
                    .append(" authority=").append(nullToEmpty(report.runtime().authorityShard()))
                    .append(" authorityDimension=").append(nullToEmpty(report.runtime().authorityDimension()));
            if (report.runtime().position() != null) {
                CoreGameplayReport.Position pos = report.runtime().position();
                text.append(String.format(Locale.ROOT, " pos=%.2f %.2f %.2f", pos.x(), pos.y(), pos.z()));
            }
            text.append(System.lineSeparator());
            if (report.runtime().persistedState() != null && !report.runtime().persistedState().isBlank()) {
                text.append("Persisted: ").append(report.runtime().persistedState()).append(System.lineSeparator());
            }
            if (report.runtime().safeJoinStatus() != null && !report.runtime().safeJoinStatus().isBlank()) {
                text.append("Safe join: ").append(report.runtime().safeJoinStatus()).append(System.lineSeparator());
            }
        }
        text.append(System.lineSeparator());

        for (CoreGameplayReport.Step step : report.steps()) {
            text.append(String.format(Locale.ROOT, "%02d %-7s %s", step.number(), step.result(), step.title()))
                    .append(System.lineSeparator());
            if (step.note() != null && !step.note().isBlank()) {
                text.append("   ").append(step.note()).append(System.lineSeparator());
            }
            if (step.startState() != null) {
                text.append("   start: ").append(renderState(step.startState())).append(System.lineSeparator());
            }
            if (step.endState() != null) {
                text.append("   end:   ").append(renderState(step.endState())).append(System.lineSeparator());
            }
            if (step.details() != null && !step.details().isEmpty()) {
                for (var entry : step.details().entrySet()) {
                    text.append("   ").append(entry.getKey()).append(": ").append(entry.getValue())
                            .append(System.lineSeparator());
                }
            }
            text.append(System.lineSeparator());
        }
        return text.toString();
    }

    private String renderState(CoreGameplayReport.StepState state) {
        StringBuilder value = new StringBuilder();
        value.append("dimension=").append(nullToEmpty(state.dimension()))
                .append(" authority=").append(nullToEmpty(state.authorityShard()))
                .append(" authorityDimension=").append(nullToEmpty(state.authorityDimension()))
                .append(" mode=").append(nullToEmpty(state.gameMode()));
        if (state.position() != null) {
            value.append(String.format(Locale.ROOT, " pos=%.2f %.2f %.2f",
                    state.position().x(), state.position().y(), state.position().z()));
        }
        return value.toString();
    }

    private void prune(String username) {
        if (keepPerPlayer <= 0 || !Files.isDirectory(directory)) {
            return;
        }
        String prefix = safeFilePart(username) + "-core-";
        List<Path> textReports = new ArrayList<>();
        try (Stream<Path> stream = Files.list(directory)) {
            stream.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().startsWith(prefix))
                    .filter(path -> path.getFileName().toString().endsWith(".txt"))
                    .filter(path -> !path.getFileName().toString().endsWith("-core-latest.txt"))
                    .sorted(Comparator.comparing(this::lastModified).reversed())
                    .forEach(textReports::add);
        } catch (IOException ignored) {
            return;
        }
        for (int i = keepPerPlayer; i < textReports.size(); i++) {
            Path textPath = textReports.get(i);
            String fileName = textPath.getFileName().toString();
            Path jsonPath = textPath.resolveSibling(fileName.substring(0, fileName.length() - 4) + ".json");
            try {
                Files.deleteIfExists(textPath);
                Files.deleteIfExists(jsonPath);
            } catch (IOException e) {
                System.err.printf("[gateway] failed pruning core test report %s: %s%n", textPath, e.getMessage());
            }
        }
    }

    private void writeAtomically(Path target, String content) throws IOException {
        Path absolute = target.toAbsolutePath();
        Path parent = absolute.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = absolute.resolveSibling(absolute.getFileName() + ".tmp");
        Files.writeString(tmp, content, StandardCharsets.UTF_8);
        try {
            Files.move(tmp, absolute, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicMoveFailed) {
            Files.move(tmp, absolute, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private FileTime lastModified(Path path) {
        try {
            return Files.getLastModifiedTime(path);
        } catch (IOException e) {
            return FileTime.fromMillis(0L);
        }
    }

    private static String safeFilePart(String value) {
        if (value == null || value.isBlank()) {
            return "unknown-player";
        }
        String safe = value.replaceAll("[^A-Za-z0-9._-]", "_");
        return safe.isBlank() ? "unknown-player" : safe;
    }

    private static String shortId(String playerId) {
        if (playerId == null || playerId.isBlank()) {
            return "unknown";
        }
        String compact = playerId.replace("-", "");
        return compact.substring(0, Math.min(8, compact.length()));
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
