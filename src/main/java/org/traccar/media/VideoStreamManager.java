/*
 * Copyright 2026 Anton Tananaev (anton@traccar.org)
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

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.TooLongFrameException;

import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

@Singleton
public class VideoStreamManager {

    private static final int MAX_SEGMENTS = 5;
    private static final int MAX_SEGMENT_SIZE = 5 * 1024 * 1024;

    private static final long ACTIVE_TIMEOUT = 15 * 1000; // without frames a stream is considered lost
    private static final long VIEWER_TIMEOUT = 120 * 1000; // browsers can throttle background tabs to a minute

    private final Map<String, DeviceStream> streams = new ConcurrentHashMap<>();
    private final Map<String, StreamViewers> streamViewers = new ConcurrentHashMap<>();

    @Inject
    public VideoStreamManager() {}

    protected long currentTime() {
        return System.currentTimeMillis();
    }

    /**
     * Registers a viewer and sends the start command, unless the stream is already active. Viewer is null for
     * commands that are not sent by a viewer (for example, notification commands). Those can come from the device event
     * loop, so they must not wait for the lock: its owner can be waiting for the same event loop to send a command.
     */
    public <T> T startStream(
            long deviceId, int channel, @Nullable String viewer, Callable<T> sender) throws Exception {
        StreamViewers state = getStreamViewers(deviceId, channel);
        if (viewer == null) {
            return sendStart(state, sender);
        } else {
            // viewer commands are sent under the lock to keep the order of start and stop
            synchronized (state) {
                T result = sendStart(state, sender);
                state.viewers.merge(viewer, 1, Integer::sum);
                state.accessTime = currentTime();
                return result;
            }
        }
    }

    private <T> T sendStart(StreamViewers state, Callable<T> sender) throws Exception {
        if (!state.started || !isActive(state)) {
            T result = sender.call();
            state.started = true;
            state.startTime = currentTime();
            return result;
        } else {
            return null;
        }
    }

    /**
     * Unregisters a viewer and sends the stop command, unless there are other viewers.
     */
    public <T> T stopStream(
            long deviceId, int channel, @Nullable String viewer, Callable<T> sender) throws Exception {
        StreamViewers state = getStreamViewers(deviceId, channel);
        if (viewer == null) {
            return sendStop(state, sender);
        } else {
            synchronized (state) {
                state.viewers.computeIfPresent(viewer, (k, count) -> count > 1 ? count - 1 : null);
                return sendStop(state, sender);
            }
        }
    }

    private <T> T sendStop(StreamViewers state, Callable<T> sender) throws Exception {
        if (state.viewers.isEmpty()) {
            state.started = false;
            return sender.call();
        } else {
            return null;
        }
    }

    /**
     * Stops streams where viewers disappeared without sending the stop command.
     */
    public void stopAbandonedStreams(BiConsumer<Long, Integer> sender) {
        for (StreamViewers state : streamViewers.values()) {
            synchronized (state) {
                if (!state.viewers.isEmpty() && currentTime() - state.accessTime > VIEWER_TIMEOUT) {
                    state.viewers.clear();
                    state.started = false;
                    sender.accept(state.deviceId, state.channel);
                }
            }
        }
    }

    private StreamViewers getStreamViewers(long deviceId, int channel) {
        return streamViewers.computeIfAbsent(
                deviceId + "_" + channel, k -> new StreamViewers(deviceId, channel));
    }

    private boolean isActive(StreamViewers state) {
        DeviceStream stream = streams.get(state.deviceId + "_" + state.channel);
        long activeTime = Math.max(state.startTime, stream != null ? stream.frameTime : 0);
        return currentTime() - activeTime < ACTIVE_TIMEOUT;
    }

    private void updateAccessTime(long deviceId, int channel) {
        StreamViewers state = streamViewers.get(deviceId + "_" + channel);
        if (state != null) {
            state.accessTime = currentTime();
        }
    }

    public void handleFrame(
            long deviceId, int channel, ByteBuf nalData, long timestamp, boolean isKeyFrame, int payloadType) {
        DeviceStream stream = streams.computeIfAbsent(deviceId + "_" + channel, k -> new DeviceStream());
        stream.frameTime = currentTime();
        stream.addFrame(nalData, timestamp, isKeyFrame, payloadType);
    }

    public String getPlaylist(long deviceId, int channel) {
        updateAccessTime(deviceId, channel);
        DeviceStream stream = streams.get(deviceId + "_" + channel);
        return stream != null ? stream.getPlaylist() : DeviceStream.EMPTY_PLAYLIST;
    }

    public void removeStream(long deviceId, int channel) {
        DeviceStream stream = streams.remove(deviceId + "_" + channel);
        if (stream != null) {
            stream.release();
        }
        StreamViewers state = streamViewers.get(deviceId + "_" + channel);
        if (state != null) {
            state.startTime = 0; // allow the next viewer to start the stream again
        }
    }

    public ByteBuf getSegment(long deviceId, int channel, int index) {
        updateAccessTime(deviceId, channel);
        DeviceStream stream = streams.get(deviceId + "_" + channel);
        return stream != null ? stream.getSegment(index) : null;
    }

    private static final class StreamViewers {

        private final long deviceId;
        private final int channel;
        private final Map<String, Integer> viewers = new ConcurrentHashMap<>();
        private volatile boolean started;
        private volatile long startTime;
        private volatile long accessTime;

        private StreamViewers(long deviceId, int channel) {
            this.deviceId = deviceId;
            this.channel = channel;
        }
    }

    static class DeviceStream {

        private record Segment(ByteBuf data, long duration) { }

        private final VideoStreamWriter writer = new VideoStreamWriter();
        private final LinkedHashMap<Integer, Segment> segments = new LinkedHashMap<>();
        private ByteBuf currentSegment;
        private int segmentIndex;
        private long firstTimestamp;
        private long segmentTimestamp;
        private boolean released;
        private volatile long frameTime;

        synchronized void addFrame(ByteBuf nalData, long timestamp, boolean isKeyFrame, int payloadType) {
            if (released || (currentSegment == null && !isKeyFrame)) {
                return;
            }
            if (isKeyFrame && currentSegment != null && timestamp > segmentTimestamp) {
                finalizeSegment(timestamp);
            }

            if (currentSegment == null) {
                currentSegment = Unpooled.buffer(1024, MAX_SEGMENT_SIZE);
                segmentTimestamp = timestamp;
                if (segmentIndex == 0) {
                    firstTimestamp = timestamp;
                }
            }

            try {
                writer.write(currentSegment, nalData, timestamp - firstTimestamp, isKeyFrame, payloadType);
            } catch (IndexOutOfBoundsException e) {
                release();
                throw new TooLongFrameException(e);
            }
        }

        private void finalizeSegment(long timestamp) {
            segments.put(segmentIndex++, new Segment(currentSegment, timestamp - segmentTimestamp));
            currentSegment = null;

            while (segments.size() > MAX_SEGMENTS) {
                Integer oldest = segments.keySet().iterator().next();
                segments.remove(oldest).data().release();
            }
        }

        synchronized void release() {
            released = true;
            if (currentSegment != null) {
                currentSegment.release();
                currentSegment = null;
            }
            for (Segment segment : segments.values()) {
                segment.data().release();
            }
            segments.clear();
        }

        static final String EMPTY_PLAYLIST =
                "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:5\n#EXT-X-MEDIA-SEQUENCE:0\n";

        synchronized String getPlaylist() {
            if (segments.isEmpty()) {
                return EMPTY_PLAYLIST;
            }

            int firstIndex = segments.keySet().iterator().next();

            StringBuilder sb = new StringBuilder();
            sb.append("#EXTM3U\n");
            sb.append("#EXT-X-VERSION:3\n");
            sb.append("#EXT-X-TARGETDURATION:5\n");
            sb.append("#EXT-X-MEDIA-SEQUENCE:").append(firstIndex).append("\n");

            for (Map.Entry<Integer, Segment> entry : segments.entrySet()) {
                sb.append("#EXTINF:").append(entry.getValue().duration() / 1000.0).append(",\n");
                sb.append(entry.getKey()).append(".ts\n");
            }

            return sb.toString();
        }

        synchronized ByteBuf getSegment(int index) {
            Segment segment = segments.get(index);
            return segment != null ? segment.data().retainedDuplicate() : null;
        }
    }

}
