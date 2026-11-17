package com.servermesh.gateway.server;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GatewayConsoleInputTest {
    @Test
    void forwardsConsoleCommandsAndStopsOnceAtMinecraftStop() {
        List<String> commands = new ArrayList<>();
        AtomicInteger stops = new AtomicInteger();
        GatewayConsoleInput.run(
                new BufferedReader(new StringReader("  /servermesh status  \nlist\nstop\nlist\n")),
                commands::add, stops::incrementAndGet);

        assertEquals(List.of("servermesh status", "list"), commands);
        assertEquals(1, stops.get());
    }

    @Test
    void acceptsCaseInsensitiveStopAliases() {
        for (String stop : List.of("STOP", " /stop ", " quit ", "/EXIT", "end", " END ", "/End")) {
            AtomicInteger stops = new AtomicInteger();
            GatewayConsoleInput.run(new BufferedReader(new StringReader(stop + "\n")),
                    ignored -> { throw new AssertionError("should not execute stop as normal command"); },
                    stops::incrementAndGet);
            assertEquals(1, stops.get(), stop);
        }
    }

    @Test
    void stdinEofDoesNotStopTheGateway() {
        AtomicInteger stops = new AtomicInteger();
        GatewayConsoleInput.run(new BufferedReader(new StringReader("  \n")),
                ignored -> { throw new AssertionError("unexpected command"); }, stops::incrementAndGet);
        assertEquals(0, stops.get());
    }

    @Test
    void failedRegularCommandDoesNotDisableStop() {
        AtomicInteger stops = new AtomicInteger();
        GatewayConsoleInput.run(new BufferedReader(new StringReader("bad\nstop\n")),
                ignored -> { throw new IllegalStateException("unrecognized"); }, stops::incrementAndGet);
        assertEquals(1, stops.get());
    }
}
