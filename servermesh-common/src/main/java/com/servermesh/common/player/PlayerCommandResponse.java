package com.servermesh.common.player;

import java.util.List;

/** Result of dispatching a command on the authoritative Paper shard. */
public record PlayerCommandResponse(
        boolean ok,
        boolean dispatched,
        String message,
        List<PlayerCommandOutput> output
) {
    public PlayerCommandResponse {
        message = message == null ? "" : message;
        output = output == null ? List.of() : List.copyOf(output);
    }

    public static PlayerCommandResponse accepted(String message, boolean dispatched) {
        return accepted(message, dispatched, List.of());
    }

    public static PlayerCommandResponse accepted(String message,
                                                   boolean dispatched,
                                                   List<PlayerCommandOutput> output) {
        return new PlayerCommandResponse(true, dispatched, message, output);
    }

    public static PlayerCommandResponse fail(String message) {
        return new PlayerCommandResponse(false, false, message, List.of());
    }
}
