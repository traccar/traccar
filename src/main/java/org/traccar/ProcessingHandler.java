/*
 * Copyright 2024 - 2025 Anton Tananaev (anton@traccar.org)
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
package org.traccar;

import com.google.inject.Injector;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.traccar.config.Config;
import org.traccar.config.Keys;
import org.traccar.database.BufferingManager;
import org.traccar.database.NotificationManager;
import org.traccar.handler.BasePositionHandler;
import org.traccar.handler.BusinessHandler;
import org.traccar.handler.ComputedAttributesHandler;
import org.traccar.handler.CopyAttributesHandler;
import org.traccar.handler.DatabaseHandler;
import org.traccar.handler.DistanceHandler;
import org.traccar.handler.DriverHandler;
import org.traccar.handler.EngineHoursHandler;
import org.traccar.handler.FilterHandler;
import org.traccar.handler.GeocoderHandler;
import org.traccar.handler.GeofenceHandler;
import org.traccar.handler.GeolocationHandler;
import org.traccar.handler.HemisphereHandler;
import org.traccar.handler.MapMatcherHandler;
import org.traccar.handler.MotionHandler;
import org.traccar.handler.OutdatedHandler;
import org.traccar.handler.PositionForwardingHandler;
import org.traccar.handler.PostProcessHandler;
import org.traccar.handler.SpeedLimitHandler;
import org.traccar.handler.TimeHandler;
import org.traccar.handler.events.AlarmEventHandler;
import org.traccar.handler.events.BaseEventHandler;
import org.traccar.handler.events.BehaviorEventHandler;
import org.traccar.handler.events.CommandResultEventHandler;
import org.traccar.handler.events.DriverEventHandler;
import org.traccar.handler.events.FuelEventHandler;
import org.traccar.handler.events.GeofenceEventHandler;
import org.traccar.handler.events.IgnitionEventHandler;
import org.traccar.handler.events.MaintenanceEventHandler;
import org.traccar.handler.events.MediaEventHandler;
import org.traccar.handler.events.MotionEventHandler;
import org.traccar.handler.events.OverspeedEventHandler;
import org.traccar.handler.events.ProximityEventHandler;
import org.traccar.handler.network.AcknowledgementHandler;
import org.traccar.helper.PositionLogger;
import org.traccar.model.Position;
import org.traccar.session.cache.CacheManager;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.StampedLock;
import java.util.stream.Stream;

@Singleton
@ChannelHandler.Sharable
public class ProcessingHandler extends ChannelInboundHandlerAdapter implements BufferingManager.Callback {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProcessingHandler.class);

    private final int queueLimit;
    private final CacheManager cacheManager;
    private final NotificationManager notificationManager;
    private final PositionLogger positionLogger;
    private final BufferingManager bufferingManager;
    private final List<BasePositionHandler> positionHandlers;
    private final List<BaseEventHandler> eventHandlers;
    private final PostProcessHandler postProcessHandler;

    private record QueuedPosition(ChannelHandlerContext ctx, Position position) {}

    private final Map<Long, Queue<QueuedPosition>> queues = new HashMap<>();

    private final StampedLock pending = new StampedLock();

    void awaitPending(long timeoutMillis) throws InterruptedException {
        long stamp = pending.tryWriteLock(timeoutMillis, TimeUnit.MILLISECONDS);
        if (stamp != 0) {
            pending.unlockWrite(stamp);
        } else {
            LOGGER.warn("Shutdown timed out with {} pending positions", pending.getReadLockCount());
        }
    }

    private synchronized Queue<QueuedPosition> getQueue(long deviceId) {
        return queues.computeIfAbsent(deviceId, k -> new LinkedList<>());
    }

    @Inject
    public ProcessingHandler(
            Injector injector, Config config,
            CacheManager cacheManager, NotificationManager notificationManager, PositionLogger positionLogger) {
        queueLimit = config.getInteger(Keys.SERVER_QUEUE_LIMIT);
        this.cacheManager = cacheManager;
        this.notificationManager = notificationManager;
        this.positionLogger = positionLogger;
        bufferingManager = new BufferingManager(config, this);

        positionHandlers = Stream.of(
                ComputedAttributesHandler.Early.class,
                OutdatedHandler.class,
                TimeHandler.class,
                GeolocationHandler.class,
                HemisphereHandler.class,
                MapMatcherHandler.class,
                DistanceHandler.class,
                FilterHandler.class,
                GeofenceHandler.class,
                GeocoderHandler.class,
                SpeedLimitHandler.class,
                MotionHandler.class,
                BusinessHandler.class,
                ComputedAttributesHandler.Late.class,
                DriverHandler.class,
                CopyAttributesHandler.class,
                EngineHoursHandler.class,
                PositionForwardingHandler.class,
                DatabaseHandler.class)
                .map((clazz) -> (BasePositionHandler) injector.getInstance(clazz))
                .filter(Objects::nonNull)
                .toList();

        eventHandlers = Stream.of(
                MediaEventHandler.class,
                CommandResultEventHandler.class,
                OverspeedEventHandler.class,
                BehaviorEventHandler.class,
                FuelEventHandler.class,
                MotionEventHandler.class,
                GeofenceEventHandler.class,
                ProximityEventHandler.class,
                AlarmEventHandler.class,
                IgnitionEventHandler.class,
                MaintenanceEventHandler.class,
                DriverEventHandler.class)
                .map((clazz) -> (BaseEventHandler) injector.getInstance(clazz))
                .filter(Objects::nonNull)
                .toList();

        postProcessHandler = injector.getInstance(PostProcessHandler.class);
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        if (msg instanceof Position position) {
            var queue = getQueue(position.getDeviceId());
            synchronized (queue) {
                if (queueLimit > 0 && queue.size() >= queueLimit) {
                    throw new IllegalStateException("Position queue full for device " + position.getDeviceId());
                }
            }
            pending.readLock();
            try {
                cacheManager.addDevice(position.getDeviceId(), null, position);
                bufferingManager.accept(ctx, position);
            } catch (Exception e) {
                pending.asReadLock().unlock();
                throw e;
            }
        } else {
            super.channelRead(ctx, msg);
        }
    }

    @Override
    public void onReleased(ChannelHandlerContext context, Position position) {
        Queue<QueuedPosition> queue = getQueue(position.getDeviceId());
        boolean queued;
        synchronized (queue) {
            queued = !queue.isEmpty();
            queue.offer(new QueuedPosition(context, position));
        }
        if (!queued) {
            if (context.executor().inEventLoop()) {
                processPositionHandlers(context, position);
            } else {
                context.executor().execute(() -> processPositionHandlers(context, position));
            }
        }
    }

    private void processPositionHandlers(ChannelHandlerContext ctx, Position position) {
        var iterator = positionHandlers.iterator();
        iterator.next().handlePosition(position, new BasePositionHandler.Callback() {
            @Override
            public void processed(boolean filtered) {
                Runnable continuation = () -> {
                    if (!filtered) {
                        if (iterator.hasNext()) {
                            iterator.next().handlePosition(position, this);
                        } else {
                            processEventHandlers(ctx, position);
                        }
                    } else {
                        finishedProcessing(ctx, position);
                    }
                };
                if (ctx.executor().inEventLoop()) {
                    continuation.run();
                } else {
                    ctx.executor().execute(continuation);
                }
            }
        });
    }

    private void processEventHandlers(ChannelHandlerContext ctx, Position position) {
        eventHandlers.forEach(handler -> handler.analyzePosition(
                position, (event) -> notificationManager.updateEvents(Map.of(event, position))));
        postProcessHandler.handlePosition(position, ignore -> {
            positionLogger.log(ctx, position);
            finishedProcessing(ctx, position);
        });
    }

    private void finishedProcessing(ChannelHandlerContext ctx, Position position) {
        ctx.writeAndFlush(new AcknowledgementHandler.EventHandled(position));
        processNextPosition(position.getDeviceId());
        cacheManager.removeDevice(position.getDeviceId(), position);
    }

    private void processNextPosition(long deviceId) {
        Queue<QueuedPosition> queue = getQueue(deviceId);
        QueuedPosition next;
        synchronized (queue) {
            queue.poll(); // remove current position
            next = queue.peek();
        }
        pending.asReadLock().unlock();
        if (next != null) {
            next.ctx().executor().execute(() -> processPositionHandlers(next.ctx(), next.position()));
        }
    }

}
