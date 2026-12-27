package dev.zeffut.flashbackserver.capture;

import dev.zeffut.flashbackserver.version.VersionAdapter;
import dev.zeffut.flashbackserver.version.VersionAdapters;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PacketCaptureLifecycleTest {
    @Test
    void queuedRemovalCannotClobberReplacementAndCloseReleasesSinks() {
        var channel = new EmbeddedChannel();
        var player = mock(Player.class);
        var adapter = mock(VersionAdapter.class);
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        when(adapter.channelOf(player)).thenReturn(channel);
        try (var adapters = mockStatic(VersionAdapters.class)) {
            adapters.when(VersionAdapters::current).thenReturn(adapter);
            PacketSink first = mock(PacketSink.class);
            PacketSink second = mock(PacketSink.class);
            PacketCapture.injectRaw(player, first);
            channel.runPendingTasks();
            assertFalse(PacketCapture.RAW_SINKS.containsKey(id), "missing encoder");

            channel.pipeline().addLast("encoder", new ChannelOutboundHandlerAdapter());
            PacketCapture.injectRaw(player, first);
            channel.runPendingTasks();
            var handler = channel.pipeline().get("flashback_capture_raw");
            assertNotNull(handler);
            PacketCapture.ejectRaw(player, first);
            PacketCapture.injectRaw(player, second);
            channel.runPendingTasks();
            assertSame(handler, channel.pipeline().get("flashback_capture_raw"));
            assertEquals(List.of(second), PacketCapture.RAW_SINKS.get(id));
            channel.close();
            assertFalse(PacketCapture.RAW_SINKS.containsKey(id));
        } finally {
            channel.finishAndReleaseAll();
        }
    }
}
