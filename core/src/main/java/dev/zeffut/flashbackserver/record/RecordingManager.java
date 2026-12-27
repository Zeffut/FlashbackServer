package dev.zeffut.flashbackserver.record;

import dev.zeffut.flashbackserver.api.RecordingService;
import dev.zeffut.flashbackserver.capture.PacketCapture;
import dev.zeffut.flashbackserver.capture.PacketSink;
import dev.zeffut.flashbackserver.platform.PlatformScheduler;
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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

public final class RecordingManager implements Listener, RecordingService {

    private final Plugin plugin;
    private final Path outputDir;
    private final Telemetry telemetry;
    private final ConcurrentHashMap<UUID, Active> active = new ConcurrentHashMap<>();
    private final PendingSaves saves = new PendingSaves();
    private boolean shuttingDown;

    private record Active(FlashbackRecorder recorder, TickClock clock, Path output, PacketSink sink,
                          MovementSampler positions, CompletableFuture<Void> ready) {}

    public RecordingManager(Plugin plugin, Path outputDir, Telemetry telemetry) {
        this.plugin = plugin;
        this.outputDir = outputDir;
        this.telemetry = telemetry;
    }

    @Override
    public synchronized boolean start(Player player) {
        UUID id = player.getUniqueId();
        if (shuttingDown || active.containsKey(id)) return false;
        var adapter = VersionAdapters.current();
        Path out;
        try {
            out = ReplayFiles.reserveUnique(outputDir, player.getName() + "-" + id, ".flashback");
        } catch (java.io.IOException e) {
            plugin.getLogger().warning("Could not reserve replay output for " + player.getName() + ": " + e.getMessage());
            return false;
        }
        FlashbackRecorder recorder = new FlashbackRecorder(out, player.getName(),
            adapter.protocolVersion(), adapter.dataVersion());
        TickClock clock = new TickClock(plugin, player);

        // PacketCapture has already dropped what the client refuses and flattened bundles, so
        // everything that reaches here is recordable as-is.
        PacketSink sink = (p, packet) -> {
            byte[] raw = packet.rawBytes();
            if (raw == null || raw.length == 0) return;
            recorder.onPacket(raw);
        };
        // Movement is not in the packet stream. ClientboundMoveEntityPacket is one of the types the
        // client refuses, so the only movement Flashback reads is the move_entities action we
        // synthesise here, once per tick, from the positions the server already knows -- including
        // the player's own, which is what moves the replay camera.
        MovementSampler positions = new MovementSampler();
        Active session = new Active(recorder, clock, out, sink, positions, new CompletableFuture<>());
        try {
            PacketCapture.injectRaw(player, sink);
            clock.start(() -> {
                positions.sample(plugin, plugin.getServer().getPlayer(id), adapter, recorder::onMoveEntities);
                recorder.onTick();
            });
            var task = player.getScheduler().run(plugin, t -> snapshot(player, session),
                    () -> session.ready().complete(null));
            if (task == null && !session.ready().isDone()) {
                throw new IllegalStateException("Initial snapshot scheduler retired");
            }
            if (!player.isOnline()) throw new IllegalStateException("Player disconnected");
            active.put(id, session);
            return true;
        } catch (RuntimeException e) {
            session.ready().complete(null);
            detach(id, session);
            try { Files.deleteIfExists(out); } catch (java.io.IOException ignored) {}
            plugin.getLogger().warning("Could not start recording for " + id + ": " + e);
            return false;
        }
    }

    private void snapshot(Player player, Active session) {
        if (session.ready().isDone()) return;
        try {
            session.recorder().setSnapshot(SnapshotBuilder.build(player));
        } catch (Exception e) {
            plugin.getLogger().severe("Snapshot build failed for " + player.getName() + ": " + e);
        } finally {
            session.ready().complete(null);
        }
    }

    private void detach(UUID id, Active session) {
        try {
            session.clock().stop();
        } finally {
            PacketCapture.ejectRaw(id, session.sink());
        }
    }

    private void finishSnapshot(Player player, Active session) {
        if (session.ready().isDone() || player == null) return;
        // A stop on the owning thread can run before the queued snapshot. Build it here
        // instead of waiting for a task that cannot run until this callback returns.
        if (PlatformScheduler.isFolia() ? org.bukkit.Bukkit.isOwnedByCurrentRegion(player)
                : plugin.getServer().isPrimaryThread()) {
            snapshot(player, session);
        }
    }

    @Override
    public CompletableFuture<Path> stop(Player player) {
        return stop(player, null);
    }

    @Override
    public synchronized CompletableFuture<Path> stop(Player player, Path outputFile) {
        Active a = active.remove(player.getUniqueId());
        if (a == null) return CompletableFuture.completedFuture(null);
        detach(player.getUniqueId(), a);
        finishSnapshot(player, a);
        Path dest = outputFile == null
                ? a.output()
                : ReplayFiles.resolveOutput(plugin, outputFile);
        return saves.submit(plugin, () -> {
            try {
                try {
                    a.ready().get(3, java.util.concurrent.TimeUnit.SECONDS);
                } catch (java.util.concurrent.TimeoutException e) {
                    plugin.getLogger().warning("Initial snapshot timed out for " + dest);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                a.recorder().stop(dest);
                plugin.getLogger().info("Saved replay: " + dest);
                long fileBytes = -1;
                try { fileBytes = Files.size(dest); } catch (Exception ignored) {}
                telemetry.capture("recording_saved", Map.of("file_bytes", fileBytes));
                return dest;
            } catch (Exception e) {
                if (outputFile == null) {
                    try { Files.deleteIfExists(a.output()); } catch (java.io.IOException ignored) {}
                }
                plugin.getLogger().warning("Failed to write replay: " + e.getMessage());
                telemetry.capture("recording_failed", Map.of("reason_class", e.getClass().getSimpleName()));
                throw e;
            } finally {
                if (outputFile != null && !ReplayFiles.sameFile(dest, a.output())) {
                    try { Files.deleteIfExists(a.output()); } catch (java.io.IOException ignored) {}
                }
            }
        });
    }

    @Override
    public boolean isRecording(Player player) { return active.containsKey(player.getUniqueId()); }

    public synchronized void beginShutdown() {
        shuttingDown = true;
    }

    /**
     * Stops every active recording, ejects capture handlers, and flushes files synchronously.
     * Used on plugin disable. Returns how many sessions were closed.
     */
    public int stopAll() {
        Map<UUID, Active> sessions;
        synchronized (this) {
            shuttingDown = true;
            sessions = Map.copyOf(active);
            sessions.forEach(this::detach);
            active.clear();
        }
        for (var entry : sessions.entrySet()) {
            UUID id = entry.getKey();
            Active a = entry.getValue();
            try {
                if (!a.ready().isDone()) finishSnapshot(plugin.getServer().getPlayer(id), a);
                a.recorder().stop();
                plugin.getLogger().info("Saved replay on disable: " + a.output());
            } catch (Exception e) {
                plugin.getLogger().warning("Failed to write replay on disable for " + id + ": " + e);
            }
        }
        saves.drain(plugin);
        return sessions.size();
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        Active a = active.get(event.getPlayer().getUniqueId());
        if (a == null) return;
        a.recorder().rollChunk();
        // Positions carried over from the old dimension would be diffed against entities in the
        // new one. Ids do not survive a dimension change, but the player's does -- so without this
        // the camera's first frame in the new world can be suppressed as "unchanged".
        a.positions().reset();
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        stop(player); // fire-and-forget; logs "Saved replay:" on success
    }
}
