package org.traccar.handler.events;

import org.junit.jupiter.api.Test;
import org.traccar.config.Keys;
import org.traccar.model.Device;
import org.traccar.model.Event;
import org.traccar.model.Position;
import org.traccar.session.cache.CacheManager;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class FuelEventHandlerTest {

    private final Device device = new Device();
    private final List<Event> events = new ArrayList<>();
    private final FuelEventHandler handler;

    public FuelEventHandlerTest() {
        CacheManager cache = mock(CacheManager.class);
        when(cache.getObject(Device.class, 1L)).thenReturn(device);
        device.set(Keys.EVENT_FUEL_INCREASE_THRESHOLD.getKey(), 10.0);
        device.set(Keys.EVENT_FUEL_DROP_THRESHOLD.getKey(), 10.0);
        handler = new FuelEventHandler(cache);
    }

    private Position position(String key, double value) {
        Position position = new Position();
        position.setDeviceId(1);
        position.set(key, value);
        return position;
    }

    @Test
    public void testPercentageEventsInLiters() {
        device.set(Keys.FUEL_CAPACITY.getKey(), 80);
        Position low = position(Position.KEY_FUEL_LEVEL, 0);
        Position high = position(Position.KEY_FUEL_LEVEL, 12.5);
        handler.onPosition(high, low, events::add);
        handler.onPosition(low, high, events::add);
        assertEquals(2, events.size());
        assertEquals(Event.TYPE_DEVICE_FUEL_INCREASE, events.getFirst().getType());
        assertEquals(0, events.getFirst().getDouble("before"));
        assertEquals(10, events.getFirst().getDouble("after"));
        assertEquals(Event.TYPE_DEVICE_FUEL_DROP, events.getLast().getType());
        assertEquals(10, events.getLast().getDouble("before"));
        assertEquals(0, events.getLast().getDouble("after"));
    }

    @Test
    public void testMissingCapacityAndFuelPriority() {
        Position low = position(Position.KEY_FUEL_LEVEL, 20);
        Position high = position(Position.KEY_FUEL_LEVEL, 80);
        handler.onPosition(high, low, events::add);
        device.set(Keys.FUEL_CAPACITY.getKey(), 80);
        low.set(Position.KEY_FUEL, 30);
        high.set(Position.KEY_FUEL, 31);
        handler.onPosition(high, low, events::add);
        handler.onPosition(high, null, events::add);
        handler.onPosition(position(Position.KEY_FUEL_LEVEL, 50), position(Position.KEY_FUEL, 10), events::add);
        assertEquals(0, events.size());
    }

}
