/*
 * Copyright 2022 - 2026 Anton Tananaev (anton@traccar.org)
 *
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
package org.traccar.reports;

import org.traccar.config.Config;
import org.traccar.config.Keys;
import org.traccar.helper.model.PositionUtil;
import org.traccar.model.Device;
import org.traccar.model.Geofence;
import org.traccar.model.Point;
import org.traccar.model.Position;
import org.traccar.model.User;
import org.traccar.storage.Storage;
import org.traccar.storage.StorageException;
import org.traccar.storage.query.Columns;
import org.traccar.storage.query.Condition;
import org.traccar.storage.query.Request;

import jakarta.inject.Inject;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.stream.Stream;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;

public class KmlExportProvider {

    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter
            .ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private final Config config;
    private final Storage storage;

    @Inject
    public KmlExportProvider(Config config, Storage storage) {
        this.config = config;
        this.storage = storage;
    }

    public void generate(
            OutputStream outputStream, long userId, long deviceId, long geofenceId, Date from, Date to)
            throws StorageException, XMLStreamException {

        var device = storage.getObject(Device.class, new Request(
                new Columns.All(), new Condition.Equals("id", deviceId)));

        Geofence geofence = geofenceId == 0 ? null : storage.getObject(Geofence.class, new Request(
                new Columns.All(), new Condition.And(
                        new Condition.Equals("id", geofenceId),
                        new Condition.Permission(User.class, userId, Geofence.class))));

        XMLStreamWriter writer = XMLOutputFactory.newFactory()
                .createXMLStreamWriter(outputStream, StandardCharsets.UTF_8.name());

        writer.writeStartDocument(StandardCharsets.UTF_8.name(), "1.0");
        writer.writeStartElement("kml");
        writer.writeDefaultNamespace("http://www.opengis.net/kml/2.2");
        writer.writeStartElement("Document");
        writer.writeStartElement("name");
        writer.writeCharacters(device.getName());
        writer.writeEndElement();
        writer.writeStartElement("Placemark");
        writer.writeStartElement("name");
        writer.writeCharacters(DATE_FORMAT.format(from.toInstant()) + " - " + DATE_FORMAT.format(to.toInstant()));
        writer.writeEndElement();
        writer.writeStartElement("LineString");
        writer.writeStartElement("extrude");
        writer.writeCharacters("1");
        writer.writeEndElement();
        writer.writeStartElement("tessellate");
        writer.writeCharacters("1");
        writer.writeEndElement();
        writer.writeStartElement("altitudeMode");
        writer.writeCharacters("absolute");
        writer.writeEndElement();
        writer.writeStartElement("coordinates");
        try (Stream<Position> positions = PositionUtil.getPositionsStream(
                storage, deviceId, from, to, config.getInteger(Keys.REPORT_MAX_POSITIONS), 0)
                .filter(position -> geofenceId == 0 || geofence != null && geofence.containsPosition(position))) {
            String separator = "";
            for (var iterator = positions.iterator(); iterator.hasNext();) {
                Position position = iterator.next();
                writer.writeCharacters(separator + String.format(
                        "%f,%f,%f", position.getLongitude(), position.getLatitude(), position.getAltitude()));
                separator = " ";
            }
        }
        writer.writeEndElement();
        writer.writeEndElement();
        writer.writeEndElement();
        writer.writeEndElement();
        writer.writeEndElement();
        writer.writeEndDocument();
        writer.flush();
        writer.close();
    }

    public void generatePoints(OutputStream outputStream, long userId)
            throws StorageException, XMLStreamException {
        XMLStreamWriter writer = XMLOutputFactory.newFactory()
                .createXMLStreamWriter(outputStream, StandardCharsets.UTF_8.name());

        writer.writeStartDocument(StandardCharsets.UTF_8.name(), "1.0");
        writer.writeStartElement("kml");
        writer.writeDefaultNamespace("http://www.opengis.net/kml/2.2");
        writer.writeStartElement("Document");
        try (Stream<Point> points = storage.getObjectsStream(Point.class, new Request(
                new Columns.All(), new Condition.Permission(User.class, userId, Point.class)))) {
            for (var iterator = points.iterator(); iterator.hasNext();) {
                Point point = iterator.next();
                writer.writeStartElement("Placemark");
                writer.writeAttribute("id", "point-" + point.getId());
                writer.writeStartElement("name");
                writer.writeCharacters(point.getName());
                writer.writeEndElement();
                if (point.getDescription() != null) {
                    writer.writeStartElement("description");
                    writer.writeCharacters(point.getDescription());
                    writer.writeEndElement();
                }
                writer.writeStartElement("Point");
                writer.writeStartElement("coordinates");
                writer.writeCharacters(point.getLongitude() + "," + point.getLatitude());
                writer.writeEndElement();
                writer.writeEndElement();
                writer.writeEndElement();
            }
        }
        writer.writeEndElement();
        writer.writeEndElement();
        writer.writeEndDocument();
        writer.flush();
        writer.close();
    }

}
