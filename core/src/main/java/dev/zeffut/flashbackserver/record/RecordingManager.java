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
    private record Active(FlashbackRecorder recorder, TickClock clock, Path output, PacketSink sink,
                          EntityPositionTracker positions) {}

    public RecordingManager(Plugin plugin, Path outputDir, Telemetry telemetry) {
        this.plugin = plugin;
        this.outputDir = outputDir;
        this.telemetry = telemetry;
    }

    @Override
    public boolean start(Player player) {
        UUID id = player.getUniqueId();
        if (active.containsKey(id)) return false;
        Path out;
        try {
            out = ReplayFiles.reserveUnique(outputDir, player.getName() + "-" + id, ".flashback");
        } catch (java.io.IOException e) {
            plugin.getLogger().warning("Could not reserve replay output for " + player.getName() + ": " + e.getMessage());
            return false;
        }
        var adapter = VersionAdapters.current();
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
        EntityPositionTracker positions = new EntityPositionTracker();

        if (active.putIfAbsent(id, new Active(recorder, clock, out, sink, positions)) != null) {
            try { Files.deleteIfExists(out); } catch (java.io.IOException ignored) {}
            return false;
        }
        PacketCapture.injectRaw(player, sink);

        clock.start(() -> {
            try {
                Player current = plugin.getServer().getPlayer(id);
                if (current != null && current.isOnline()) {
                    byte[] moved = positions.payload(adapter.dimensionKey(current),
                            adapter.visibleEntityPositions(current));
                    if (moved != null) recorder.onMoveEntities(moved);
                }
            } catch (Exception e) {
                // A tick without movement is a worse recording; a tick that throws stops the clock.
                plugin.getLogger().warning("move_entities failed for " + player.getName() + ": "
                        + e.getClass().getSimpleName() + ": " + e.getMessage());
            }
            recorder.onTick();
        });

        // Build the initial-state snapshot on the player's region thread (Folia) / main thread (Paper).
        // The capture can run immediately; the snapshot just needs to be set before stop() writes.
        player.getScheduler().run(plugin, t -> {
            try {
                recorder.setSnapshot(SnapshotBuilder.build(player));
            } catch (Exception e) {
                plugin.getLogger().severe("Snapshot build failed for " + player.getName()
                        + " — this recording will NOT be renderable: " + e.getMessage());
            }
        }, null);

        return true;
    }

    @Override
    public CompletableFuture<Path> stop(Player player) {
        return stop(player, null);
    }

    @Override
    public CompletableFuture<Path> stop(Player player, Path outputFile) {
        Active a = active.remove(player.getUniqueId());
        var future = new CompletableFuture<Path>();
        if (a == null) { future.complete(null); return future; }
        PacketCapture.ejectRaw(player, a.sink());
        a.clock().stop();
        Path dest = outputFile == null
                ? a.output()
                : ReplayFiles.resolveOutput(plugin, outputFile);
        PlatformScheduler.async(plugin, () -> {
            try {
                a.recorder().stop(dest);       // file write, off the server threads
                plugin.getLogger().info("Saved replay: " + dest);
                long fileBytes = -1;
                try { fileBytes = Files.size(dest); } catch (Exception ignored) {}
                telemetry.capture("recording_saved", Map.of("file_bytes", fileBytes));
                future.complete(dest);
            } catch (Exception e) {
                if (outputFile == null) {
                    try { Files.deleteIfExists(a.output()); } catch (java.io.IOException ignored) {}
                }
                plugin.getLogger().warning("Failed to write replay: " + e.getMessage());
                telemetry.capture("recording_failed", Map.of("reason_class", e.getClass().getSimpleName()));
                future.completeExceptionally(e);
            } finally {
                if (outputFile != null && !ReplayFiles.sameFile(dest, a.output())) {
                    try { Files.deleteIfExists(a.output()); } catch (java.io.IOException ignored) {}
                }
            }
        });
        return future;
    }

    @Override
    public boolean isRecording(Player player) { return active.containsKey(player.getUniqueId()); }

    /**
     * Stops every active recording, ejects capture handlers, and flushes files synchronously.
     * Used on plugin disable. Returns how many sessions were closed.
     */
    public int stopAll() {
        int stopped = 0;
        for (UUID id : active.keySet()) {
            Active a = active.remove(id);
            if (a == null) continue;
            Player player = plugin.getServer().getPlayer(id);
            if (player != null) {
                try {
                    PacketCapture.ejectRaw(player, a.sink());
                } catch (RuntimeException ignored) {
                    // player/channel may already be gone
                }
            }
            a.clock().stop();
            try {
                a.recorder().stop();
                plugin.getLogger().info("Saved replay on disable: " + a.output());
            } catch (Exception e) {
                plugin.getLogger().warning("Failed to write replay on disable for " + id
                        + ": " + e.getMessage());
            }
            stopped++;
        }
        return stopped;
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
        if (!isRecording(player)) return;
        stop(player); // fire-and-forget; logs "Saved replay:" on success
    }
}
