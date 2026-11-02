package org.traccar.protocol;

import io.netty.handler.codec.http.HttpMethod;
import io.netty.util.ReferenceCountUtil;
import org.junit.jupiter.api.Test;
import org.traccar.Protocol;
import org.traccar.ProtocolTest;
import org.traccar.model.Position;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class TediAis140HttpProtocolDecoderTest extends ProtocolTest {

    @Test
    public void testDecode() throws Exception {

        var decoder = inject(new TediAis140HttpProtocolDecoder(null));

        // LOGIN DATA STRING
        verifyPosition(decoder, request(HttpMethod.POST, "/", buffer(
                "$KA01AB1234$867530912345678$2.3.1$1.1$13.082680$N$80.270718$E$")));

        // GENERAL DATA STRING
        verifyPosition(decoder, request(HttpMethod.POST, "/", buffer(
                "$,10,TEDI,2.3.1,NR,01,L,867530912345678,KA01AB1234,1,07082026,092530,"
                + "13.082680,N,80.270718,E,48.5,135.25,12,18.7,1.2,0.8,AIRTEL,1,1,13.8,4.2,0,27,"
                + "404,45,1A2B,12345678,1A2A,22,1A29,20,1A28,18,1A27,16,1010,01,000321,0000,*")));

        // HEALTH DATA STRING
        verifyAttribute(decoder, request(HttpMethod.POST, "/", buffer(
                "$,101,TEDI,2.3.1,867530912345678,82,20,37,15,90,1010,0.75,1.20,*")),
                Position.KEY_BATTERY_LEVEL, 82);

        // OVER THE AIR PARAMETER CHANGE ALERT DATA STRING
        verifyAttribute(decoder, request(HttpMethod.POST, "/", buffer(
                "$,PC,12,867530912345678,1,10.20.30.40,07082026,093015,SET UR:30,*")),
                Position.KEY_RESULT, "SET UR:30");

        // BATCH PACKET FORMAT (3 sub-packets) - concatenated with only "$," between them,
        // exactly as the device sends it on the wire (no line breaks)
        verifyPositions(decoder, request(HttpMethod.POST, "/", buffer(
                "$,BTH,862567078088247,003,"
                + "$,01,L,1,070826,093000,13.082680,N,80.270718,E,404,045,1A2B,12345678,"
                + "048.50,135.25,12,01,27,1,1,M,0018.70,AIRTEL,"
                + "$,02,H,1,070826,092900,13.081950,N,80.269850,E,404,045,1A2A,12345679,"
                + "032.75,120.50,10,02,24,1,1,M,0017.90,AIRTEL,"
                + "$,07,H,1,070826,092800,13.081200,N,80.269100,E,404,045,1A29,12345680,"
                + "000.00,000.00,08,03,22,0,1,S,0017.20,AIRTEL*")));
    }

    @Test
    public void testDropsPacketWithZeroCoordinates() throws Exception {
        Protocol protocol = mock(Protocol.class);
        when(protocol.getName()).thenReturn("tediais140http");
        var decoder = inject(new TediAis140HttpProtocolDecoder(protocol));
        var request = zeroCoordinateRequest();

        try {
            assertNull(decoder.decode(null, null, request));
        } finally {
            ReferenceCountUtil.release(request);
        }
    }

    @Test
    public void testMiningHttpAlsoDropsPacketWithZeroCoordinates() throws Exception {
        Protocol protocol = mock(Protocol.class);
        when(protocol.getName()).thenReturn("tediais140mininghttp");
        var decoder = inject(new TediAis140MiningHttpProtocolDecoder(protocol));
        var request = zeroCoordinateRequest();

        try {
            assertNull(decoder.decode(null, null, request));
        } finally {
            ReferenceCountUtil.release(request);
        }
    }

    @Test
    public void testBatchDropsOnlyPacketsWithZeroCoordinates() throws Exception {
        Protocol protocol = mock(Protocol.class);
        when(protocol.getName()).thenReturn("tediais140http");
        var decoder = inject(new TediAis140HttpProtocolDecoder(protocol));
        var request = request(HttpMethod.POST, "/", buffer(
                "$,BTH,862567078088247,002,"
                        + "$,01,L,1,070826,093000,0.0,N,0.0,E,404,045,1A2B,12345678,"
                        + "048.50,135.25,12,01,27,1,1,M,0018.70,AIRTEL,"
                        + "$,02,H,1,070826,092900,13.081950,N,80.269850,E,404,045,1A2A,12345679,"
                        + "032.75,120.50,10,02,24,1,1,M,0017.90,AIRTEL*"));

        try {
            var result = (java.util.List<?>) decoder.decode(null, null, request);
            assertEquals(1, result.size());
            Position position = (Position) result.getFirst();
            assertEquals(13.081950, position.getLatitude());
            assertEquals(80.269850, position.getLongitude());
        } finally {
            ReferenceCountUtil.release(request);
        }
    }

    private io.netty.handler.codec.http.FullHttpRequest zeroCoordinateRequest() {
        return request(HttpMethod.POST, "/", buffer(
                "$,10,TEDI,2.3.1,NR,01,L,867530912345678,KA01AB1234,1,07082026,092530,"
                        + "0.0,N,0.0,E,48.5,135.25,12,18.7,1.2,0.8,AIRTEL,1,1,13.8,4.2,0,27,"
                        + "404,45,1A2B,12345678,1A2A,22,1A29,20,1A28,18,1A27,16,1010,01,000321,0000,*"));
    }

}
