package org.traccar.protocol;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.string.StringEncoder;
import org.junit.jupiter.api.Test;
import org.traccar.ProtocolTest;
import org.traccar.WrapperInboundHandler;
import org.traccar.WrapperOutboundHandler;
import org.traccar.handler.network.AcknowledgementHandler;
import org.traccar.handler.network.NetworkMessageHandler;
import org.traccar.model.Position;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class H02ExtendedFrameDecoderTest extends ProtocolTest {

    private static final String HEADER = "2412345678901200012812205200000006013000000e000000ffffffff";
    private static final String TEXT = "*HQ,1234567890,V5,120000#";
    private static final String V1 = "*HQ,1234567890,V1,120000,A,5200.0000,N,01300.0000,E,0.0,0,281226,FFFFFFFF#";

    private static String frame(int length, int sequence) {
        byte[] bytes = new byte[length];
        byte[] header = ByteBufUtil.decodeHexDump(HEADER);
        System.arraycopy(header, 0, bytes, 0, header.length);
        if (length == 75) {
            bytes[72] = 4;
            bytes[73] = (byte) 0xE9;
        }
        if (length >= 73) {
            bytes[57] = '$'; // Marker in payload, not a delimiter.
        }
        bytes[length - 1] = (byte) sequence;
        return ByteBufUtil.hexDump(bytes);
    }

    private static String hex(String text) {
        return ByteBufUtil.hexDump(text.getBytes(StandardCharsets.US_ASCII));
    }

    private static void assertFrame(EmbeddedChannel channel, String expected) {
        ByteBuf frame = assertInstanceOf(ByteBuf.class, channel.readInbound());
        try {
            assertEquals(expected, ByteBufUtil.hexDump(frame));
        } finally {
            frame.release();
        }
    }

    @Test
    public void testSelectionAndLegacyOverride() {
        assertInstanceOf(H02FrameDecoder.class, H02Protocol.createFrameDecoder(0, false));
        assertInstanceOf(H02ExtendedFrameDecoder.class, H02Protocol.createFrameDecoder(0, true));
        for (int length : new int[] {32, 45, 73, 75}) {
            var decoder = H02Protocol.createFrameDecoder(length, true);
            assertInstanceOf(H02FrameDecoder.class, decoder);
            verifyDecode(channel(decoder), binary(frame(length, 1)), binary(frame(length, 1)));
        }
        verifyDecode(channel(H02Protocol.createFrameDecoder(0, false)),
                binary(frame(32, 1)), binary(frame(32, 1)));
        verifyDecode(channel(H02Protocol.createFrameDecoder(0, false)),
                binary(frame(45, 1)), binary(frame(45, 1)));
    }

    @Test
    public void testEveryTwoChunkSplit() {
        for (int length : new int[] {73, 75}) {
            String first = frame(length, 255);
            String second = frame(length, 0);
            String pair = first + second;
            for (int split = 2; split < pair.length(); split += 2) {
                var channel = channel(new H02ExtendedFrameDecoder());
                verifyDecode(channel, binary(pair.substring(0, split)));
                verifyDecode(channel, binary(pair.substring(split)), binary(first), binary(second));
            }
            verifyDecode(channel(new H02ExtendedFrameDecoder()), binary(pair), binary(first), binary(second));
        }
    }

    @Test
    public void testBytewiseAndConnectionLocalLock() {
        var shortChannel = channel(new H02ExtendedFrameDecoder());
        var longChannel = channel(new H02ExtendedFrameDecoder());
        String firstShort = frame(73, 1);
        String secondShort = frame(73, 2);
        String firstLong = frame(75, 4);
        String secondLong = frame(75, 5);
        verifyDecode(shortChannel, binary(firstShort));
        verifyDecode(longChannel, binary(firstLong));
        for (int i = 0; i < secondShort.length() - 2; i += 2) {
            verifyDecode(shortChannel, binary(secondShort.substring(i, i + 2)));
        }
        verifyDecode(shortChannel, binary(secondShort.substring(secondShort.length() - 2)),
                binary(firstShort), binary(secondShort));
        verifyDecode(longChannel, binary(secondLong), binary(firstLong), binary(secondLong));

        // After confirmation, a counter gap does not invalidate a fixed-length record.
        verifyDecode(shortChannel, binary(frame(73, 8) + frame(73, 9)),
                binary(frame(73, 8)), binary(frame(73, 9)));
        verifyDecode(longChannel, binary(frame(75, 8)), binary(frame(75, 8)));
    }

    @Test
    public void testTextBoundariesAndPendingResponse() {
        String text = ByteBufUtil.hexDump(TEXT.getBytes(StandardCharsets.US_ASCII));
        var channel = channel(new H02ExtendedFrameDecoder());
        verifyDecode(channel, buffer(TEXT + "\r"), buffer(TEXT));
        verifyDecode(channel, binary("0a" + frame(73, 1)));

        // This is the known startup limitation: no speculative output/ACK is generated
        // before a binary length is uniquely confirmed, even if a text is interleaved.
        verifyDecode(channel, buffer(TEXT + "\r\n"));
        assertTrue(channel.outboundMessages().isEmpty());
        verifyDecode(channel, binary(frame(73, 2)), binary(frame(73, 1)), binary(text), binary(frame(73, 2)));
        verifyDecode(channel, buffer("*HQ,1234567890,V19,120000#"), buffer("*HQ,1234567890,V19,120000#"));
        String alternative = "58" + "00".repeat(31);
        verifyDecode(channel, binary(alternative), binary(alternative));
    }

    @Test
    public void testEveryInterleavedSplit() {
        String text = ByteBufUtil.hexDump(TEXT.getBytes(StandardCharsets.US_ASCII));
        for (int length : new int[] {73, 75}) {
            String first = frame(length, 11);
            String second = frame(length, 12);
            String pair = first + text + "0d0a" + second;
            for (int split = 2; split < pair.length(); split += 2) {
                var channel = channel(new H02ExtendedFrameDecoder());
                verifyDecode(channel, binary(pair.substring(0, split)));
                verifyDecode(channel, binary(pair.substring(split)), binary(first), binary(text), binary(second));
            }
        }
    }

    @Test
    public void testUnconfirmedCloseAndCounterGap() {
        var incomplete = channel(new H02ExtendedFrameDecoder());
        verifyDecode(incomplete, binary(frame(75, 1)));
        assertThrows(DecoderException.class, incomplete::finish);

        var gap = channel(new H02ExtendedFrameDecoder());
        verifyDecode(gap, binary(frame(73, 1)));
        assertThrows(DecoderException.class, () -> verifyDecode(gap, binary(frame(73, 3))));
        assertTrue(gap.inboundMessages().isEmpty());
    }

    @Test
    public void testAmbiguousAndBoundedPaths() {
        var legacy = channel(new H02ExtendedFrameDecoder());
        assertThrows(DecoderException.class, () -> verifyDecode(legacy, binary(frame(32, 1) + frame(32, 2))));
        assertTrue(legacy.inboundMessages().isEmpty());

        var unknown = channel(new H02ExtendedFrameDecoder());
        verifyDecode(unknown, binary(frame(73, 1)));
        assertThrows(DecoderException.class, () -> verifyDecode(unknown, buffer("*unknown#")));
        assertTrue(unknown.inboundMessages().isEmpty());

        var oversized = channel(new H02ExtendedFrameDecoder());
        assertThrows(DecoderException.class, () -> verifyDecode(oversized, buffer("*" + "A".repeat(1024))));

        var changed = channel(new H02ExtendedFrameDecoder());
        verifyDecode(changed, binary(frame(73, 1) + frame(73, 2)), binary(frame(73, 1)), binary(frame(73, 2)));
        String changedId = "2499" + frame(73, 3).substring(4);
        assertThrows(DecoderException.class, () -> verifyDecode(changed, binary(changedId)));
    }

    @Test
    public void testEveryV1WitnessSplit() {
        String text = hex(V1);
        for (int length : new int[] {73, 75}) {
            String first = frame(length, 255);
            String second = frame(length, 0);
            String witness = first + text;
            String stream = witness + "0d0a" + second;
            for (int split = 2; split < stream.length(); split += 2) {
                var channel = channel(new H02ExtendedFrameDecoder());
                if (split < witness.length()) {
                    verifyDecode(channel, binary(stream.substring(0, split)));
                    verifyDecode(channel, binary(stream.substring(split)), binary(first), binary(text), binary(second));
                } else {
                    verifyDecode(channel, binary(stream.substring(0, split)), binary(first), binary(text));
                    verifyDecode(channel, binary(stream.substring(split)), binary(second));
                }
                assertTrue(channel.outboundMessages().isEmpty());
            }
            verifyDecode(channel(new H02ExtendedFrameDecoder()),
                    binary(stream), binary(first), binary(text), binary(second));
        }
    }

    @Test
    public void testV1ResponseUnblocksSecondRecord() throws Exception {
        for (int length : new int[] {73, 75}) {
            // Real network wrapping, encoding and delayed acknowledgement handlers; only the
            // database/device lookup and position-handled notification are simulated.
            var channel = channel(new NetworkMessageHandler(), new AcknowledgementHandler(),
                    new WrapperInboundHandler(new H02ExtendedFrameDecoder()),
                    new WrapperOutboundHandler(new StringEncoder(StandardCharsets.US_ASCII)),
                    inject(new H02ProtocolEncoder(null)), inject(new H02ProtocolDecoder(null)));
            channel.writeInbound(Unpooled.wrappedBuffer(ByteBufUtil.decodeHexDump(frame(length, 255))));
            assertTrue(channel.inboundMessages().isEmpty());
            assertTrue(channel.outboundMessages().isEmpty());
            channel.writeInbound(Unpooled.copiedBuffer(V1.substring(0, V1.length() - 1), StandardCharsets.US_ASCII));
            assertTrue(channel.inboundMessages().isEmpty());
            assertTrue(channel.outboundMessages().isEmpty());
            channel.writeInbound(Unpooled.copiedBuffer("#", StandardCharsets.US_ASCII));
            Position first = assertInstanceOf(Position.class, channel.readInbound());
            Position text = assertInstanceOf(Position.class, channel.readInbound());
            assertNull(channel.readInbound());
            assertEquals(100, first.getAttributes().get(Position.KEY_BATTERY_LEVEL));
            assertEquals(length == 75 ? 12.57 : null, first.getAttributes().get(Position.KEY_POWER));
            assertNull(text.getAttributes().get(Position.KEY_POWER));
            assertNull(text.getAttributes().get(Position.KEY_BATTERY_LEVEL));
            assertTrue(channel.outboundMessages().isEmpty());
            channel.writeOutbound(new AcknowledgementHandler.EventHandled(first));
            assertTrue(channel.outboundMessages().isEmpty());
            channel.writeOutbound(new AcknowledgementHandler.EventHandled(text));
            ByteBuf response = assertInstanceOf(ByteBuf.class, channel.readOutbound());
            try {
                assertTrue(response.toString(StandardCharsets.US_ASCII).matches("\\*HQ,1234567890,V4,V1,[0-9]{14}#"));
            } finally {
                response.release();
            }
            assertTrue(channel.outboundMessages().isEmpty());

            // A stop-and-wait tracker supplies its second binary record only after the actual
            // V1 response has left the acknowledgement handler. Counter wrap confirms the lock.
            for (int counter : new int[] {0, 9}) {
                channel.writeInbound(Unpooled.wrappedBuffer(ByteBufUtil.decodeHexDump(frame(length, counter))));
                Position next = assertInstanceOf(Position.class, channel.readInbound());
                assertNull(channel.readInbound());
                assertEquals(length == 75 ? 12.57 : null, next.getAttributes().get(Position.KEY_POWER));
                channel.writeOutbound(new AcknowledgementHandler.EventHandled(next));
                assertTrue(channel.outboundMessages().isEmpty());
            }
        }
    }

    @Test
    public void testNoProvisionalReleaseForUnprovenV1() {
        for (int length : new int[] {73, 75}) {
            String first = frame(length, 10);
            String second = frame(length, 11);
            for (String text : new String[] {
                    "*HQ,1234567890,V1,120000#", V1.replace("1234567890", "1234567891"),
                    V1.replace(",V1,", ",V5,"), V1.replace(",A,", ",Z,"),
                    V1.replace("5200.0000", "7".repeat(65)), V1.replace("5200.0000", "$5200.0000")}) {
                var channel = channel(new H02ExtendedFrameDecoder());
                verifyDecode(channel, binary(first + hex(text)));
                verifyDecode(channel, binary(second), binary(first), buffer(text), binary(second));
                assertTrue(channel.outboundMessages().isEmpty());
            }
            byte[] ambiguous = ByteBufUtil.decodeHexDump(first);
            ambiguous[45] = '*';
            var channel = channel(new H02ExtendedFrameDecoder());
            assertThrows(DecoderException.class,
                    () -> verifyDecode(channel, binary(ByteBufUtil.hexDump(ambiguous) + hex(V1))));
            assertTrue(channel.inboundMessages().isEmpty());
        }
    }

    @Test
    public void testProvisionalCounterAndIdentifierCorroboration() {
        for (int length : new int[] {73, 75}) {
            String first = frame(length, 1);
            String changedId = "2499" + frame(length, 2).substring(4);
            for (String invalid : new String[] {frame(length, 3), changedId}) {
                var channel = channel(new H02ExtendedFrameDecoder());
                verifyDecode(channel, binary(first + hex(V1)), binary(first), buffer(V1));
                assertThrows(DecoderException.class, () -> verifyDecode(channel, binary(invalid)));
                assertTrue(channel.inboundMessages().isEmpty());
                assertTrue(channel.outboundMessages().isEmpty());
            }
            // A later contradictory record in the same read does not invalidate the earlier exact
            // witness retrospectively. The accepted frames are emitted once, the bad one never.
            var channel = channel(new H02ExtendedFrameDecoder());
            assertThrows(DecoderException.class, () -> channel.writeInbound(Unpooled.wrappedBuffer(
                    ByteBufUtil.decodeHexDump(first + hex(V1) + frame(length, 3)))));
            assertFrame(channel, first);
            assertFrame(channel, hex(V1));
            assertNull(channel.readInbound());
            assertTrue(channel.outboundMessages().isEmpty());
        }
    }

    @Test
    public void testProvisionalCloseAndConnectionLocalState() {
        var shortChannel = channel(new H02ExtendedFrameDecoder());
        var longChannel = channel(new H02ExtendedFrameDecoder());
        verifyDecode(shortChannel, binary(frame(73, 1) + hex(V1)), binary(frame(73, 1)), buffer(V1));
        String changedV1 = V1.replace("1234567890", "9234567890");
        String changedFirst = "2492" + frame(75, 4).substring(4);
        String changedSecond = "2492" + frame(75, 5).substring(4);
        verifyDecode(longChannel, binary(changedFirst));
        verifyDecode(longChannel, buffer(changedV1), binary(changedFirst), buffer(changedV1));
        assertThrows(DecoderException.class, shortChannel::finish);
        assertTrue(shortChannel.inboundMessages().isEmpty());
        verifyDecode(longChannel, binary(changedSecond), binary(changedSecond));
        var reconnect = channel(new H02ExtendedFrameDecoder());
        verifyDecode(reconnect, binary(frame(73, 1)));
        verifyDecode(reconnect, binary(frame(73, 2)), binary(frame(73, 1)), binary(frame(73, 2)));
    }

    @Test
    public void testProvisionalTextAndAlternativeBounds() {
        var bounded = channel(new H02ExtendedFrameDecoder());
        verifyDecode(bounded, binary(frame(73, 1) + hex(V1)), binary(frame(73, 1)), buffer(V1));
        for (int i = 0; i < 7; i++) {
            verifyDecode(bounded, buffer(TEXT + "\r\n"), buffer(TEXT));
        }
        assertThrows(DecoderException.class, () -> verifyDecode(bounded, buffer(TEXT)));
        assertTrue(bounded.inboundMessages().isEmpty());
        for (String invalid : new String[] {"*unknown#", "X" + "0".repeat(31)}) {
            var channel = channel(new H02ExtendedFrameDecoder());
            verifyDecode(channel, binary(frame(75, 1) + hex(V1)), binary(frame(75, 1)), buffer(V1));
            assertThrows(DecoderException.class, () -> verifyDecode(channel, buffer(invalid)));
            assertTrue(channel.inboundMessages().isEmpty());
        }
    }

}
