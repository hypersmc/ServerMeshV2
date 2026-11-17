package com.servermesh.gateway.server;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/**
 * Accepts normal Minecraft-style commands from the process console (including
 * the "stop" line sent by Pterodactyl). Never stops when stdin reaches EOF.
 */
public final class GatewayConsoleInput {
    private GatewayConsoleInput() {
    }

    public static void start(Consumer<String> executeCommand, Runnable stopServer) {
        Thread console = new Thread(() -> run(
                new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)),
                executeCommand, stopServer), "servermesh-gateway-console");
        console.setDaemon(true);
        console.start();
    }

    static void run(BufferedReader input, Consumer<String> executeCommand, Runnable stopServer) {
        try {
            String line;
            while ((line = input.readLine()) != null) {
                String command = line.trim();
                if (command.startsWith("/")) {
                    command = command.substring(1).trim();
                }
                if (command.isEmpty()) {
                    continue;
                }
                if (command.equalsIgnoreCase("stop")
                        || command.equalsIgnoreCase("quit")
                        || command.equalsIgnoreCase("exit")
                        || command.equalsIgnoreCase("end")) {
                    stopServer.run();
                    return;
                }
                try {
                    executeCommand.accept(command);
                } catch (RuntimeException e) {
                    System.err.println("[gateway] console command failed: " + e.getMessage());
                }
            }
            // A noninteractive launch may have no stdin. Keep the gateway alive:
            // its own shutdown hook still handles SIGTERM / container termination.
        } catch (IOException e) {
            System.err.println("[gateway] console input unavailable: " + e.getMessage());
        }
    }
}
