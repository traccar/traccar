package org.traccar.protocol;

import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;
import org.traccar.config.Config;
import org.traccar.model.Position;
import org.traccar.session.cache.CacheManager;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

public class MiningGpsForwarderTest {

    @Test
    public void testHealthPacketIsNotForwardedByDirectForwarder() {
        Client client = mock(Client.class);
        CacheManager cacheManager = mock(CacheManager.class);
        Position position = new Position();
        position.setDeviceId(1);
        position.set("packetType", "HEALTH");

        MiningGpsForwarder.forwardResult(new Config(), client, cacheManager, position, "raw health packet");

        verifyNoInteractions(client, cacheManager);
    }

    @Test
    public void testHealthPacketIsSkippedByAuditedForwarder() {
        Position position = new Position();
        position.set("packetType", "HEALTH");

        ForwardingResult result = MiningGpsForwarder.forwardResultInlineAudited(
                new Config(), null, null, position, "raw health packet");

        assertEquals("SKIPPED", result.status());
        assertEquals("Health packet is stored but not forwarded", result.responseMessage());
    }

    @Test
    public void testResponseBodyReadIsBounded() throws Exception {
        Response response = mock(Response.class);
        when(response.hasEntity()).thenReturn(true);
        when(response.readEntity(java.io.InputStream.class))
                .thenReturn(new ByteArrayInputStream("x".repeat(100_000).getBytes(StandardCharsets.UTF_8)));

        assertEquals(4096, MiningGpsForwarder.readResponseMessage(response).length());
    }
}
