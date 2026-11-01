package org.traccar.protocol;

import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class MiningGpsForwarderTest {

    @Test
    public void testResponseBodyReadIsBounded() throws Exception {
        Response response = mock(Response.class);
        when(response.hasEntity()).thenReturn(true);
        when(response.readEntity(java.io.InputStream.class))
                .thenReturn(new ByteArrayInputStream("x".repeat(100_000).getBytes(StandardCharsets.UTF_8)));

        assertEquals(4096, MiningGpsForwarder.readResponseMessage(response).length());
    }
}
