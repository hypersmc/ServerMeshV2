package com.servermesh.common.protocol;

public record Ack(boolean ok, String message) {
    public static Ack ok(String message) {
        return new Ack(true, message);
    }

    public static Ack fail(String message) {
        return new Ack(false, message);
    }
}