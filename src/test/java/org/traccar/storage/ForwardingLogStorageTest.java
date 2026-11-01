package org.traccar.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.DirectoryResourceAccessor;
import org.junit.jupiter.api.Test;
import org.h2.jdbcx.JdbcDataSource;
import org.traccar.config.Config;
import org.traccar.model.ForwardingLog;
import org.traccar.storage.query.Columns;
import org.traccar.storage.query.Request;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

public class ForwardingLogStorageTest {

    @Test
    public void testInsertOnlyEntryAndOmitNullResponseCode() throws Exception {
        Storage storage = mock(Storage.class);
        CountDownLatch inserted = new CountDownLatch(1);
        doAnswer(invocation -> {
            ForwardingLog entry = invocation.getArgument(0);
            Request request = invocation.getArgument(1);
            assertEquals(15, entry.getPositionId());
            assertEquals(7, entry.getDeviceId());
            assertEquals("mining", entry.getDestination());
            assertEquals("QUEUE_DROPPED", entry.getStatus());
            assertTrue(request.getColumns().getColumns(ForwardingLog.class, "get").contains("errorMessage"));
            assertTrue(request.getColumns().getColumns(ForwardingLog.class, "get").contains("responseCode"));
            assertNull(entry.getResponseCode());
            inserted.countDown();
            return 1L;
        }).when(storage).addObject(any(ForwardingLog.class), any(Request.class));

        ForwardingLogStorage logStorage = new ForwardingLogStorage(4, storage);
        try {
            ForwardingLog entry = new ForwardingLog();
            entry.setPositionId(15);
            entry.setDeviceId(7);
            entry.setDestination("mining");
            entry.setStatus("QUEUE_DROPPED");
            entry.setErrorMessage("queue full");
            logStorage.log(entry);
            assertTrue(inserted.await(5, TimeUnit.SECONDS));
        } finally {
            logStorage.stop();
        }
    }

    @Test
    public void testSuccessfulAndDroppedAuditEntriesPersistExactlyOnce() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:forwardinglogtest;DB_CLOSE_DELAY=-1");
        try (var connection = dataSource.getConnection()) {
            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (Liquibase liquibase = new Liquibase(
                    "changelog-6.16.0.xml",
                    new DirectoryResourceAccessor(Path.of("schema").toAbsolutePath()),
                    database)) {
                liquibase.update(new Contexts());
            }
        }
        Storage storage = new DatabaseStorage(new Config(), dataSource, new ObjectMapper());
        ForwardingLogStorage logStorage = new ForwardingLogStorage(4, storage);
        try {
            ForwardingLog entry = new ForwardingLog();
            entry.setPositionId(15);
            entry.setDeviceId(7);
            entry.setDestination("mining");
            entry.setRequestTime(new java.util.Date());
            entry.setResponseTime(new java.util.Date());
            entry.setStatus("SUCCESS");
            entry.setResponseCode(200);
            entry.setResponseMessage("OK");
            logStorage.log(entry);

            ForwardingLog dropped = new ForwardingLog();
            dropped.setPositionId(16);
            dropped.setDeviceId(7);
            dropped.setDestination("evue");
            dropped.setResponseTime(new java.util.Date());
            dropped.setStatus("QUEUE_DROPPED");
            dropped.setErrorMessage("queue full");
            logStorage.log(dropped);
        } finally {
            logStorage.stop();
        }

        List<ForwardingLog> rows = storage.getObjects(
                ForwardingLog.class, new Request(new Columns.All()));
        assertEquals(2, rows.size());
        ForwardingLog success = rows.stream().filter(row -> row.getPositionId() == 15).findFirst().orElseThrow();
        assertEquals("SUCCESS", success.getStatus());
        assertEquals(200, success.getResponseCode());
        assertEquals("OK", success.getResponseMessage());
        ForwardingLog rejected = rows.stream().filter(row -> row.getPositionId() == 16).findFirst().orElseThrow();
        assertEquals("QUEUE_DROPPED", rejected.getStatus());
        assertNull(rejected.getResponseCode());
    }

    @Test
    public void testDatabaseFailureDoesNotEscapeAuditWriter() throws Exception {
        Storage storage = mock(Storage.class);
        doAnswer(invocation -> {
            throw new StorageException("database unavailable");
        }).when(storage).addObject(any(ForwardingLog.class), any(Request.class));
        ForwardingLogStorage logStorage = new ForwardingLogStorage(1, storage);

        ForwardingLog entry = new ForwardingLog();
        entry.setPositionId(1);
        entry.setDeviceId(2);
        entry.setDestination("evue");
        entry.setStatus("FAILED");
        entry.setErrorMessage("connection failed");
        logStorage.log(entry);
        logStorage.stop();
    }

    @Test
    public void testAuditQueueRemainsBoundedWhenDatabaseIsSlow() throws Exception {
        Storage storage = mock(Storage.class);
        CountDownLatch firstInsertStarted = new CountDownLatch(1);
        CountDownLatch releaseInsert = new CountDownLatch(1);
        AtomicInteger inserted = new AtomicInteger();
        doAnswer(invocation -> {
            if (inserted.incrementAndGet() == 1) {
                firstInsertStarted.countDown();
                releaseInsert.await(5, TimeUnit.SECONDS);
            }
            return 1L;
        }).when(storage).addObject(any(ForwardingLog.class), any(Request.class));
        ForwardingLogStorage logStorage = new ForwardingLogStorage(1, storage);

        try {
            logStorage.log(entry(1));
            assertTrue(firstInsertStarted.await(5, TimeUnit.SECONDS));
            logStorage.log(entry(2));
            logStorage.log(entry(3));
            assertEquals(1, logStorage.getQueueSize());
        } finally {
            releaseInsert.countDown();
            logStorage.stop();
        }
        assertEquals(2, inserted.get());
        assertEquals(0, logStorage.getQueueSize());
    }

    private static ForwardingLog entry(long positionId) {
        ForwardingLog entry = new ForwardingLog();
        entry.setPositionId(positionId);
        entry.setDeviceId(7);
        entry.setDestination("mining");
        entry.setStatus("SUCCESS");
        return entry;
    }
}
