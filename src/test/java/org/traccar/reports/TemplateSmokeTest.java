package org.traccar.reports;

import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.velocity.app.VelocityEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.traccar.BaseTest;
import org.traccar.api.security.PermissionsService;
import org.traccar.config.Config;
import org.traccar.model.Server;
import org.traccar.model.User;
import org.traccar.reports.common.ReportUtils;
import org.traccar.reports.model.DeviceReportSection;
import org.traccar.storage.Storage;
import org.traccar.storage.StorageException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class TemplateSmokeTest extends BaseTest {

    private ReportUtils reportUtils;

    @BeforeEach
    public void init() throws StorageException {
        PermissionsService permissionsService = mock(PermissionsService.class);
        when(permissionsService.getServer()).thenReturn(new Server());
        when(permissionsService.getUser(anyLong())).thenReturn(new User());
        reportUtils = new ReportUtils(
                mock(Config.class), mock(Storage.class), permissionsService, new VelocityEngine(), null);
    }

    @ParameterizedTest
    @ValueSource(strings = {"trips.xlsx", "stops.xlsx", "route.xlsx", "events.xlsx"})
    public void testMultiSheetTemplateRenders(String template) throws Exception {
        var section = new DeviceReportSection();
        section.setDeviceName("Truck 1");
        section.setObjects(List.of());

        var context = reportUtils.initializeContext(1);
        context.put("devices", List.of(section));
        context.put("sheetNames", List.of("Truck 1"));
        context.put("from", new Date());
        context.put("to", new Date());
        context.put("positions", Map.of()); // events.xlsx reads positions[...]

        var output = new ByteArrayOutputStream();
        try (var input = new FileInputStream("templates/export/" + template)) {
            reportUtils.processTemplateWithSheets(input, output, context);
        }

        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(output.toByteArray()))) {
            assertEquals(1, workbook.getNumberOfSheets());
            assertEquals("Truck 1", workbook.getSheetAt(0).getSheetName());
        }
    }
}
