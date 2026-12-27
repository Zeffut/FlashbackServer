package dev.zeffut.flashbackserver.record;

import dev.zeffut.flashbackserver.platform.PlatformScheduler;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.*;

class TickClockTest {
    @Test
    void stopIsTerminalAndCancelRunsOnce() {
        Plugin plugin = mock(Plugin.class);
        Player player = mock(Player.class);
        Runnable tick = mock(Runnable.class);
        Runnable cancel = mock(Runnable.class);
        try (var scheduler = mockStatic(PlatformScheduler.class)) {
            scheduler.when(() -> PlatformScheduler.repeatGlobal(plugin, tick)).thenReturn(cancel);
            TickClock early = new TickClock(plugin, player);
            early.stop();
            early.start(tick);
            scheduler.verify(() -> PlatformScheduler.repeatGlobal(plugin, tick), never());

            TickClock clock = new TickClock(plugin, player);
            clock.start(tick);
            clock.start(tick);
            clock.stop();
            clock.stop();
            clock.start(tick);
            scheduler.verify(() -> PlatformScheduler.repeatGlobal(plugin, tick), times(1));
            scheduler.verify(() -> PlatformScheduler.repeatForEntity(any(), any(), anyLong(), any()), never());
            verify(cancel).run();
        }
    }
}
