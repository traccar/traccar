package org.traccar.reports;

import org.junit.jupiter.api.Test;
import org.traccar.config.Config;
import org.traccar.model.Device;
import org.traccar.model.Geofence;
import org.traccar.model.Position;
import org.traccar.storage.Storage;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.TimeZone;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class GpxExportProviderTest {

    @Test
    public void testGenerateOutput() throws Exception {
        Storage storage = mock(Storage.class);

        Device device = new Device();
        device.setName("A & B <test>");
        when(storage.getObject(eq(Device.class), any())).thenReturn(device);

        Position position = new Position();
        position.setFixTime(new Date(0));
        position.setLatitude(10.5);
        position.setLongitude(20.25);
        position.setAltitude(30.75);
        when(storage.getObjectsStream(eq(Position.class), any())).thenReturn(Stream.of(position));

        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        TimeZone defaultTimeZone = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        try {
            new GpxExportProvider(mock(Config.class), storage).generate(
                    outputStream, 1, 1, 0, new Date(0), new Date(60_000));
        } finally {
            TimeZone.setDefault(defaultTimeZone);
        }

        String result = outputStream.toString(StandardCharsets.UTF_8);
        String expected = "<?xml version='1.0' encoding='UTF-8'?>"
                + "<gpx version=\"1.0\">"
                + "<trk>"
                + "<name>A &amp; B &lt;test></name>"
                + "<trkseg>"
                + "<trkpt lat=\"10.5\" lon=\"20.25\">"
                + "<ele>30.75</ele>"
                + "<time>1970-01-01T00:00:00Z</time>"
                + "</trkpt>"
                + "</trkseg>"
                + "</trk>"
                + "</gpx>";

        assertEquals(expected, result);
    }

    @Test
    public void testMissingGeofence() throws Exception {
        assertFalse(generateWithGeofence(null).contains("<trkpt"));
    }

    @Test
    public void testPositionInsideGeofence() throws Exception {
        Geofence geofence = new Geofence();
        geofence.setArea("CIRCLE (10.5 20.25, 100)");
        assertTrue(generateWithGeofence(geofence).contains("<trkpt"));
    }

    private String generateWithGeofence(Geofence geofence) throws Exception {
        Storage storage = mock(Storage.class);
        Device device = new Device();
        device.setName("Device");
        when(storage.getObject(eq(Device.class), any())).thenReturn(device);
        when(storage.getObject(eq(Geofence.class), any())).thenReturn(geofence);

        Position position = new Position();
        position.setFixTime(new Date(0));
        position.setLatitude(10.5);
        position.setLongitude(20.25);
        when(storage.getObjectsStream(eq(Position.class), any())).thenReturn(Stream.of(position));

        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        new GpxExportProvider(mock(Config.class), storage).generate(
                outputStream, 1, 1, 42, new Date(0), new Date(60_000));
        return outputStream.toString(StandardCharsets.UTF_8);
    }
}
