/*
 * Copyright 2026 Emmanuel Hernandez (e805177@gmail.com)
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
package org.traccar.media;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.traccar.database.CommandsManager;
import org.traccar.model.Command;
import org.traccar.schedule.ScheduleTask;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Singleton
public class VideoStreamSessions implements ScheduleTask {

    private static final Logger LOGGER = LoggerFactory.getLogger(VideoStreamSessions.class);

    private static final long START_TIMEOUT = 15_000;
    private static final long SESSION_TIMEOUT = 120_000;

    private record Stream(long deviceId, int channel) { }

    private static final class Viewer {
        private int count;
        private long lastAccess;
    }

    private static final class Viewers {
        private final Map<String, Viewer> sessions = new HashMap<>();
        private long startTime;
    }

    private final Map<Stream, Viewers> streams = new ConcurrentHashMap<>();
    private final CommandsManager commandsManager;
    private final VideoStreamManager streamManager;

    @Inject
    public VideoStreamSessions(CommandsManager commandsManager, VideoStreamManager streamManager) {
        this.commandsManager = commandsManager;
        this.streamManager = streamManager;
    }

    long currentTime() {
        return System.currentTimeMillis();
    }

    private void sendCommand(Command command) throws Exception {
        command.set(Command.KEY_NO_QUEUE, true);
        commandsManager.sendCommand(command);
    }

    private void start(Stream stream, Viewers viewers, Command command, String sessionId) throws Exception {
        long lastFrame = streamManager.getLastFrameTime(stream.deviceId(), stream.channel());
        if (viewers.sessions.isEmpty() || currentTime() - Math.max(lastFrame, viewers.startTime) > START_TIMEOUT) {
            sendCommand(command);
            viewers.startTime = currentTime();
        }
        var viewer = viewers.sessions.computeIfAbsent(sessionId, key -> new Viewer());
        viewer.count++;
        viewer.lastAccess = currentTime();
    }

    public void send(Command command, String sessionId) throws Exception {
        var stream = new Stream(command.getDeviceId(), command.getInteger(Command.KEY_INDEX, 1) & 0xFF);
        while (true) {
            var viewers = streams.computeIfAbsent(stream, key -> new Viewers());
            synchronized (viewers) {
                if (streams.get(stream) != viewers) {
                    continue;
                }
                try {
                    if (Command.TYPE_VIDEO_START.equals(command.getType())) {
                        start(stream, viewers, command, sessionId);
                    } else {
                        viewers.sessions.computeIfPresent(sessionId, (id, v) -> --v.count > 0 ? v : null);
                        if (viewers.sessions.isEmpty()) {
                            sendCommand(command);
                        }
                    }
                } finally {
                    if (viewers.sessions.isEmpty()) {
                        streams.remove(stream);
                    }
                }
                return;
            }
        }
    }

    public void refresh(long deviceId, int channel, String sessionId) {
        var viewers = streams.get(new Stream(deviceId, channel));
        if (viewers != null) {
            synchronized (viewers) {
                var viewer = viewers.sessions.get(sessionId);
                if (viewer != null) {
                    viewer.lastAccess = currentTime();
                }
            }
        }
    }

    @Override
    public void schedule(ScheduledExecutorService executor) {
        executor.scheduleWithFixedDelay(this, 30, 30, TimeUnit.SECONDS);
    }

    @Override
    public void run() {
        long cutoff = currentTime() - SESSION_TIMEOUT;
        streams.forEach((stream, viewers) -> {
            synchronized (viewers) {
                if (viewers.sessions.values().removeIf(viewer -> viewer.lastAccess < cutoff)
                        && viewers.sessions.isEmpty()) {
                    var command = new Command();
                    command.setDeviceId(stream.deviceId());
                    command.setType(Command.TYPE_VIDEO_STOP);
                    command.set(Command.KEY_INDEX, stream.channel());
                    try {
                        sendCommand(command);
                    } catch (Exception e) {
                        LOGGER.warn("Failed to stop video stream", e);
                    }
                    streams.remove(stream);
                }
            }
        });
    }

}
