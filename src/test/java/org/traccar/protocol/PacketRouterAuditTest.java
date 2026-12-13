package org.traccar.protocol;

import org.junit.jupiter.api.Test;
import org.traccar.model.Device;
import org.traccar.model.ForwardingLog;
import org.traccar.model.Position;
import org.traccar.session.cache.CacheManager;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class PacketRouterAuditTest {

    @Test
    public void testSuccessFailureAndTimeoutAreAuditedOnce() throws Exception {
        CacheManager cacheManager = mock(CacheManager.class);
        when(cacheManager.getObject(eq(Device.class), eq(10L))).thenReturn(device(List.of("mining", "evue", "timeout")));
        List<ForwardingLog> logs = new CopyOnWriteArrayList<>();
        CountDownLatch audited = new CountDownLatch(3);
        PacketRouter router = new PacketRouter(cacheManager, 1, 4, Map.of(
                "mining", packet -> { },
                "evue", packet -> {
                    throw new IllegalStateException("connection failed");
                },
                "timeout", packet -> {
                    throw new RuntimeException(new TimeoutException("read timed out"));
                }), entry -> {
                    logs.add(entry);
                    audited.countDown();
                });

        try {
            router.submit(position(), new byte[] {1, 2, 3});
            assertTrue(audited.await(5, TimeUnit.SECONDS));
            assertEquals(3, logs.size());
            assertEquals("SUCCESS", entry(logs, "mining").getStatus());
            assertEquals("FAILED", entry(logs, "evue").getStatus());
            assertEquals("connection failed", entry(logs, "evue").getErrorMessage());
            assertEquals("TIMEOUT", entry(logs, "timeout").getStatus());
            assertEquals(123, entry(logs, "mining").getPositionId());
            assertEquals(10, entry(logs, "mining").getDeviceId());
        } finally {
            router.stop();
        }
    }

    @Test
    public void testDelhiveryForwardsRawPacketAndAuditsResult() throws Exception {
        CacheManager cacheManager = mock(CacheManager.class);
        when(cacheManager.getObject(eq(Device.class), eq(10L))).thenReturn(device(List.of("delhivery")));
        byte[] rawData = new byte[] {0, 1, 2, (byte) 0xff};
        List<ForwardingLog> logs = new CopyOnWriteArrayList<>();
        CountDownLatch audited = new CountDownLatch(1);
        PacketRouter router = new PacketRouter(cacheManager, 1, 1, Map.of(
                "delhivery", packet -> assertArrayEquals(rawData, packet.rawData())), entry -> {
                    logs.add(entry);
                    audited.countDown();
                });

        try {
            router.submit(position(), rawData);
            assertTrue(audited.await(5, TimeUnit.SECONDS));
            assertEquals(1, logs.size());
            assertEquals("delhivery", logs.get(0).getDestination());
            assertEquals("SUCCESS", logs.get(0).getStatus());
        } finally {
            router.stop();
        }
    }

    @Test
    public void testQueueSaturationAppliesBackpressureAndAuditsAllTasks() throws Exception {
        CacheManager cacheManager = mock(CacheManager.class);
        when(cacheManager.getObject(eq(Device.class), eq(10L))).thenReturn(device(List.of("mining")));
        List<ForwardingLog> logs = new CopyOnWriteArrayList<>();
        CountDownLatch audited = new CountDownLatch(3);
        CountDownLatch workerEntered = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        AtomicInteger attempts = new AtomicInteger();
        PacketRouter router = new PacketRouter(cacheManager, 1, 1, Map.of(
                "mining", packet -> {
                    if (attempts.incrementAndGet() == 1) {
                        workerEntered.countDown();
                        try {
                            assertTrue(releaseWorker.await(5, TimeUnit.SECONDS));
                        } catch (InterruptedException error) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(error);
                        }
                    }
                }), entry -> {
                    logs.add(entry);
                    audited.countDown();
                });

        try {
            router.submit(position(), new byte[0]);
            assertTrue(workerEntered.await(5, TimeUnit.SECONDS));
            router.submit(position(), new byte[0]);
            router.submit(position(), new byte[0]);
            assertEquals(0, router.getDroppedTasks());
            assertEquals(1, router.getQueueSize());
            releaseWorker.countDown();
            assertTrue(audited.await(5, TimeUnit.SECONDS));
            assertEquals(3, logs.size());
            assertTrue(logs.stream().allMatch(entry -> "SUCCESS".equals(entry.getStatus())));
            assertTrue(logs.stream().allMatch(entry -> entry.getPositionId() == 123));
        } finally {
            releaseWorker.countDown();
            router.stop();
        }
    }

    private static ForwardingLog entry(List<ForwardingLog> entries, String destination) {
        return entries.stream().filter(item -> item.getDestination().equals(destination)).findFirst().orElseThrow();
    }

    private static Device device(Object tags) {
        Device device = new Device();
        device.getAttributes().put("routingTags", tags);
        return device;
    }

    private static Position position() {
        Position position = new Position("tediais140http");
        position.setId(123);
        position.setDeviceId(10);
        position.setTime(new java.util.Date());
        position.setLatitude(1);
        position.setLongitude(2);
        return position;
    }
}
