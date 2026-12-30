/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.traccar.protocol;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.TooLongFrameException;
import org.traccar.BaseFrameDecoder;
import org.traccar.BaseProtocol;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Optional, connection-local H02 extended binary framing. A frame's TCP read size is not a delimiter.
 * Two coherent records confirm the length. A complete matching V1 text at a unique candidate boundary
 * may release the first record and text provisionally, without waiting for the second binary record.
 * No response is generated here and the legacy framer remains a separate default path.
 */
public class H02ExtendedFrameDecoder extends BaseFrameDecoder {

    private static final int MESSAGE_SHORT = 32;
    private static final int MESSAGE_EXTENDED = 73;
    private static final int MESSAGE_EXTENDED_POWER = 75;
    private static final int[] CANDIDATE_LENGTHS = {32, 42, 45, 46, 48, MESSAGE_EXTENDED, MESSAGE_EXTENDED_POWER};
    private static final int MAX_TEXT_LENGTH = BaseProtocol.MAX_FRAME_LENGTH;
    private static final int MAX_V1_WITNESS_LENGTH = 256;
    private static final int MAX_V1_FIELDS = 32;
    private static final int MAX_V1_FIELD_LENGTH = 64;
    private static final int MAX_INTERLEAVED_TEXTS = 8;
    private static final int MAX_PROBE_LENGTH = 2 * MESSAGE_EXTENDED_POWER
            + MAX_INTERLEAVED_TEXTS * MAX_TEXT_LENGTH + 128;
    private static final Pattern TEXT_HEADER = Pattern.compile(
            "\\*[^,\\r\\n]{2},(?:[0-9]{15}|[0-9]{10}),([A-Za-z0-9]{1,6})(?:,|#)");
    private static final Pattern V1_HEADER = Pattern.compile("\\*[A-Za-z0-9]{2},(?:[0-9]{10}|[0-9]{15}),V1,");
    private static final Set<String> TEXT_TYPES = Set.of(
            "V0", "V1", "V2", "V3", "V4", "V5", "V6", "NBR", "LINK", "VP1", "HTBT", "SMS", "BASE");

    private enum Candidate {
        REJECTED, PENDING, BLOCKED, CONFIRMED
    }

    private int messageLength;
    private String uniqueId;
    // Nonnegative until the next complete binary record corroborates a V1-assisted hypothesis.
    private int provisionalCounter = -1;
    private boolean provisionalFirst;
    private int provisionalTexts;
    private boolean afterText;
    private boolean failed;

    public H02ExtendedFrameDecoder() {
        super(MAX_PROBE_LENGTH);
    }

    private static boolean extended(int length) {
        return length == MESSAGE_EXTENDED || length == MESSAGE_EXTENDED_POWER;
    }

    private static boolean bcd(ByteBuf buf, int index, int count) {
        for (int i = index; i < index + count; i++) {
            int value = buf.getUnsignedByte(i);
            if ((value >> 4) > 9 || (value & 0x0F) > 9) {
                return false;
            }
        }
        return true;
    }

    private static int decimal(int value) {
        return (value >> 4) * 10 + (value & 0x0F);
    }

    private static String identifier(ByteBuf buf, int start, int length) {
        int width = length == 42 ? 8 : 5;
        String id = ByteBufUtil.hexDump(buf, start + 1, width);
        return width == 8 ? id.substring(0, 15) : id;
    }

    private static int headerLength(int length) {
        return length == 42 ? 32 : 29;
    }

    // Necessary sanity conditions, not a checksum or proof of a protocol version.
    private static boolean plausibleHeader(ByteBuf buf, int start, int length) {
        int shift = length == 42 ? 3 : 0;
        if (buf.getUnsignedByte(start) != '$' || !bcd(buf, start + 1, length == 42 ? 7 : 5)
                || length == 42 && (buf.getUnsignedByte(start + 8) >> 4) > 9
                || !bcd(buf, start + 6 + shift, 6)) {
            return false;
        }
        int hour = decimal(buf.getUnsignedByte(start + 6 + shift));
        int minute = decimal(buf.getUnsignedByte(start + 7 + shift));
        int second = decimal(buf.getUnsignedByte(start + 8 + shift));
        int day = decimal(buf.getUnsignedByte(start + 9 + shift));
        int month = decimal(buf.getUnsignedByte(start + 10 + shift));
        return hour <= 23 && minute <= 59 && second <= 59 && day >= 1 && day <= 31 && month >= 1 && month <= 12
                && bcd(buf, start + 12 + shift, 4) && bcd(buf, start + 17 + shift, 4)
                && (buf.getUnsignedByte(start + 21 + shift) >> 4) <= 9 && bcd(buf, start + 22 + shift, 3);
    }

    private static boolean plausibleText(ByteBuf buf, int start, int end) {
        for (int i = start; i < end; i++) {
            int value = buf.getUnsignedByte(i);
            if (value < 32 || value > 126) {
                return false;
            }
        }
        var matcher = TEXT_HEADER.matcher(buf.toString(start, end - start, StandardCharsets.US_ASCII));
        return matcher.lookingAt() && TEXT_TYPES.contains(matcher.group(1).toUpperCase(Locale.ROOT));
    }

    private static boolean fullV1Witness(ByteBuf buf, int start, int end, String id) {
        if (end - start > MAX_V1_WITNESS_LENGTH || buf.getUnsignedByte(end - 1) != '#') {
            return false;
        }
        int fields = 1;
        int fieldLength = 0;
        for (int i = start; i < end; i++) {
            int value = buf.getUnsignedByte(i);
            if (value < 32 || value > 126 || i > start && i < end - 1
                    && (value == '*' || value == '$' || value == '#' || value == '\\')) {
                return false;
            }
            if (value == ',') {
                if (++fields > MAX_V1_FIELDS) {
                    return false;
                }
                fieldLength = 0;
            } else if (++fieldLength > MAX_V1_FIELD_LENGTH) {
                return false;
            }
        }
        String text = buf.toString(start, end - start, StandardCharsets.US_ASCII);
        return V1_HEADER.matcher(text).lookingAt() && H02ProtocolDecoder.matchesV1(text, id);
    }

    private static Candidate candidate(ByteBuf buf, int start, int end, int length) {
        if (end - start < headerLength(length)) {
            return Candidate.PENDING;
        }
        if (!plausibleHeader(buf, start, length)) {
            return Candidate.REJECTED;
        }
        if (end - start < length) {
            return Candidate.PENDING;
        }

        int next = start + length;
        int texts = 0;
        while (next < end) {
            int marker = buf.getUnsignedByte(next);
            if (texts > 0 && (marker == '\r' || marker == '\n')) {
                next++;
            } else if (marker == '*') {
                int textEnd = buf.indexOf(next + 1, Math.min(end, next + MAX_TEXT_LENGTH), (byte) '#');
                if (textEnd < 0) {
                    return end - next >= MAX_TEXT_LENGTH ? Candidate.BLOCKED : Candidate.PENDING;
                }
                if (texts == MAX_INTERLEAVED_TEXTS || !plausibleText(buf, next, textEnd + 1)) {
                    return Candidate.BLOCKED;
                }
                texts++;
                next = textEnd + 1;
            } else {
                break;
            }
        }
        if (next == end) {
            return Candidate.PENDING;
        }
        if (buf.getUnsignedByte(next) == 'X') {
            return Candidate.BLOCKED;
        }
        if (buf.getUnsignedByte(next) != '$') {
            return Candidate.REJECTED;
        }
        if (end - next < headerLength(length)) {
            return Candidate.PENDING;
        }
        if (!plausibleHeader(buf, next, length)
                || !identifier(buf, start, length).equals(identifier(buf, next, length))) {
            return Candidate.REJECTED;
        }
        if (end - next < length) {
            return Candidate.PENDING;
        }
        if (!extended(length)) {
            return Candidate.BLOCKED;
        }
        int delta = (buf.getUnsignedByte(next + length - 1) - buf.getUnsignedByte(start + length - 1)) & 0xFF;
        return delta == 1 ? Candidate.CONFIRMED : Candidate.BLOCKED;
    }

    private static boolean provisionalWitness(ByteBuf buf, int start, int end, int length) {
        int textStart = start + length;
        if (end <= textStart || !plausibleHeader(buf, start, length) || buf.getUnsignedByte(textStart) != '*') {
            return false;
        }
        int textEnd = buf.indexOf(textStart + 1, Math.min(end, textStart + MAX_V1_WITNESS_LENGTH), (byte) '#');
        if (textEnd < 0 || !fullV1Witness(buf, textStart, textEnd + 1, identifier(buf, start, length))) {
            return false;
        }
        // Check the exact witness prefix, not any subsequently coalesced bytes. Pending or blocked
        // alternatives cannot be discarded. The winning hypothesis still awaits its second record.
        int witnessEnd = textEnd + 1;
        if (candidate(buf, start, witnessEnd, length) != Candidate.PENDING) {
            return false;
        }
        for (int otherLength : CANDIDATE_LENGTHS) {
            if (otherLength != length && candidate(buf, start, witnessEnd, otherLength) != Candidate.REJECTED) {
                return false;
            }
        }
        return true;
    }

    private CorruptedFrameException fail(String message) {
        failed = true;
        return new CorruptedFrameException(message);
    }

    private TooLongFrameException tooLong() {
        failed = true;
        return new TooLongFrameException("H02 extended frame exceeds probe or text limit");
    }

    private void determineLength(ByteBuf buf) {
        int start = buf.readerIndex();
        int end = start + Math.min(buf.readableBytes(), MAX_PROBE_LENGTH);
        int witnessed = 0;
        for (int length : CANDIDATE_LENGTHS) {
            if (extended(length) && provisionalWitness(buf, start, end, length)) {
                if (witnessed != 0) {
                    throw fail("Ambiguous H02 V1-assisted message length");
                }
                witnessed = length;
            }
        }
        if (witnessed != 0) {
            messageLength = witnessed;
            uniqueId = identifier(buf, start, witnessed);
            provisionalCounter = buf.getUnsignedByte(start + witnessed - 1);
            provisionalFirst = true;
            return;
        }
        int confirmed = 0;
        int rejected = 0;
        int rejectedExtended = 0;
        int selected = 0;
        boolean blocked = false;
        for (int length : CANDIDATE_LENGTHS) {
            Candidate result = candidate(buf, start, end, length);
            if (result == Candidate.REJECTED) {
                rejected++;
                if (extended(length)) {
                    rejectedExtended++;
                }
            } else if (result == Candidate.BLOCKED) {
                blocked = true;
            } else if (result == Candidate.CONFIRMED) {
                confirmed++;
                selected = length;
            }
        }
        if (confirmed == 1 && rejected == CANDIDATE_LENGTHS.length - 1) {
            messageLength = selected;
            uniqueId = identifier(buf, start, selected);
        } else if (blocked || confirmed > 1 || rejectedExtended == 2) {
            throw fail("Unable to uniquely confirm H02 extended message length");
        } else if (buf.readableBytes() >= MAX_PROBE_LENGTH) {
            throw tooLong();
        }
    }

    @Override
    protected Object decode(ChannelHandlerContext ctx, Channel channel, ByteBuf buf) {
        if (failed) {
            return null;
        }
        if (afterText) {
            while (buf.isReadable() && (buf.getByte(buf.readerIndex()) == '\r'
                    || buf.getByte(buf.readerIndex()) == '\n')) {
                buf.skipBytes(1);
            }
            if (!buf.isReadable()) {
                return null;
            }
            afterText = false;
        }
        if (!buf.isReadable()) {
            return null;
        }
        int start = buf.readerIndex();
        switch (buf.getUnsignedByte(start)) {
            case '*' -> {
                // At a known frame boundary, ordinary H02 text can be returned immediately.
                int end = buf.indexOf(start + 1, start + Math.min(buf.readableBytes(), MAX_TEXT_LENGTH), (byte) '#');
                if (end >= 0) {
                    if (provisionalCounter >= 0) {
                        if (provisionalTexts == MAX_INTERLEAVED_TEXTS || !plausibleText(buf, start, end + 1)) {
                            throw fail("Unexpected text before H02 provisional confirmation");
                        }
                        provisionalTexts++;
                    }
                    afterText = true;
                    return buf.readRetainedSlice(end + 1 - start);
                }
                if (buf.readableBytes() >= MAX_TEXT_LENGTH) {
                    throw tooLong();
                }
            }
            case '$' -> {
                if (messageLength == 0) {
                    determineLength(buf);
                }
                if (messageLength != 0 && buf.readableBytes() >= messageLength) {
                    if (!plausibleHeader(buf, start, messageLength)
                            || !uniqueId.equals(identifier(buf, start, messageLength))) {
                        throw fail("H02 extended header or identifier changed");
                    }
                    if (provisionalFirst) {
                        provisionalFirst = false;
                    } else if (provisionalCounter >= 0) {
                        int delta = (buf.getUnsignedByte(start + messageLength - 1) - provisionalCounter) & 0xFF;
                        if (delta != 1) {
                            throw fail("H02 V1-assisted length not corroborated by the next record");
                        }
                        provisionalCounter = -1;
                        provisionalTexts = 0;
                    }
                    return buf.readRetainedSlice(messageLength);
                }
            }
            case 'X' -> {
                if (provisionalCounter >= 0) {
                    throw fail("Unexpected X frame before H02 provisional confirmation");
                }
                if (buf.readableBytes() >= MESSAGE_SHORT) {
                    return buf.readRetainedSlice(MESSAGE_SHORT);
                }
            }
            default -> throw fail("Unexpected H02 extended frame boundary");
        }
        return null;
    }

    @Override
    protected void decodeLast(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) throws Exception {
        if (!failed) {
            super.decodeLast(ctx, in, out);
            if (in.isReadable() || provisionalCounter >= 0) {
                throw fail("Incomplete or unconfirmed H02 extended frame at connection close");
            }
        }
    }

}
