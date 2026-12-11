package org.traccar.schedule;

import org.apache.velocity.VelocityContext;
import org.junit.jupiter.api.Test;
import org.traccar.config.Config;
import org.traccar.config.Keys;
import org.traccar.mail.MailManager;
import org.traccar.model.User;
import org.traccar.notification.NotificationMessage;
import org.traccar.notification.TextTemplateFormatter;
import org.traccar.storage.Storage;

import java.util.Date;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class TaskExpirationsTest {

    @Test
    public void testFailedMessageDoesNotStopOthers() throws Exception {

        var expiration = new Date(System.currentTimeMillis() - 1000);
        var first = new User();
        first.setId(1);
        first.setExpirationTime(expiration);
        var second = new User();
        second.setId(2);
        second.setExpirationTime(expiration);

        var config = mock(Config.class);
        when(config.getBoolean(Keys.NOTIFICATION_EXPIRATION_USER)).thenReturn(true);
        var storage = mock(Storage.class);
        when(storage.getObjects(eq(User.class), any())).thenReturn(List.of(first, second));
        var formatter = mock(TextTemplateFormatter.class);
        when(formatter.prepareContext(any(), any(), any())).thenReturn(new VelocityContext());
        when(formatter.formatMessage(any(), any(), anyBoolean()))
                .thenReturn(new NotificationMessage("subject", "digest", "body", false));
        var mailManager = mock(MailManager.class);
        when(mailManager.sendMessage(any(), anyBoolean(), any(), any()))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("mail failed")));

        new TaskExpirations(config, storage, formatter, mailManager).run();

        verify(mailManager).sendMessage(eq(second), anyBoolean(), any(), any());

    }

}
