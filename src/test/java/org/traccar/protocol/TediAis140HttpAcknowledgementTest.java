package org.traccar.protocol;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpResponseEncoder;
import io.netty.util.ReferenceCountUtil;
import org.junit.jupiter.api.Test;
import org.traccar.NetworkMessage;
import org.traccar.Protocol;
import org.traccar.ProtocolTest;
import org.traccar.handler.network.AcknowledgementHandler;
import org.traccar.handler.network.NetworkMessageHandler;

import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class TediAis140HttpAcknowledgementTest extends ProtocolTest {

    @Test
    public void testHttpAcknowledgementIsWrittenBeforeDecode() throws Exception {
        AtomicBoolean acknowledged = new AtomicBoolean();
        CountDownLatch decoded = new CountDownLatch(1);
        verifyAcknowledgementBeforeDecode(
                new AckCheckingDecoder(protocol("tediais140http"), acknowledged, decoded), acknowledged, decoded);
    }

    @Test
    public void testMiningHttpAcknowledgementIsWrittenBeforeDecode() throws Exception {
        AtomicBoolean acknowledged = new AtomicBoolean();
        CountDownLatch decoded = new CountDownLatch(1);
        verifyAcknowledgementBeforeDecode(
                new MiningAckCheckingDecoder(protocol("tediais140mininghttp"), acknowledged, decoded),
                acknowledged, decoded);
    }

    private void verifyAcknowledgementBeforeDecode(
            TediAis140HttpProtocolDecoder decoder, AtomicBoolean acknowledged, CountDownLatch decoded)
            throws Exception {
        inject(decoder);
        EmbeddedChannel channel = new EmbeddedChannel(
                new AcknowledgementCaptureHandler(acknowledged),
                new NetworkMessageHandler(),
                new AcknowledgementHandler(),
                new HttpResponseEncoder(),
                decoder);
        FullHttpRequest request = request(io.netty.handler.codec.http.HttpMethod.POST, "/", buffer("payload"));

        decoder.channelRead(
                channel.pipeline().context(decoder),
                new NetworkMessage(request, mock(SocketAddress.class)));
        channel.runPendingTasks();

        assertTrue(decoded.await(5, TimeUnit.SECONDS));
        ByteBuf response = channel.readOutbound();
        assertEquals("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n",
                response.toString(StandardCharsets.US_ASCII));
        assertNull(channel.readOutbound(), "only the immediate HTTP 200 should be sent");
        assertEquals(0, request.refCnt());
        ReferenceCountUtil.safeRelease(response);
        channel.finishAndReleaseAll();
    }

    private static Protocol protocol(String name) {
        Protocol protocol = mock(Protocol.class);
        when(protocol.getName()).thenReturn(name);
        return protocol;
    }

    private static final class AckCheckingDecoder extends TediAis140HttpProtocolDecoder {

        private final AtomicBoolean acknowledged;
        private final CountDownLatch decoded;

        AckCheckingDecoder(Protocol protocol, AtomicBoolean acknowledged, CountDownLatch decoded) {
            super(protocol);
            this.acknowledged = acknowledged;
            this.decoded = decoded;
        }

        @Override
        protected Object decode(Channel channel, SocketAddress remoteAddress, Object message) {
            assertTrue(acknowledged.get(), "decode must begin only after the HTTP 200 write completes");
            decoded.countDown();
            return null;
        }

        @Override
        protected void onMessageEvent(Channel channel, SocketAddress remoteAddress, Object original, Object result) {
        }
    }

    private static final class MiningAckCheckingDecoder extends TediAis140MiningHttpProtocolDecoder {

        private final AtomicBoolean acknowledged;
        private final CountDownLatch decoded;

        MiningAckCheckingDecoder(Protocol protocol, AtomicBoolean acknowledged, CountDownLatch decoded) {
            super(protocol);
            this.acknowledged = acknowledged;
            this.decoded = decoded;
        }

        @Override
        protected Object decode(Channel channel, SocketAddress remoteAddress, Object message) {
            assertTrue(acknowledged.get(), "decode must begin only after the HTTP 200 write completes");
            decoded.countDown();
            return null;
        }

        @Override
        protected void onMessageEvent(Channel channel, SocketAddress remoteAddress, Object original, Object result) {
        }
    }

    private static final class AcknowledgementCaptureHandler extends ChannelOutboundHandlerAdapter {

        private final AtomicBoolean acknowledged;

        AcknowledgementCaptureHandler(AtomicBoolean acknowledged) {
            this.acknowledged = acknowledged;
        }

        @Override
        public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) throws Exception {
            if (message instanceof ByteBuf response) {
                assertEquals("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n",
                        response.toString(StandardCharsets.US_ASCII));
                acknowledged.set(true);
            }
            context.write(message, promise);
        }
    }
}
