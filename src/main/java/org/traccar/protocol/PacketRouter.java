/*
 * Copyright 2026 TEDI Elite / Client Customization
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
package org.traccar.protocol;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.client.Client;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.traccar.LifecycleObject;
import org.traccar.config.Config;
import org.traccar.config.Keys;
import org.traccar.forward.NetworkForwarder;
import org.traccar.model.Device;
import org.traccar.model.ForwardingLog;
import org.traccar.model.Position;
import org.traccar.session.cache.CacheManager;
import org.traccar.storage.ForwardingLogStorage;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;

@Singleton
public class PacketRouter implements LifecycleObject {

    private static final Logger LOGGER = LoggerFactory.getLogger(PacketRouter.class);
    private static final String ROUTING_TAGS = "routingTags";
    private static final AtomicInteger THREAD_NUMBER = new AtomicInteger();
    private static final long SHUTDOWN_TIMEOUT_SECONDS = 10;

    @FunctionalInterface
    interface PacketForwarder {
        void forward(ForwardPacket packet);
    }

    @FunctionalInterface
    private interface AuditedPacketForwarder {
        void forward(ForwardPacket packet, Consumer<ForwardingResult> completion);
    }

    private record AuditedForwarders(Map<String, AuditedPacketForwarder> values) {
    }

    private static final class DestinationMetrics {
        private final LongAdder submitted = new LongAdder();
        private final LongAdder failed = new LongAdder();
        private final LongAdder totalLatencyNanos = new LongAdder();
    }

    private final CacheManager cacheManager;
    private final Map<String, AuditedPacketForwarder> forwarders;
    private final Consumer<ForwardingLog> auditLogger;
    private final Map<String, DestinationMetrics> destinationMetrics;
    private final ThreadPoolExecutor executor;
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong backpressured = new AtomicLong();
    private final Object pendingResultsLock = new Object();
    private int pendingResults;
    private volatile boolean stopped;

    @Inject
    public PacketRouter(
            Config config, CacheManager cacheManager, Client client, NetworkForwarder networkForwarder,
            ForwardingLogStorage forwardingLogStorage) {
        this(cacheManager, config.getInteger(Keys.TEDI_FORWARD_THREADS),
                config.getInteger(Keys.TEDI_FORWARD_QUEUE_SIZE),
                new AuditedForwarders(Map.of(
                        "mining", (packet, completion) -> completion.accept(
                                MiningGpsForwarder.forwardResultInlineAudited(
                                        config, client, cacheManager, packet.toPosition(),
                                        new String(packet.rawData(), StandardCharsets.US_ASCII).trim())),
                        "evue", (packet, completion) -> {
                            try {
                                // Keep in-flight EVUE writes bounded by the dedicated router worker count.
                                networkForwarder.forwardSharedWithResult(
                                        config.getString(Keys.EVUE_FORWARD_HOST),
                                        config.getInteger(Keys.EVUE_FORWARD_PORT), packet.rawData()).get();
                                completion.accept(ForwardingResult.success(
                                        null, "TCP write completed; no application response"));
                            } catch (InterruptedException error) {
                                Thread.currentThread().interrupt();
                                completion.accept(ForwardingResult.failed(error));
                            } catch (ExecutionException error) {
                                completion.accept(ForwardingResult.failed(error.getCause()));
                            }
                        },
                        "delhivery", (packet, completion) -> {
                            try {
                                networkForwarder.forwardSharedWithResult(
                                        config.getString(Keys.DELHIVERY_FORWARD_HOST),
                                        config.getInteger(Keys.DELHIVERY_FORWARD_PORT), packet.rawData()).get();
                                completion.accept(ForwardingResult.success(
                                        null, "TCP write completed; no application response"));
                            } catch (InterruptedException error) {
                                Thread.currentThread().interrupt();
                                completion.accept(ForwardingResult.failed(error));
                            } catch (ExecutionException error) {
                                completion.accept(ForwardingResult.failed(error.getCause()));
                            }
                        })),
                forwardingLogStorage::log);
    }

    PacketRouter(
            CacheManager cacheManager,
            int workerCount,
            int queueCapacity,
            Map<String, PacketForwarder> customForwarders) {
        this(cacheManager, workerCount, queueCapacity, customForwarders, ignored -> { });
    }

    PacketRouter(
            CacheManager cacheManager,
            int workerCount,
            int queueCapacity,
            Map<String, PacketForwarder> customForwarders,
            Consumer<ForwardingLog> auditLogger) {
        this(cacheManager, workerCount, queueCapacity,
                new AuditedForwarders(customForwarders.entrySet().stream().collect(
                        java.util.stream.Collectors.toUnmodifiableMap(
                                Map.Entry::getKey, entry -> (packet, completion) -> {
                                    entry.getValue().forward(packet);
                                    completion.accept(ForwardingResult.success(null, "Forwarder completed"));
                                }))),
                auditLogger);
    }

    private PacketRouter(
            CacheManager cacheManager,
            int workerCount,
            int queueCapacity,
            AuditedForwarders customForwarders,
            Consumer<ForwardingLog> auditLogger) {
        if (workerCount < 1 || queueCapacity < 1) {
            throw new IllegalArgumentException("Forwarding worker count and queue capacity must be positive");
        }
        this.cacheManager = cacheManager;
        this.auditLogger = auditLogger;
        forwarders = Map.copyOf(customForwarders.values());
        destinationMetrics = forwarders.keySet().stream()
                .collect(java.util.stream.Collectors.toUnmodifiableMap(tag -> tag, tag -> new DestinationMetrics()));
        ThreadFactory threadFactory = runnable -> {
            Thread thread = new Thread(runnable, "tedi-packet-forwarder-" + THREAD_NUMBER.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        executor = new ThreadPoolExecutor(
                workerCount,
                workerCount,
                0,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                threadFactory,
                createBackpressurePolicy());
        LOGGER.info("TEDI packet forwarding workers ready: workers={}, queueCapacity={}", workerCount, queueCapacity);
    }

    private RejectedExecutionHandler createBackpressurePolicy() {
        return (task, rejectedExecutor) -> {
            if (rejectedExecutor.isShutdown()) {
                throw new RejectedExecutionException("TEDI packet forwarding is stopped");
            }
            long backpressuredCount = backpressured.incrementAndGet();
            if (backpressuredCount == 1 || backpressuredCount % 1000 == 0) {
                LOGGER.warn(
                        "TEDI forwarding queue full; applying backpressure on submitting thread, "
                                + "backpressuredTasks={}, activeWorkers={}, queuedTasks={}",
                        backpressuredCount, rejectedExecutor.getActiveCount(), rejectedExecutor.getQueue().size());
            }
            task.run();
        };
    }

    @Override
    public void start() {
    }

    public void submit(Position position, byte[] rawData) {
        try {
            route(position, rawData);
        } catch (RuntimeException error) {
            long droppedCount = dropped.incrementAndGet();
            LOGGER.warn("Failed to prepare forwarding task for device {}, droppedTasks={}",
                    position.getDeviceId(), droppedCount, error);
        }
    }

    private void route(Position position, byte[] rawData) {
        Device device = cacheManager.getObject(Device.class, position.getDeviceId());
        if (device == null) {
            LOGGER.warn("Skipping forwarding for missing device {}", position.getDeviceId());
            return;
        }
        Object configuredTags = device.getAttributes().get(ROUTING_TAGS);
        if (configuredTags == null) {
            return;
        }
        Iterable<?> tags;
        if (configuredTags instanceof String routingTags) {
            if (routingTags.isBlank()) {
                return;
            }
            tags = Arrays.asList(routingTags.split(",", -1));
        } else if (configuredTags instanceof Collection<?> collection) {
            tags = collection;
        } else {
            LOGGER.warn("Ignoring invalid routingTags for device {}", position.getDeviceId());
            return;
        }

        List<String> destinations = new ArrayList<>();
        for (Object value : tags) {
            if (!(value instanceof String tag)) {
                LOGGER.warn("Ignoring non-string routingTags value for device {}", position.getDeviceId());
                continue;
            }
            String normalizedTag = tag.trim().toLowerCase(Locale.ROOT);
            if (normalizedTag.isEmpty()) {
                continue;
            }
            if (forwarders.containsKey(normalizedTag)) {
                if (!destinations.contains(normalizedTag)) {
                    destinations.add(normalizedTag);
                }
            } else {
                LOGGER.warn("Ignoring unknown forwarding tag '{}' for device {}", tag, position.getDeviceId());
            }
        }
        prioritizeDestination(destinations, "mining", true);
        prioritizeDestination(destinations, "evue", false);
        prioritizeDestination(destinations, "delhivery", false);
        if (destinations.isEmpty()) {
            return;
        }

        ForwardPacket packet;
        try {
            packet = ForwardPacket.from(position, rawData);
        } catch (RuntimeException error) {
            long droppedCount = dropped.incrementAndGet();
            LOGGER.warn("Unable to create forwarding packet for device {}, droppedTasks={}",
                    position.getDeviceId(), droppedCount, error);
            return;
        }
        LOGGER.debug("Routing device {} to {}", position.getDeviceId(), destinations);
        try {
            executor.execute(() -> forward(packet, List.copyOf(destinations)));
        } catch (RejectedExecutionException error) {
            long droppedCount = dropped.incrementAndGet();
            Date responseTime = new Date();
            for (String destination : destinations) {
                logAttempt(auditLogger, packet.positionId(), packet.deviceId(), destination, null, responseTime,
                        new ForwardingResult("QUEUE_DROPPED", null, null, "Forwarding queue is full or stopped"));
            }
            if (droppedCount == 1 || droppedCount % 1000 == 0) {
                LOGGER.warn(
                        "TEDI forwarding queue full or stopped; dropped {} task(s), activeWorkers={}, queuedTasks={}",
                        droppedCount, executor.getActiveCount(), executor.getQueue().size());
            }
        }
    }

    private static void prioritizeDestination(List<String> destinations, String destination, boolean first) {
        if (destinations.remove(destination)) {
            if (first) {
                destinations.add(0, destination);
            } else {
                destinations.add(destination);
            }
        }
    }

    private void forward(ForwardPacket packet, List<String> destinations) {
        for (String destination : destinations) {
            long started = System.nanoTime();
            Date requestTime = new Date();
            long positionId = packet.positionId();
            long deviceId = packet.deviceId();
            DestinationMetrics metrics = destinationMetrics.get(destination);
            AtomicBoolean completed = new AtomicBoolean();
            Consumer<ForwardingResult> completion = result -> {
                if (!completed.compareAndSet(false, true)) {
                    return;
                }
                try {
                    if (result == null) {
                        result = ForwardingResult.failed(
                                new IllegalStateException("Forwarder returned no result"));
                    }
                    if ("SKIPPED".equals(result.status())) {
                        LOGGER.debug("TEDI forwarding skipped: device={}, destination={}, reason={}",
                                deviceId, destination, result.responseMessage());
                    } else if (!"SUCCESS".equals(result.status())) {
                        metrics.failed.increment();
                        LOGGER.warn("TEDI forwarding {}: device={}, destination={}, error={}",
                                result.status().toLowerCase(Locale.ROOT), deviceId, destination,
                                result.errorMessage());
                    } else {
                        LOGGER.debug("TEDI forwarding succeeded: device={}, destination={}", deviceId, destination);
                    }
                    metrics.totalLatencyNanos.add(System.nanoTime() - started);
                    logAttempt(auditLogger, positionId, deviceId, destination, requestTime, new Date(), result);
                } finally {
                    completePendingResult();
                }
            };
            addPendingResult();
            try {
                forwarders.get(destination).forward(packet, completion);
                metrics.submitted.increment();
            } catch (RuntimeException error) {
                completion.accept(ForwardingResult.failed(error));
            }
        }
    }

    private static void logAttempt(
            Consumer<ForwardingLog> auditLogger, long positionId, long deviceId, String destination,
            Date requestTime, Date responseTime, ForwardingResult result) {
        ForwardingLog entry = new ForwardingLog();
        entry.setPositionId(positionId);
        entry.setDeviceId(deviceId);
        entry.setDestination(destination);
        entry.setRequestTime(requestTime);
        entry.setResponseTime(responseTime);
        entry.setStatus(result.status());
        entry.setResponseCode(result.responseCode());
        entry.setResponseMessage(result.responseMessage());
        entry.setErrorMessage(result.errorMessage());
        try {
            auditLogger.accept(entry);
        } catch (RuntimeException error) {
            LOGGER.error("Failed to submit forwarding audit row for position {} and destination {}",
                    positionId, destination, error);
        }
    }

    private void addPendingResult() {
        synchronized (pendingResultsLock) {
            pendingResults++;
        }
    }

    private void completePendingResult() {
        synchronized (pendingResultsLock) {
            pendingResults--;
            pendingResultsLock.notifyAll();
        }
    }

    private void awaitPendingResults() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SHUTDOWN_TIMEOUT_SECONDS);
        synchronized (pendingResultsLock) {
            while (pendingResults > 0) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    LOGGER.error("Timed out waiting for {} TEDI forwarding result(s)", pendingResults);
                    return;
                }
                TimeUnit.NANOSECONDS.timedWait(pendingResultsLock, remaining);
            }
        }
    }

    public int getQueueSize() {
        return executor.getQueue().size();
    }

    public int getActiveWorkers() {
        return executor.getActiveCount();
    }

    public long getDroppedTasks() {
        return dropped.get();
    }

    public long getSubmittedTasks(String destination) {
        DestinationMetrics metrics = destinationMetrics.get(destination);
        return metrics != null ? metrics.submitted.sum() : 0;
    }

    public long getFailedTasks(String destination) {
        DestinationMetrics metrics = destinationMetrics.get(destination);
        return metrics != null ? metrics.failed.sum() : 0;
    }

    public long getTotalLatencyNanos(String destination) {
        DestinationMetrics metrics = destinationMetrics.get(destination);
        return metrics != null ? metrics.totalLatencyNanos.sum() : 0;
    }

    @Override
    public void stop() {
        if (stopped) {
            return;
        }
        stopped = true;
        LOGGER.info("Stopping TEDI packet forwarding: activeWorkers={}, queuedTasks={}",
                executor.getActiveCount(), executor.getQueue().size());
        executor.shutdown();
        try {
            if (!executor.awaitTermination(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                List<Runnable> abandoned = executor.shutdownNow();
                LOGGER.warn("Interrupted TEDI forwarding after shutdown timeout; abandoned {} queued task(s)",
                        abandoned.size());
                if (!executor.awaitTermination(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    LOGGER.error("TEDI forwarding worker threads did not terminate after interruption");
                }
            }
            awaitPendingResults();
        } catch (InterruptedException error) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
            LOGGER.warn("Interrupted while stopping TEDI packet forwarding", error);
        }
    }
}
