package com.servermesh.paper.command;

import com.servermesh.common.player.PlayerCommandOutput;
import com.servermesh.common.player.PlayerCommandResponse;

import org.bukkit.Bukkit;

import java.util.List;

/** Executes one allowlisted command through Paper's native feedback-forwarding console source. */
public final class PaperConsoleCommandBridge {
    private PaperConsoleCommandBridge() { }

    public static DispatchResult dispatch(String command, String username) {
        long startedNanos = System.nanoTime();
        try {
            PaperCommandFeedbackCapture.Session capture = PaperCommandFeedbackCapture.open();
            boolean dispatched = Bukkit.dispatchCommand(capture.sender(), command);
            List<PlayerCommandOutput> output = capture.outputSnapshot();
            long elapsedMillis = elapsedMillis(startedNanos);
            PlayerCommandResponse response = PlayerCommandResponse.accepted(
                    statusMessage(command, username, dispatched, output.size()),
                    dispatched,
                    output);
            return new DispatchResult(response, elapsedMillis);
        } catch (RuntimeException | LinkageError exception) {
            long elapsedMillis = elapsedMillis(startedNanos);
            String detail = safeMessage(exception);
            PlayerCommandResponse response = PlayerCommandResponse.fail(
                    "Paper could not execute /" + command + " through its native feedback sender: " + detail);
            return new DispatchResult(response, elapsedMillis);
        }
    }

    private static long elapsedMillis(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000L;
    }

    private static String safeMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    private static String statusMessage(String command,
                                        String username,
                                        boolean dispatched,
                                        int outputMessages) {
        if (!dispatched) {
            return "Paper did not find /" + command;
        }
        if (outputMessages == 0) {
            return "Paper executed /" + command + " via native feedback sender for " + username
                    + " but produced no output";
        }
        return "Paper executed /" + command + " via native feedback sender for " + username
                + " and returned " + outputMessages + " output message"
                + (outputMessages == 1 ? "" : "s");
    }

    public record DispatchResult(PlayerCommandResponse response, long elapsedMillis) { }
}
