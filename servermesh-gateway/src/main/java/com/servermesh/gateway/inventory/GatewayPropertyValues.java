package com.servermesh.gateway.inventory;

/** Shared helpers for vanilla menu property values. */
public final class GatewayPropertyValues {
    private GatewayPropertyValues() {
    }

    public static short clampShort(int value) {
        if (value < Short.MIN_VALUE) {
            return Short.MIN_VALUE;
        }
        if (value > Short.MAX_VALUE) {
            return Short.MAX_VALUE;
        }
        return (short) value;
    }
}
