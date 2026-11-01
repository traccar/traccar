package org.traccar.protocol;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.traccar.model.Position;
import org.traccar.storage.QueryIgnore;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TediAis140ForwardingContextTest {

    @Test
    public void testAttachAndTakePreserveRawData() throws Exception {
        Position first = new Position();
        Position second = new Position();
        byte[] rawData = {1, 2, 3};

        TediAis140ForwardingContext.attach(List.of(first, second), rawData);
        assertTrue(first.getAttributes().isEmpty());
        assertTrue(Position.class.getMethod("getTediForwardingData").isAnnotationPresent(QueryIgnore.class));
        assertFalse(new ObjectMapper().writeValueAsString(first).contains("tediForwardingData"));
        rawData[0] = 9;
        byte[] firstData = TediAis140ForwardingContext.take(first);
        assertArrayEquals(new byte[] {1, 2, 3}, firstData);

        assertNull(first.getTediForwardingData());
        assertArrayEquals(new byte[] {1, 2, 3}, TediAis140ForwardingContext.take(second));
        assertNull(TediAis140ForwardingContext.take(second));
    }
}
