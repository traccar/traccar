package org.traccar.storage;

import org.junit.jupiter.api.Test;
import org.traccar.model.Device;
import org.traccar.model.Position;
import org.traccar.model.RevokedToken;
import org.traccar.model.Server;
import org.traccar.storage.query.Columns;
import org.traccar.storage.query.Condition;
import org.traccar.storage.query.Request;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;

public class MemoryStorageTest {

    private static Request findRequest(long id) {
        return new Request(new Columns.All(), new Condition.Equals("id", id));
    }

    @Test
    public void testReadReturnsCopy() throws Exception {
        MemoryStorage storage = new MemoryStorage();
        Device device = new Device();
        long id = storage.addObject(device, new Request(new Columns.Exclude("id")));

        Device first = storage.getObject(Device.class, findRequest(id));
        Device second = storage.getObject(Device.class, findRequest(id));

        assertNotSame(first, second);
    }

    @Test
    public void testAddObjectStoresCopy() throws Exception {
        MemoryStorage storage = new MemoryStorage();
        Device device = new Device();
        device.setName("original");
        long id = storage.addObject(device, new Request(new Columns.Exclude("id")));

        device.setName("modified");

        assertEquals("original", storage.getObject(Device.class, findRequest(id)).getName());
    }

    @Test
    public void testUpdateObjectStoresCopy() throws Exception {
        MemoryStorage storage = new MemoryStorage();
        Device device = new Device();
        device.setName("original");
        long id = storage.addObject(device, new Request(new Columns.Exclude("id")));

        Device update = new Device();
        update.setName("updated");
        storage.updateObject(update, new Request(
                new Columns.Include("name"), new Condition.Equals("id", id)));

        update.setName("modified");

        assertEquals("updated", storage.getObject(Device.class, findRequest(id)).getName());
    }

    @Test
    public void testCopyAttributes() throws Exception {
        MemoryStorage storage = new MemoryStorage();
        Device device = new Device();
        List<Integer> values = new ArrayList<>(List.of(1, 2));
        device.getAttributes().put("values", values);
        long id = storage.addObject(device, new Request(new Columns.Exclude("id")));

        values.add(3);

        assertEquals(List.of(1, 2), storage.getObject(Device.class, findRequest(id)).getAttributes().get("values"));
    }

    @Test
    public void testCopyPosition() throws Exception {
        MemoryStorage storage = new MemoryStorage();
        Position position = new Position();
        position.setDeviceId(1);
        position.setFixTime(new Date(1000));
        List<Long> geofenceIds = new ArrayList<>(List.of(1L));
        position.setGeofenceIds(geofenceIds);
        long id = storage.addObject(position, new Request(new Columns.Exclude("id")));

        geofenceIds.add(2L);

        assertEquals(List.of(1L), storage.getObject(Position.class, findRequest(id)).getGeofenceIds());
    }

    @Test
    public void testAddObjectWithExplicitId() throws Exception {
        MemoryStorage storage = new MemoryStorage();
        RevokedToken token = new RevokedToken();
        token.setId(42);
        storage.addObject(token, new Request(new Columns.Include("id")));

        assertNotNull(storage.getObject(RevokedToken.class, findRequest(42)));
    }

    @Test
    public void testAddObjectGeneratesId() throws Exception {
        MemoryStorage storage = new MemoryStorage();
        RevokedToken token = new RevokedToken();
        token.setId(42);
        long id = storage.addObject(token, new Request(new Columns.Exclude("id")));

        assertNotNull(storage.getObject(RevokedToken.class, findRequest(id)));
    }

    @Test
    public void testCopyDate() throws Exception {
        MemoryStorage storage = new MemoryStorage();
        Device device = new Device();
        Date expirationTime = new Date(1000);
        device.setExpirationTime(expirationTime);
        long id = storage.addObject(device, new Request(new Columns.Exclude("id")));

        expirationTime.setTime(2000);

        assertEquals(1000, storage.getObject(Device.class, findRequest(id)).getExpirationTime().getTime());
    }

    @Test
    public void testCopyArray() throws Exception {
        MemoryStorage storage = new MemoryStorage();
        Server server = storage.getObject(Server.class, findRequest(1));
        long[] storageSpace = {1, 2};
        server.setStorageSpace(storageSpace);
        storage.updateObject(server, new Request(
                new Columns.Include("storageSpace"), new Condition.Equals("id", 1L)));

        storageSpace[0] = 9;

        assertArrayEquals(new long[] {1, 2}, storage.getObject(Server.class, findRequest(1)).getStorageSpace());
    }

}
