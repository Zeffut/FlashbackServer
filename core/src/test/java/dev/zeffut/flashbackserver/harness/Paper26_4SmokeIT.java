package dev.zeffut.flashbackserver.harness;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exercises the deployed shaded plugin with the Java-25 Paper 26.4 runtime. */
@Tag("integration")
class Paper26_4SmokeIT {
    @Test
    void bootsLoadsPluginAndStopsCleanly(@TempDir Path dir) throws Exception {
        try (PaperTestServer server = PaperTestServer.start(dir, 25640, "paper", "26.4")) {
            assertTrue(server.awaitLogLine("FlashbackServer enabled.", 30),
                    "FlashbackServer did not report successful enablement");
        }
    }

    @Test
    void bootsLoadsPluginAndStopsCleanlyOn2641(@TempDir Path dir) throws Exception {
        try (PaperTestServer server = PaperTestServer.start(dir, 25641, "paper", "26.4.1")) {
            assertTrue(server.awaitLogLine("FlashbackServer enabled.", 30),
                    "FlashbackServer did not report successful enablement");
            assertTrue(server.awaitLogLine("protocol 779", 5),
                    "FlashbackServer did not report protocol 779 on Minecraft 26.4.1");
        }
    }
}
