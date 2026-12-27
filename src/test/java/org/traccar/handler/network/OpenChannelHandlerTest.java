package org.traccar.handler.network;

import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.group.DefaultChannelGroup;
import io.netty.util.concurrent.ImmediateEventExecutor;
import org.junit.jupiter.api.Test;
import org.traccar.TrackerConnector;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OpenChannelHandlerTest {

    @Test
    void testRegistrationAfterServerClose() throws Exception {
        var connector = mock(TrackerConnector.class);
        when(connector.getChannelGroup()).thenReturn(new DefaultChannelGroup(ImmediateEventExecutor.INSTANCE));
        var server = new EmbeddedChannel();
        var channel = EmbeddedChannel.builder().parent(server).register(false)
                .handlers(new OpenChannelHandler(connector)).build();

        server.close();
        channel.register();

        assertFalse(channel.isOpen());
    }

}
