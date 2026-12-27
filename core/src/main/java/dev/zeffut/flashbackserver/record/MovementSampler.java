package dev.zeffut.flashbackserver.record;

import dev.zeffut.flashbackserver.version.VersionAdapter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** One sampler per session, used on the player's tick thread. */
public final class MovementSampler {
    private final EntityPositionTracker positions = new EntityPositionTracker();
    private long nextWarning = System.nanoTime();

    public void sample(Plugin plugin, Player player, VersionAdapter adapter, Consumer<byte[]> sink) {
        if (player == null || !player.isOnline()) return;
        try {
            byte[] moved = positions.payload(adapter.dimensionKey(player), adapter.visibleEntityPositions(player));
            if (moved != null) sink.accept(moved);
        } catch (Exception e) {
            long now = System.nanoTime();
            if (now - nextWarning >= 0) {
                nextWarning = now + TimeUnit.SECONDS.toNanos(30);
                plugin.getLogger().warning("move_entities failed for " + player.getUniqueId() + ": " + e);
            }
        }
    }

    public void reset() { positions.reset(); }
}
