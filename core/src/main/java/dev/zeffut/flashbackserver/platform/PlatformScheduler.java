package dev.zeffut.flashbackserver.platform;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

import java.util.function.Consumer;

public final class PlatformScheduler {
    private PlatformScheduler() {}

    /**
     * Runs {@code task} every {@code periodTicks} ticks on the entity's region thread (Folia) or the
     * main thread (Paper). Returns a handle that cancels the repeating task.
     */
    public static Runnable repeatForEntity(Plugin plugin, Entity entity, long periodTicks, Runnable task) {
        ScheduledTask scheduled = entity.getScheduler().runAtFixedRate(
                plugin, t -> task.run(), null, 1L, periodTicks);
        return () -> { if (scheduled != null) scheduled.cancel(); };
    }

    public static boolean isFolia() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /**
     * Runs {@code task} every tick on the global region (Paper: the main thread), independent of any
     * entity. An entity-bound task stops for good when the player dies, so recordings must not hang
     * on one.
     */
    public static Runnable repeatGlobal(Plugin plugin, Runnable task) {
        ScheduledTask scheduled = Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, t -> task.run(), 1L, 1L);
        return () -> { if (scheduled != null) scheduled.cancel(); };
    }

    /** Runs {@code task} once, off the server threads (async on both Paper and Folia). */
    public static void async(Plugin plugin, Runnable task) {
        Bukkit.getAsyncScheduler().runNow(plugin, (Consumer<ScheduledTask>) t -> task.run());
    }
}
