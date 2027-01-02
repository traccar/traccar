package org.traccar.media;

import org.junit.jupiter.api.Test;
import org.traccar.database.CommandsManager;
import org.traccar.model.Command;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

public class VideoStreamSessionsTest {

    private long time;
    private final CommandsManager commandsManager = mock(CommandsManager.class);
    private final VideoStreamSessions sessions = new VideoStreamSessions(commandsManager, new VideoStreamManager()) {
        @Override
        long currentTime() {
            return time;
        }
    };

    private static Command command(String type) {
        var command = new Command();
        command.setType(type);
        command.setDeviceId(1);
        return command;
    }

    @Test
    public void testSharedStream() throws Exception {
        var start = command(Command.TYPE_VIDEO_START);
        var stop = command(Command.TYPE_VIDEO_STOP);

        sessions.send(start, "a");
        sessions.send(start, "a");
        sessions.send(start, "b");
        verify(commandsManager).sendCommand(start);

        sessions.send(stop, "b");
        sessions.send(stop, "a");
        verify(commandsManager, never()).sendCommand(stop);

        sessions.send(stop, "a");
        verify(commandsManager).sendCommand(stop);
    }

    @Test
    public void testSessionTimeout() throws Exception {
        var start = command(Command.TYPE_VIDEO_START);
        sessions.send(start, "a");
        sessions.send(start, "b");
        time += 90_000;
        sessions.refresh(1, 1, "b");
        time += 60_000;
        sessions.run();
        verify(commandsManager).sendCommand(start);
        verifyNoMoreInteractions(commandsManager);

        var stop = command(Command.TYPE_VIDEO_STOP);
        sessions.send(stop, "b");
        verify(commandsManager).sendCommand(stop);
    }

}
