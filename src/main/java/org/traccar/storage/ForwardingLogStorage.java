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
package org.traccar.storage;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.traccar.LifecycleObject;
import org.traccar.config.Config;
import org.traccar.config.Keys;
import org.traccar.model.ForwardingLog;
import org.traccar.storage.query.Columns;
import org.traccar.storage.query.Request;

import java.util.Date;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@Singleton
public class ForwardingLogStorage implements LifecycleObject {

    private static final Logger LOGGER = LoggerFactory.getLogger(ForwardingLogStorage.class);
    private static final int MAX_MESSAGE_LENGTH = 1000;
    private static final long SHUTDOWN_TIMEOUT_SECONDS = 10;

    private final Storage storage;
    private final ThreadPoolExecutor executor;

    @Inject
    public ForwardingLogStorage(Config config, Storage storage) {
        this(config.getInteger(Keys.TEDI_FORWARD_QUEUE_SIZE), storage);
    }

    ForwardingLogStorage(int queueCapacity, Storage storage) {
        if (queueCapacity < 1) {
            throw new IllegalArgumentException("Forwarding log queue capacity must be positive");
        }
        this.storage = storage;
        AtomicInteger threadNumber = new AtomicInteger();
        ThreadFactory threadFactory = runnable -> {
            Thread thread = new Thread(runnable, "tedi-forwarding-log-" + threadNumber.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        executor = new ThreadPoolExecutor(
                1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(queueCapacity), threadFactory,
                new ThreadPoolExecutor.AbortPolicy());
    }

    public void log(ForwardingLog entry) {
        try {
            ForwardingLog detachedEntry = copy(entry);
            executor.execute(() -> insert(detachedEntry));
        } catch (RuntimeException error) {
            LOGGER.error("Unable to queue forwarding audit row", error);
        }
    }

    private void insert(ForwardingLog entry) {
        try {
            storage.addObject(entry, new Request(new Columns.Include(
                    "positionId", "deviceId", "destination", "requestTime", "responseTime", "status",
                    "responseCode", "responseMessage", "errorMessage")));
        } catch (StorageException | RuntimeException error) {
            LOGGER.error("Failed to insert forwarding audit row for position {} and destination {}",
                    entry.getPositionId(), entry.getDestination(), error);
        }
    }

    private static ForwardingLog copy(ForwardingLog source) {
        ForwardingLog entry = new ForwardingLog();
        entry.setPositionId(source.getPositionId());
        entry.setDeviceId(source.getDeviceId());
        entry.setDestination(source.getDestination());
        entry.setRequestTime(copyDate(source.getRequestTime()));
        entry.setResponseTime(copyDate(source.getResponseTime()));
        entry.setStatus(source.getStatus());
        entry.setResponseCode(source.getResponseCode());
        entry.setResponseMessage(limit(source.getResponseMessage()));
        entry.setErrorMessage(limit(source.getErrorMessage()));
        return entry;
    }

    private static Date copyDate(Date value) {
        return value != null ? new Date(value.getTime()) : null;
    }

    private static String limit(String value) {
        if (value == null || value.length() <= MAX_MESSAGE_LENGTH) {
            return value;
        }
        return value.substring(0, MAX_MESSAGE_LENGTH);
    }

    @Override
    public void start() {
    }

    @Override
    public void stop() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                List<Runnable> abandoned = executor.shutdownNow();
                LOGGER.error("Forwarding audit writer stopped with {} unpersisted row(s)", abandoned.size());
                if (!executor.awaitTermination(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    LOGGER.error("Forwarding audit writer thread did not terminate after interruption");
                }
            }
        } catch (InterruptedException error) {
            List<Runnable> abandoned = executor.shutdownNow();
            LOGGER.error("Interrupted while stopping forwarding audit writer; {} row(s) abandoned",
                    abandoned.size(), error);
            Thread.currentThread().interrupt();
        }
    }

    int getQueueSize() {
        return executor.getQueue().size();
    }
}
