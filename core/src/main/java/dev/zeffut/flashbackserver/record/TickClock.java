package dev.zeffut.flashbackserver.record;

import dev.zeffut.flashbackserver.platform.PlatformScheduler;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Fires a callback once per server tick. On Paper it runs on the global scheduler so that a death or
 * respawn of the player cannot end it; on Folia it is tied to the player's region.
 */
public final class TickClock {
    private final Plugin plugin;
    private final Player player;
    private Runnable cancel;
    private boolean started;
    private boolean stopped;

    public TickClock(Plugin plugin, Player player) {
        this.plugin = plugin;
        this.player = PlatformScheduler.isFolia() ? player : null;
    }

    public synchronized void start(Runnable onTick) {
        if (started || stopped) return;
        started = true;
        cancel = player != null
                ? PlatformScheduler.repeatForEntity(plugin, player, 1L, onTick)
                : PlatformScheduler.repeatGlobal(plugin, onTick);
    }

    public synchronized void stop() {
        stopped = true;
        Runnable handle = cancel;
        cancel = null;
        if (handle != null) handle.run();
    }
}
