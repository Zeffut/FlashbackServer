package dev.zeffut.flashbackserver.clip;

import dev.zeffut.flashbackserver.api.ClipService;
import dev.zeffut.flashbackserver.capture.PacketCapture;
import dev.zeffut.flashbackserver.capture.PacketSink;
import dev.zeffut.flashbackserver.format.ReplayAction;
import dev.zeffut.flashbackserver.record.MovementSampler;
import dev.zeffut.flashbackserver.record.PendingSaves;
import dev.zeffut.flashbackserver.record.ReplayFiles;
import dev.zeffut.flashbackserver.record.TickClock;
import dev.zeffut.flashbackserver.snapshot.SnapshotBuilder;
import dev.zeffut.flashbackserver.version.VersionAdapters;
import dev.zeffut.flashbackserver.telemetry.Telemetry;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public final class ClipManager implements Listener, ClipService {
    private final Plugin plugin;
    private final Path outputDir;
    private final int windowSeconds;
    private final Telemetry telemetry;
    private final ConcurrentHashMap<UUID, Armed> armed = new ConcurrentHashMap<>();

    private final PendingSaves saves = new PendingSaves();
    private boolean shuttingDown;

    private record Armed(
            ClipBuffer buffer,
            TickClock clock,
            PacketSink sink,
            AtomicReference<List<ReplayAction>> cachedConfig,
            MovementSampler positions) {}

    public ClipManager(Plugin plugin, Path outputDir, int windowSeconds, Telemetry telemetry) {
        this.plugin = plugin;
        this.outputDir = outputDir;
        this.windowSeconds = windowSeconds;
        this.telemetry = telemetry;
    }

    /** Arms a rolling clip buffer for the player. Returns false if already armed. */
    @Override
    public synchronized boolean arm(Player player) {
        UUID id = player.getUniqueId();
        if (shuttingDown || armed.containsKey(id)) return false;
        var adapter = VersionAdapters.current();
        MovementSampler positions = new MovementSampler();
        ClipBuffer buffer = new ClipBuffer(windowSeconds);
        TickClock clock = new TickClock(plugin, player);
        AtomicReference<List<ReplayAction>> cachedConfig = new AtomicReference<>(null);
        AtomicBoolean keyframeBuilding = new AtomicBoolean(false);

        PacketSink sink = (p, packet) -> {
            if (packet.rawBytes() != null) buffer.onPacket(packet.rawBytes());
        };

        // Tick callback: advance buffer clock; when a new keyframe is due, build it on the
        // player's region thread (guards concurrent builds with keyframeBuilding).
        Runnable tickCallback = () -> {
            Player current = plugin.getServer().getPlayer(id);
            positions.sample(plugin, current, adapter, buffer::onMoveEntities);
            buffer.onTick();
            if (!buffer.needsKeyframe() || !keyframeBuilding.compareAndSet(false, true)) return;
            if (current == null || current.isDead()) {
                keyframeBuilding.set(false);
                return;
            }
            try {
                var task = current.getScheduler().run(plugin, t -> {
                    try {
                        if (current.isDead() || !buffer.needsKeyframe()) return;
                        var config = cachedConfig.get();
                        if (config == null) config = SnapshotBuilder.configActions(current);
                        buffer.setKeyframe(SnapshotBuilder.dynamicActions(current));
                        positions.reset();
                        cachedConfig.set(config);
                    } finally {
                        keyframeBuilding.set(false);
                    }
                }, () -> keyframeBuilding.set(false));
                if (task == null) keyframeBuilding.set(false);
            } catch (RuntimeException e) {
                keyframeBuilding.set(false);
                plugin.getLogger().warning("Could not schedule keyframe for " + id + ": " + e);
            }
        };

        Armed entry = new Armed(buffer, clock, sink, cachedConfig, positions);
        try {
            PacketCapture.injectRaw(player, sink);
            clock.start(tickCallback);
            var task = player.getScheduler().run(plugin, t -> {
                try {
                    if (cachedConfig.get() != null) return;
                    var config = SnapshotBuilder.configActions(player);
                    buffer.setKeyframe(SnapshotBuilder.dynamicActions(player));
                    positions.reset();
                    cachedConfig.set(config);
                } catch (Exception e) {
                    plugin.getLogger().warning("Initial clip snapshot failed for " + id + ": " + e);
                }
            }, null);
            if (task == null && cachedConfig.get() == null) {
                throw new IllegalStateException("Initial snapshot scheduler retired");
            }
            if (!player.isOnline()) throw new IllegalStateException("Player disconnected");
            armed.put(id, entry);
            return true;
        } catch (RuntimeException e) {
            detach(id, entry);
            plugin.getLogger().warning("Could not arm clip for " + id + ": " + e);
            return false;
        }
    }

    private void detach(UUID id, Armed entry) {
        try {
            entry.clock().stop();
        } finally {
            PacketCapture.ejectRaw(id, entry.sink());
        }
    }

    /** Disarms (stops buffering). Returns false if not armed. */
    @Override
    public synchronized boolean disarm(Player player) {
        Armed a = armed.remove(player.getUniqueId());
        if (a == null) return false;
        detach(player.getUniqueId(), a);
        return true;
    }

    @Override
    public boolean isArmed(Player player) { return armed.containsKey(player.getUniqueId()); }

    public synchronized void beginShutdown() {
        shuttingDown = true;
    }

    /**
     * Disarms every rolling buffer and ejects capture handlers. Used on plugin disable.
     * Returns how many buffers were disarmed (clips are discarded, not saved).
     */
    public int disarmAll() {
        int disarmed;
        synchronized (this) {
            beginShutdown();
            disarmed = armed.size();
            armed.forEach(this::detach);
            armed.clear();
        }
        saves.drain(plugin);
        return disarmed;
    }

    /** Writes the player's current clip window to disk async. Future completes with the path (null if not armed). */
    @Override
    public CompletableFuture<Path> saveClip(Player player) {
        return saveClip(player, null);
    }

    @Override
    public synchronized CompletableFuture<Path> saveClip(Player player, Path outputFile) {
        Armed a = armed.get(player.getUniqueId());
        if (a == null) return CompletableFuture.completedFuture(null);

        List<ReplayAction> config = a.cachedConfig().get();
        if (config == null) {
            // Region task hasn't run yet — clip would be non-renderable; skip gracefully.
            plugin.getLogger().warning("Clip not ready yet for " + player.getName());
            return CompletableFuture.completedFuture(null);
        }

        // Capture snapshot keyframe + stream + tick count atomically (one lock) so a concurrent
        // keyframe rotation can't misalign them.
        ClipBuffer.ClipData clip = a.buffer().captureClip();
        List<ReplayAction> snapshot = new ArrayList<>(config);
        snapshot.addAll(clip.snapshot());
        List<ReplayAction> stream = clip.stream();
        int ticks = clip.tickCount();
        String name = player.getName();
        var adapter = VersionAdapters.current();
        Path out;
        try {
            out = outputFile == null
                    ? ReplayFiles.reserveUnique(outputDir, name + "-clip", ".flashback", 1)
                    : ReplayFiles.resolveOutput(plugin, outputFile);
        } catch (java.io.IOException e) {
            return CompletableFuture.failedFuture(e);
        }
        return saves.submit(plugin, () -> {
            try {
                ReplayFiles.write(out, name, adapter.protocolVersion(), adapter.dataVersion(),
                    snapshot, stream, ticks);
                plugin.getLogger().info("Saved clip: " + out);
                long fileBytes = -1;
                try { fileBytes = Files.size(out); } catch (Exception ignored) {}
                telemetry.capture("clip_saved", Map.of("file_bytes", fileBytes));
                return out;
            } catch (Exception e) {
                if (outputFile == null) {
                    try { Files.deleteIfExists(out); } catch (java.io.IOException ignored) {}
                }
                plugin.getLogger().warning("Failed to write clip: " + e.getMessage());
                telemetry.capture("clip_failed", Map.of("reason_class", e.getClass().getSimpleName()));
                throw e;
            }
        });
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        Armed entry = armed.get(event.getPlayer().getUniqueId());
        if (entry != null) entry.positions().reset();
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        disarm(player);
    }
}
