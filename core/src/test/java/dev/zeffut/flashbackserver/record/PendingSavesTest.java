package dev.zeffut.flashbackserver.record;

import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PendingSavesTest {
    @Test
    void drainWaitsForWriteEvenWhenCallerCancels() throws Exception {
        Plugin plugin = mock(Plugin.class);
        when(plugin.isEnabled()).thenReturn(true);
        var saves = new PendingSaves();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var save = saves.submit(plugin, () -> {
            started.countDown();
            release.await();
            return Path.of("saved.flashback");
        });
        var draining = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> drain;
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                assertTrue(save.cancel(false));
                drain = executor.submit(() -> {
                    draining.countDown();
                    saves.drain(plugin);
                });
                assertTrue(draining.await(5, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class, () -> drain.get(100, TimeUnit.MILLISECONDS));
            } finally {
                release.countDown();
            }
            drain.get(5, TimeUnit.SECONDS);
        }
    }
}
