package org.traccar.reports;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.velocity.app.VelocityEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.traccar.BaseTest;
import org.traccar.api.security.PermissionsService;
import org.traccar.config.Config;
import org.traccar.config.Keys;
import org.traccar.model.Device;
import org.traccar.model.Position;
import org.traccar.model.Server;
import org.traccar.model.User;
import org.traccar.reports.common.ReportUtils;
import org.traccar.reports.model.TripReportItem;
import org.traccar.storage.Storage;
import org.traccar.storage.StorageException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

public class ExcelExportTest extends BaseTest {

    private Config config;
    private Storage storage;
    private ReportUtils reportUtils;

    @BeforeEach
    public void init() throws StorageException {
        config = mock(Config.class);
        when(config.getString(Keys.TEMPLATES_ROOT)).thenReturn("templates");
        storage = mock(Storage.class);
        PermissionsService permissionsService = mock(PermissionsService.class);
        when(permissionsService.getServer()).thenReturn(new Server());
        when(permissionsService.getUser(anyLong())).thenReturn(new User());
        reportUtils = spy(new ReportUtils(config, storage, permissionsService, new VelocityEngine(), null));
    }

    private static String getVersionSuffix() {
        try {
            Class.forName("org.jxls.transform.poi.JxlsPoiTemplateFillerBuilder");
            return "jxls3";
        } catch (ClassNotFoundException e) {
            return "jxls2";
        }
    }

    private static List<String> readAllCells(byte[] excel) throws IOException {
        List<String> cells = new ArrayList<>();
        DataFormatter formatter = new DataFormatter();
        try (Workbook workbook = new XSSFWorkbook(new ByteArrayInputStream(excel))) {
            for (Sheet sheet : workbook) {
                for (Row row : sheet) {
                    for (Cell cell : row) {
                        cells.add(formatter.formatCellValue(cell));
                    }
                }
            }
        }
        return cells;
    }

    @Test
    public void testDevicesExcelContainsDevice() throws Exception {
        Device device = new Device();
        device.setId(1);
        device.setName("Truck 1");
        device.setUniqueId("123456789");
        when(storage.getObjects(eq(Device.class), any())).thenReturn(List.of(device));
        when(storage.getObjects(eq(Position.class), any())).thenReturn(List.of());

        var output = new ByteArrayOutputStream();
        new DevicesReportProvider(config, reportUtils, storage).getExcel(output, 1);

        byte[] bytes = output.toByteArray();

        // Save export file named dynamically by JXLS version
        File reportsDir = new File("target/reports-export");
        reportsDir.mkdirs();
        String filename = "devices_" + getVersionSuffix() + ".xlsx";
        try (FileOutputStream fos = new FileOutputStream(new File(reportsDir, filename))) {
            fos.write(bytes);
        }

        List<String> cells = readAllCells(bytes);
        assertTrue(cells.contains("Truck 1"), "device name missing from Excel export");
        assertTrue(cells.contains("123456789"), "device identifier missing from Excel export");
    }

    @Test
    public void testTripsExcelContainsDevice() throws Exception {
        Date from = new Date(System.currentTimeMillis() - 86400000);
        Date to = new Date();

        Device device = new Device();
        device.setId(1);
        device.setName("Truck 1");
        device.setUniqueId("123456789");
        when(storage.getObjects(eq(Device.class), any())).thenReturn(List.of(device));

        // Position 1: Start point (Kuala Lumpur)
        Position p1 = new Position();
        p1.setTime(new Date(from.getTime() + 1000));
        p1.setLatitude(3.1390);
        p1.setLongitude(101.6869);

        // Position 2: End point (Petaling Jaya)
        Position p2 = new Position();
        p2.setTime(new Date(from.getTime() + 1800000));
        p2.setLatitude(3.1400);
        p2.setLongitude(101.6880);

        // The Trip created from Position 1 to Position 2
        TripReportItem trip = new TripReportItem();
        trip.setDeviceId(1);
        trip.setDeviceName("Truck 1");
        trip.setDistance(15000.0);
        trip.setAverageSpeed(25.0);
        trip.setMaxSpeed(45.0);
        trip.setDuration(1800000);
        trip.setStartTime(p1.getFixTime());
        trip.setEndTime(p2.getFixTime());
        trip.setStartLat(p1.getLatitude());
        trip.setStartLon(p1.getLongitude());
        trip.setEndLat(p2.getLatitude());
        trip.setEndLon(p2.getLongitude());
        trip.setStartAddress("Kuala Lumpur");
        trip.setEndAddress("Petaling Jaya");
        doReturn(List.of(trip)).when(reportUtils).detectTripsAndStops(any(), any(), any(), eq(TripReportItem.class));

        var output = new ByteArrayOutputStream();
        new TripsReportProvider(config, reportUtils, storage).getExcel(
                output, 1, List.of(1L), List.of(), from, to);

        byte[] bytes = output.toByteArray();

        // Save export file named dynamically by JXLS version
        File reportsDir = new File("target/reports-export");
        reportsDir.mkdirs();
        String filename = "trips_" + getVersionSuffix() + ".xlsx";
        try (FileOutputStream fos = new FileOutputStream(new File(reportsDir, filename))) {
            fos.write(bytes);
        }

        try (Workbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            assertEquals("Truck 1", workbook.getSheetAt(0).getSheetName());
        }

        List<String> cells = readAllCells(bytes);
        assertTrue(cells.contains("Truck 1"), "device name missing from Excel export");
        assertTrue(cells.contains("Trips"), "report type missing from Excel export");
        assertTrue(cells.contains("Kuala Lumpur"), "trip start address missing from Excel export");
        assertTrue(cells.contains("Petaling Jaya"), "trip end address missing from Excel export");
    }
}
