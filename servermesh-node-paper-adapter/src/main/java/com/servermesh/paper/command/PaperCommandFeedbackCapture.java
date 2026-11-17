package com.servermesh.paper.command;

import com.servermesh.common.player.PlayerCommandOutput;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/**
 * Creates Paper's native feedback-forwarding command sender without adding a compile-time dependency
 * on Paper server implementation classes.
 *
 * <p>Vanilla and modern Paper commands only accept sender implementations that Paper can convert to a
 * native command source. Paper's own {@code FeedbackForwardingSender} is explicitly supported by that
 * conversion path and forwards command feedback to a supplied Adventure component consumer.</p>
 */
public final class PaperCommandFeedbackCapture {
    private static final String FEEDBACK_SENDER_CLASS = "io.papermc.paper.commands.FeedbackForwardingSender";
    private static final GsonComponentSerializer JSON = GsonComponentSerializer.gson();
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();
    private static final int MAX_MESSAGES = 256;
    private static final int MAX_FALLBACK_CHARS = 8192;

    private PaperCommandFeedbackCapture() { }

    public static Session open() {
        CaptureBuffer buffer = new CaptureBuffer();
        CommandSender sender = createNativeSender(buffer::capture);
        return new Session(sender, buffer);
    }

    private static CommandSender createNativeSender(Consumer<? super Component> feedback) {
        Server server = Bukkit.getServer();
        if (server == null) {
            throw new IllegalStateException("Bukkit server is not available");
        }

        try {
            ClassLoader serverLoader = server.getClass().getClassLoader();
            Class<?> senderType = Class.forName(FEEDBACK_SENDER_CLASS, true, serverLoader);
            if (!CommandSender.class.isAssignableFrom(senderType)) {
                throw new IllegalStateException(FEEDBACK_SENDER_CLASS + " is not a Bukkit CommandSender");
            }

            Constructor<?> constructor = Arrays.stream(senderType.getConstructors())
                    .filter(candidate -> candidate.getParameterCount() == 2)
                    .filter(candidate -> Consumer.class.isAssignableFrom(candidate.getParameterTypes()[0]))
                    .filter(candidate -> candidate.getParameterTypes()[1].isInstance(server))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException(
                            "compatible " + FEEDBACK_SENDER_CLASS + " constructor was not found"));

            Object created = constructor.newInstance(feedback, server);
            return (CommandSender) created;
        } catch (ClassNotFoundException exception) {
            throw new IllegalStateException(
                    "Paper's native feedback command sender is unavailable; a compatible Paper server is required",
                    exception);
        } catch (InstantiationException | IllegalAccessException exception) {
            throw new IllegalStateException("could not create Paper's native feedback command sender", exception);
        } catch (InvocationTargetException exception) {
            Throwable cause = exception.getCause() == null ? exception : exception.getCause();
            throw new IllegalStateException("Paper rejected native feedback command sender creation: "
                    + safeMessage(cause), cause);
        }
    }

    private static String safeMessage(Throwable throwable) {
        if (throwable == null || throwable.getMessage() == null || throwable.getMessage().isBlank()) {
            return throwable == null ? "unknown error" : throwable.getClass().getSimpleName();
        }
        return throwable.getMessage();
    }

    public static final class Session {
        private final CommandSender sender;
        private final CaptureBuffer buffer;

        private Session(CommandSender sender, CaptureBuffer buffer) {
            this.sender = sender;
            this.buffer = buffer;
        }

        public CommandSender sender() {
            return sender;
        }

        public List<PlayerCommandOutput> outputSnapshot() {
            return buffer.outputSnapshot();
        }
    }

    private static final class CaptureBuffer {
        private final List<PlayerCommandOutput> output = new ArrayList<>();
        private boolean truncated;

        private void capture(Component component) {
            if (output.size() >= MAX_MESSAGES) {
                truncated = true;
                return;
            }

            Component safeComponent = component == null ? Component.empty() : component;
            String fallback;
            try {
                fallback = LEGACY.serialize(safeComponent);
            } catch (RuntimeException ignored) {
                fallback = "";
            }
            if (fallback.length() > MAX_FALLBACK_CHARS) {
                fallback = fallback.substring(0, MAX_FALLBACK_CHARS) + "...";
            }

            String json;
            try {
                json = JSON.serialize(safeComponent);
            } catch (RuntimeException ignored) {
                json = "";
            }
            output.add(new PlayerCommandOutput(json, fallback));
        }

        private List<PlayerCommandOutput> outputSnapshot() {
            List<PlayerCommandOutput> snapshot = new ArrayList<>(output);
            if (truncated) {
                while (snapshot.size() >= MAX_MESSAGES) {
                    snapshot.remove(snapshot.size() - 1);
                }
                Component warning = Component.text(
                        "[ServerMesh] Command output was truncated after " + MAX_MESSAGES + " messages.");
                snapshot.add(new PlayerCommandOutput(JSON.serialize(warning), LEGACY.serialize(warning)));
            }
            return List.copyOf(snapshot);
        }
    }
}
