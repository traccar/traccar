package org.traccar.protocol;

import org.junit.jupiter.api.Test;
import org.traccar.model.Device;
import org.traccar.model.Position;
import org.traccar.session.cache.CacheManager;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class PacketRouterStressTest {

    @Test
    public void testSustainedLoadRemainsBoundedAndDrains() {
        int iterations = 100_000;
        int queueCapacity = 128;
        CacheManager cacheManager = mock(CacheManager.class);
        Device device = new Device();
        device.getAttributes().put("routingTags", List.of("mining"));
        when(cacheManager.getObject(eq(Device.class), eq(1L))).thenReturn(device);
        AtomicInteger completed = new AtomicInteger();
        PacketRouter router = new PacketRouter(cacheManager, 4, queueCapacity, Map.of(
                "mining", packet -> completed.incrementAndGet()));

        try {
            for (int i = 0; i < iterations; i++) {
                Position position = new Position("tediais140http");
                position.setDeviceId(1);
                position.setLatitude(1);
                position.setLongitude(2);
                router.submit(position, new byte[32]);
                assertTrue(router.getQueueSize() <= queueCapacity);
                if (i % 1000 == 0) {
                    clearInvocations(cacheManager);
                }
            }
        } finally {
            router.stop();
        }

        assertEquals(0, router.getQueueSize());
        assertEquals(router.getSubmittedTasks("mining"), completed.get());
        assertEquals(iterations, router.getSubmittedTasks("mining"));
        assertEquals(0, router.getDroppedTasks());
        assertEquals(0, router.getActiveWorkers());
    }
}
