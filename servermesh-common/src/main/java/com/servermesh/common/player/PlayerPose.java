package com.servermesh.common.player;

public record PlayerPose(
        double x,
        double y,
        double z,
        float yaw,
        float pitch
) {}