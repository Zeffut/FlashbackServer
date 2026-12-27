package dev.zeffut.flashbackserver.capture;

import dev.zeffut.flashbackserver.version.PacketTranslator;
import dev.zeffut.flashbackserver.version.VersionAdapters;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Logger;

/**
 * Taps a player's outbound packet stream and hands each recordable packet to every registered sink.
 *
 * <h3>Where the tap sits, and why</h3>
 * The handler is installed with {@code addAfter("encoder", …)}. Netty runs outbound events from the
 * tail towards the head, so a handler on the tail side of the encoder sees each message
 * <em>before</em> it is serialised — as the live NMS packet object rather than a {@link
 * io.netty.buffer.ByteBuf}.
 *
 * <p>That is the difference between a recording that opens and one that does not. The Flashback
 * client refuses 54 clientbound packet types (see {@link RefusedPackets}), and the only way to
 * recognise them is by type. Downstream of the encoder there is nothing left but a numeric id whose
 * meaning changes with the protocol version — which is what an earlier version of this class tried,
 * copying every outbound buffer with no filtering at all.
 *
 * <p>Bundle flattening and encoding are delegated to a per-player {@link PacketTranslator}, so no
 * {@code net.minecraft} type appears here.
 */
public final class PacketCapture {
    private static final String RAW_HANDLER_NAME = "flashback_capture_raw";
    private static final String ENCODER = "encoder";
    private static final Logger LOG = Logger.getLogger("FlashbackServer");

    // A reconnect may reuse the UUID before the old channel reports channelInactive.
    static final class Sinks extends CopyOnWriteArrayList<PacketSink> {
        final Channel channel;

        Sinks(Channel channel) { this.channel = channel; }
    }

    static final ConcurrentHashMap<UUID, Sinks> RAW_SINKS = new ConcurrentHashMap<>();

    private PacketCapture() {}

    /**
     * Adds {@code sink} to the player's sink list. If this is the first sink for that player,
     * installs the {@code flashback_capture_raw} duplex handler, which expands, filters and encodes
     * each outbound packet ONCE and fans the result out to every registered sink. Each sink call is
     * individually guarded so a throwing sink cannot break others or the connection.
     */
    public static void injectRaw(Player player, PacketSink sink) {
        UUID id = player.getUniqueId();
        Channel channel = VersionAdapters.current().channelOf(player);
        Sinks sinks = RAW_SINKS.compute(id, (key, existing) -> {
            Sinks current = existing != null && existing.channel == channel ? existing : new Sinks(channel);
            current.add(sink);
            return current;
        });
        try {
            channel.eventLoop().execute(() -> install(player, id, sinks));
        } catch (RuntimeException e) {
            ejectRaw(id, sink);
            throw e;
        }
    }

    private static void install(Player player, UUID id, Sinks sinks) {
        Channel channel = sinks.channel;
        if (RAW_SINKS.get(id) != sinks) return;
        try {
            if (!channel.isActive()) {
                disconnected(id, channel);
                return;
            }
            if (channel.pipeline().get(RAW_HANDLER_NAME) != null) return;
            PacketTranslator translator = VersionAdapters.current().translatorFor(player);
            channel.pipeline().addAfter(ENCODER, RAW_HANDLER_NAME, new ChannelDuplexHandler() {
                @Override
                public void channelInactive(ChannelHandlerContext ctx) throws Exception {
                    disconnected(id, channel);
                    super.channelInactive(ctx);
                }

                @Override
                public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
                    Sinks current = RAW_SINKS.get(id);
                    if (current != null && current.channel == channel) {
                        try {
                            capture(player, translator, msg, current);
                        } catch (Throwable t) {
                            // Recording must never break the connection it is observing.
                            LOG.warning("Packet capture failed for " + player.getName() + ": "
                                    + t.getClass().getSimpleName() + ": " + t.getMessage());
                        }
                    }
                    super.write(ctx, msg, promise);
                }
            });
        } catch (RuntimeException e) {
            RAW_SINKS.compute(id, (key, current) -> current == sinks ? null : current);
            LOG.warning("Could not install packet capture for " + id + ": " + e);
        }
    }

    private static void disconnected(UUID id, Channel channel) {
        RAW_SINKS.computeIfPresent(id, (key, current) -> current.channel == channel ? null : current);
    }

    /**
     * Expands one outbound message, drops what the Flashback client refuses, encodes the rest, and
     * fans each survivor out to every sink.
     */
    private static void capture(Player player, PacketTranslator translator, Object msg,
                                List<PacketSink> sinks) {
        for (Object packet : translator.expand(msg)) {
            String className = packet.getClass().getName();
            if (RefusedPackets.isRefused(className)) continue;
            byte[] bytes = translator.encode(packet);
            if (bytes == null || bytes.length == 0) continue;
            CapturedPacket captured = new CapturedPacket(className, bytes);
            for (PacketSink s : sinks) {
                try {
                    s.accept(player, captured);
                } catch (Throwable ignored) {
                    // one bad sink must not affect others or the connection
                }
            }
        }
    }

    /**
     * Removes ONLY the given {@code sink} from the player's sink list.
     * If the list becomes empty, removes the {@code flashback_capture_raw} handler from the pipeline
     * and drops the map entry — the handler is torn down only when the last consumer leaves.
     * Safe to call even if the player is no longer connected.
     */
    public static void ejectRaw(Player player, PacketSink sink) {
        ejectRaw(player.getUniqueId(), sink);
    }

    public static void ejectRaw(UUID id, PacketSink sink) {
        Sinks[] removed = new Sinks[1];
        RAW_SINKS.compute(id, (key, current) -> {
            if (current == null) return null;
            if (sink != null) {
                current.remove(sink);
                if (!current.isEmpty()) return current;
            }
            removed[0] = current;
            return null;
        });
        if (removed[0] == null) return;
        Channel channel = removed[0].channel;
        try {
            channel.eventLoop().execute(() -> {
                Sinks current = RAW_SINKS.get(id);
                if (current != null && current.channel == channel) return;
                if (channel.pipeline().get(RAW_HANDLER_NAME) != null) {
                    channel.pipeline().remove(RAW_HANDLER_NAME);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // The event loop is already shutting down.
        }
    }

    public static void ejectRaw(Player player) {
        ejectRaw(player.getUniqueId(), null);
    }
}
