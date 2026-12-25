package org.traccar.database;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.traccar.ServerManager;
import org.traccar.broadcast.BroadcastService;
import org.traccar.command.CommandSenderManager;
import org.traccar.media.VideoStreamManager;
import org.traccar.model.Command;
import org.traccar.model.Device;
import org.traccar.session.ConnectionManager;
import org.traccar.session.DeviceSession;
import org.traccar.session.cache.CacheManager;
import org.traccar.storage.Storage;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class CommandsManagerTest {

    private static final String START = Command.TYPE_VIDEO_START;
    private static final String STOP = Command.TYPE_VIDEO_STOP;

    private long time = 1_000_000;
    private final List<String> sent = new ArrayList<>();
    private final VideoStreamManager streamManager = new VideoStreamManager() {
        @Override
        protected long currentTime() {
            return time;
        }
    };
    private CommandsManager commandsManager;

    @BeforeEach
    public void setUp() throws Exception {
        var storage = mock(Storage.class);
        when(storage.getObject(eq(Device.class), any())).thenReturn(new Device());
        var deviceSession = mock(DeviceSession.class);
        when(deviceSession.supportsLiveCommands()).thenReturn(true);
        doAnswer(invocation -> sent.add(invocation.<Command>getArgument(0).getType()))
                .when(deviceSession).sendCommand(any());
        var connectionManager = mock(ConnectionManager.class);
        when(connectionManager.getDeviceSession(anyLong())).thenReturn(deviceSession);
        commandsManager = new CommandsManager(
                storage, mock(ServerManager.class), null, connectionManager, mock(BroadcastService.class),
                mock(NotificationManager.class), mock(CacheManager.class), mock(CommandSenderManager.class),
                streamManager);
    }

    private void send(String viewer, String type) throws Exception {
        Command command = new Command();
        command.setDeviceId(1);
        command.setType(type);
        commandsManager.sendCommand(command, viewer);
    }

    @Test
    public void testViewersShareStream() throws Exception {
        send("a", START);
        send("b", START);
        send("b", STOP);
        assertEquals(List.of(START), sent);
        send("a", STOP);
        assertEquals(List.of(START, STOP), sent);
    }

    @Test
    public void testAbandonedStream() throws Exception {
        send("a", START);
        time += 100_000;
        streamManager.getPlaylist(1, 1);
        time += 100_000;
        commandsManager.stopAbandonedStreams();
        assertEquals(List.of(START), sent);
        time += 100_000;
        commandsManager.stopAbandonedStreams();
        assertEquals(List.of(START, STOP), sent);
    }

    @Test
    public void testRestartAfterDroppedConnection() throws Exception {
        send("a", START);
        streamManager.removeStream(1, 1);
        send("b", START);
        assertEquals(List.of(START, START), sent);
    }

}
