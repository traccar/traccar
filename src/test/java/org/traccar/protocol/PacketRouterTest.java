package org.traccar.protocol;

import org.junit.jupiter.api.Test;
import org.traccar.model.Device;
import org.traccar.model.Position;
import org.traccar.session.cache.CacheManager;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class PacketRouterTest {

    @Test
    public void testRoutingTagsAndFailureIsolation() throws Exception {
        CacheManager cacheManager = mock(CacheManager.class);
        Device device = deviceWithTags(List.of("mining", "evue", "unknown"));
        when(cacheManager.getObject(eq(Device.class), eq(1L))).thenReturn(device);
        CountDownLatch evueInvoked = new CountDownLatch(1);
        byte[] rawData = "raw".getBytes(StandardCharsets.US_ASCII);
        byte[][] forwardedData = new byte[1][];
        PacketRouter router = new PacketRouter(cacheManager, 1, 4, Map.of(
                "mining", packet -> {
                    throw new IllegalStateException("test failure");
                },
                "evue", packet -> {
                    forwardedData[0] = packet.rawData();
                    evueInvoked.countDown();
                }));

        try {
            router.submit(position(), rawData);
            assertTrue(evueInvoked.await(5, TimeUnit.SECONDS));
            awaitFailures(router, "mining", 1);
            awaitSubmitted(router, "evue", 1);
            assertEquals(1, router.getFailedTasks("mining"));
            assertEquals(1, router.getSubmittedTasks("evue"));
            assertEquals(0, router.getDroppedTasks());
            assertEquals("raw", new String(forwardedData[0], StandardCharsets.US_ASCII));
        } finally {
            router.stop();
        }
    }

    @Test
    public void testNullEmptyAndUnknownTagsDoNotQueue() {
        CacheManager cacheManager = mock(CacheManager.class);
        Device device = deviceWithTags(null);
        when(cacheManager.getObject(eq(Device.class), eq(1L))).thenReturn(device);
        AtomicInteger forwarded = new AtomicInteger();
        PacketRouter router = new PacketRouter(cacheManager, 1, 2, Map.of(
                "mining", packet -> forwarded.incrementAndGet()));
        try {
            router.submit(position(), new byte[0]);
            device.getAttributes().put("routingTags", List.of());
            router.submit(position(), new byte[0]);
            device.getAttributes().put("routingTags", List.of("other"));
            router.submit(position(), new byte[0]);
            assertEquals(0, router.getQueueSize());
            assertEquals(0, forwarded.get());
        } finally {
            router.stop();
        }
    }

    @Test
    public void testSingleMiningRouteIsCaseInsensitive() throws Exception {
        CacheManager cacheManager = mock(CacheManager.class);
        when(cacheManager.getObject(eq(Device.class), eq(1L)))
                .thenReturn(deviceWithTags(List.of("MINING")));
        CountDownLatch invoked = new CountDownLatch(1);
        PacketRouter router = new PacketRouter(cacheManager, 1, 2, Map.of(
                "mining", packet -> invoked.countDown(),
                "evue", packet -> {
                    throw new AssertionError("unexpected destination");
                }));

        try {
            router.submit(position(), new byte[0]);
            assertTrue(invoked.await(5, TimeUnit.SECONDS));
            awaitSubmitted(router, "mining", 1);
            assertEquals(1, router.getSubmittedTasks("mining"));
            assertEquals(0, router.getSubmittedTasks("evue"));
        } finally {
            router.stop();
        }
    }

    @Test
    public void testCommaSeparatedRoutingTagCombinations() throws Exception {
        CacheManager cacheManager = mock(CacheManager.class);
        Device device = deviceWithTags("");
        when(cacheManager.getObject(eq(Device.class), eq(1L))).thenReturn(device);
        List<String> destinations = new CopyOnWriteArrayList<>();
        CountDownLatch forwarded = new CountDownLatch(6);
        PacketRouter router = new PacketRouter(cacheManager, 1, 8, Map.of(
                "mining", packet -> {
                    destinations.add("mining");
                    forwarded.countDown();
                },
                "evue", packet -> {
                    destinations.add("evue");
                    forwarded.countDown();
                }));

        try {
            router.submit(position(), new byte[0]);
            device.getAttributes().put("routingTags", "   ");
            router.submit(position(), new byte[0]);
            device.getAttributes().put("routingTags", "mining");
            router.submit(position(), new byte[0]);
            device.getAttributes().put("routingTags", "evue");
            router.submit(position(), new byte[0]);
            device.getAttributes().put("routingTags", "mining,evue");
            router.submit(position(), new byte[0]);
            device.getAttributes().put("routingTags", " evue, mining ");
            router.submit(position(), new byte[0]);

            assertTrue(forwarded.await(5, TimeUnit.SECONDS));
            assertEquals(List.of("mining", "evue", "mining", "evue", "mining", "evue"), destinations);
        } finally {
            router.stop();
        }
    }

    @Test
    public void testMalformedTagsAreIgnored() {
        CacheManager cacheManager = mock(CacheManager.class);
        Device device = deviceWithTags(List.of(1, true));
        when(cacheManager.getObject(eq(Device.class), eq(1L))).thenReturn(device);
        PacketRouter router = new PacketRouter(cacheManager, 1, 1, Map.of(
                "mining", packet -> {
                    throw new AssertionError("malformed tags should not forward");
                }));
        try {
            router.submit(position(), new byte[0]);
            device.getAttributes().put("routingTags", 123);
            router.submit(position(), new byte[0]);
            assertEquals(0, router.getQueueSize());
        } finally {
            router.stop();
        }
    }

    @Test
    public void testForwardingCanRecoverAfterDestinationFailure() throws Exception {
        CacheManager cacheManager = mock(CacheManager.class);
        when(cacheManager.getObject(eq(Device.class), eq(1L))).thenReturn(deviceWithTags(List.of("evue")));
        AtomicInteger attempts = new AtomicInteger();
        CountDownLatch recovered = new CountDownLatch(1);
        PacketRouter router = new PacketRouter(cacheManager, 1, 2, Map.of(
                "evue", packet -> {
                    if (attempts.incrementAndGet() == 1) {
                        throw new IllegalStateException("endpoint unavailable");
                    }
                    recovered.countDown();
                }));

        try {
            router.submit(position(), new byte[0]);
            awaitFailures(router, "evue", 1);
            router.submit(position(), new byte[0]);
            assertTrue(recovered.await(5, TimeUnit.SECONDS));
            awaitSubmitted(router, "evue", 1);
            assertEquals(2, attempts.get());
            assertEquals(1, router.getFailedTasks("evue"));
            assertEquals(1, router.getSubmittedTasks("evue"));
        } finally {
            router.stop();
        }
    }

    @Test
    public void testMissingDeviceIsSkipped() {
        CacheManager cacheManager = mock(CacheManager.class);
        PacketRouter router = new PacketRouter(cacheManager, 1, 1, Map.of(
                "mining", packet -> {
                    throw new AssertionError("should not forward");
                }));
        try {
            router.submit(position(), new byte[0]);
            assertEquals(0, router.getQueueSize());
        } finally {
            router.stop();
        }
    }

    @Test
    public void testQueueIsBoundedAndAppliesBackpressureOnOverflow() throws Exception {
        CacheManager cacheManager = mock(CacheManager.class);
        when(cacheManager.getObject(eq(Device.class), eq(1L))).thenReturn(deviceWithTags(List.of("mining")));
        CountDownLatch workerEntered = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        CountDownLatch forwarded = new CountDownLatch(3);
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
                    forwarded.countDown();
                }));

        try {
            router.submit(position(), new byte[0]);
            assertTrue(workerEntered.await(5, TimeUnit.SECONDS));
            router.submit(position(), new byte[0]);
            router.submit(position(), new byte[0]);
            assertEquals(1, router.getQueueSize());
            assertEquals(2, forwarded.getCount());
            assertEquals(0, router.getDroppedTasks());
            releaseWorker.countDown();
            assertTrue(forwarded.await(5, TimeUnit.SECONDS));
            awaitSubmitted(router, "mining", 3);
            assertEquals(3, router.getSubmittedTasks("mining"));
            assertEquals(0, router.getDroppedTasks());
        } finally {
            releaseWorker.countDown();
            router.stop();
        }
        assertEquals(0, router.getQueueSize());
        assertFalse(router.getActiveWorkers() > 0);
    }

    @Test
    public void testConcurrentRoutingUsesConfiguredWorkerLimit() throws Exception {
        CacheManager cacheManager = mock(CacheManager.class);
        when(cacheManager.getObject(eq(Device.class), eq(1L))).thenReturn(deviceWithTags(List.of("mining")));
        int taskCount = 100;
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximumActive = new AtomicInteger();
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch completed = new CountDownLatch(taskCount);
        PacketRouter router = new PacketRouter(cacheManager, 2, taskCount, Map.of(
                "mining", packet -> {
                    int current = active.incrementAndGet();
                    maximumActive.accumulateAndGet(current, Math::max);
                    started.countDown();
                    try {
                        assertTrue(release.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                    } finally {
                        active.decrementAndGet();
                    }
                    completed.countDown();
                }));

        try {
            for (int i = 0; i < taskCount; i++) {
                router.submit(position(), new byte[0]);
            }
            assertTrue(started.await(5, TimeUnit.SECONDS));
            release.countDown();
            assertTrue(completed.await(5, TimeUnit.SECONDS));
            awaitSubmitted(router, "mining", taskCount);
            assertEquals(taskCount, router.getSubmittedTasks("mining"));
            assertEquals(2, maximumActive.get());
            assertEquals(0, router.getDroppedTasks());
        } finally {
            release.countDown();
            router.stop();
        }
    }

    @Test
    public void testForwardPacketIsDetachedAndImmutable() {
        Position position = position();
        position.getAttributes().put("nested", Map.of("value", "before"));
        byte[] rawData = "body".getBytes(StandardCharsets.US_ASCII);
        ForwardPacket packet = ForwardPacket.from(position, rawData);
        rawData[0] = 'x';
        position.setLatitude(10);

        assertEquals((byte) 'b', packet.rawData()[0]);
        assertEquals(1.0, packet.latitude());
        assertEquals("before", ((Map<?, ?>) packet.attributes().get("nested")).get("value"));
        assertFalse(java.util.Arrays.stream(ForwardPacket.class.getRecordComponents())
                .anyMatch(component -> Position.class.isAssignableFrom(component.getType())));
    }

    @Test
    public void testExecutorShutdownIsIdempotent() {
        PacketRouter router = new PacketRouter(mock(CacheManager.class), 1, 1, Map.of());
        router.stop();
        router.stop();
        assertEquals(0, router.getActiveWorkers());
    }

    @Test
    public void testWorkerThreadTerminatesOnShutdown() throws Exception {
        CacheManager cacheManager = mock(CacheManager.class);
        when(cacheManager.getObject(eq(Device.class), eq(1L))).thenReturn(deviceWithTags(List.of("mining")));
        CountDownLatch invoked = new CountDownLatch(1);
        Thread[] worker = new Thread[1];
        PacketRouter router = new PacketRouter(cacheManager, 1, 1, Map.of(
                "mining", packet -> {
                    worker[0] = Thread.currentThread();
                    invoked.countDown();
                }));

        router.submit(position(), new byte[0]);
        assertTrue(invoked.await(5, TimeUnit.SECONDS));
        router.stop();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (worker[0].isAlive() && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
        assertFalse(worker[0].isAlive());
    }

    private static Device deviceWithTags(Object tags) {
        Device device = new Device();
        if (tags != null) {
            device.getAttributes().put("routingTags", tags);
        }
        return device;
    }

    private static Position position() {
        Position position = new Position("tediais140http");
        position.setDeviceId(1);
        position.setTime(new java.util.Date());
        position.setLatitude(1);
        position.setLongitude(2);
        return position;
    }

    private static void awaitSubmitted(PacketRouter router, String destination, int count) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (router.getSubmittedTasks(destination) < count && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
    }

    private static void awaitFailures(PacketRouter router, String destination, int count) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (router.getFailedTasks(destination) < count && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
    }
}
