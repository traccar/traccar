package org.traccar.handler;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.traccar.config.Keys;
import org.traccar.model.Device;
import org.traccar.model.Position;
import org.traccar.session.cache.CacheManager;

import java.time.Instant;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class CopyAttributesHandlerTest {

    private CopyAttributesHandler handler;

    private static Position positionAt(String time) {
        var position = new Position();
        position.setDeviceId(1);
        position.setFixTime(Date.from(Instant.parse("2026-01-01T" + time + "Z")));
        return position;
    }

    @BeforeEach
    public void setUp() {
        var device = new Device();
        device.set(Keys.PROCESSING_COPY_ATTRIBUTES.getKey(), Position.KEY_DRIVER_UNIQUE_ID);
        var last = positionAt("12:00:00");
        last.set(Position.KEY_DRIVER_UNIQUE_ID, "cached");

        var cacheManager = mock(CacheManager.class);
        when(cacheManager.getObject(Device.class, 1L)).thenReturn(device);
        when(cacheManager.getPosition(1L)).thenReturn(last);
        handler = new CopyAttributesHandler(cacheManager);
    }

    @Test
    public void testEarlierFix() {
        var position = positionAt("11:00:00");
        handler.onPosition(position, p -> {});
        assertFalse(position.hasAttribute(Position.KEY_DRIVER_UNIQUE_ID));
    }

    @Test
    public void testEqualFixTime() {
        var position = positionAt("12:00:00");
        handler.onPosition(position, p -> {});
        assertEquals("cached", position.getString(Position.KEY_DRIVER_UNIQUE_ID));
    }

    @Test
    public void testLaterFix() {
        var position = positionAt("13:00:00");
        handler.onPosition(position, p -> {});
        assertEquals("cached", position.getString(Position.KEY_DRIVER_UNIQUE_ID));
    }

    @Test
    public void testExplicitDriverId() {
        var position = positionAt("13:00:00");
        position.set(Position.KEY_DRIVER_UNIQUE_ID, "incoming");
        handler.onPosition(position, p -> {});
        assertEquals("incoming", position.getString(Position.KEY_DRIVER_UNIQUE_ID));
    }

}
