package org.traccar.database;

import org.junit.jupiter.api.Test;
import org.traccar.config.Config;
import org.traccar.config.Keys;
import org.traccar.model.Device;
import org.traccar.model.Event;
import org.traccar.model.Notification;
import org.traccar.model.Position;
import org.traccar.model.User;
import org.traccar.notification.NotificatorManager;
import org.traccar.notificators.Notificator;
import org.traccar.session.cache.CacheManager;
import org.traccar.storage.Storage;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class NotificationManagerTest {

    @Test
    public void testUpdateEvents() throws Exception {

        var notification = notification("sms", "mail");
        var user = new User();
        var channels = mock(NotificatorManager.class);
        when(channels.getNotificator("sms")).thenThrow(new RuntimeException("Disabled"));
        var mail = mock(Notificator.class);
        when(channels.getNotificator("mail")).thenReturn(mail);
        var event = new Event(Event.TYPE_DEVICE_ONLINE, 1L);
        when(mail.sendAsync(notification, user, event, null))
                .thenReturn(CompletableFuture.completedFuture(null));

        manager(channels, notification, user).updateEvents(events(event));

        verify(mail).sendAsync(notification, user, event, null);

    }

    @Test
    public void testUpdateEventsNext() throws Exception {

        var notification = notification("sms", "mail");
        var user = new User();
        var channels = mock(NotificatorManager.class);
        when(channels.getNotificator("sms")).thenThrow(new RuntimeException("Disabled"));
        var mail = mock(Notificator.class);
        when(channels.getNotificator("mail")).thenReturn(mail);
        var first = new Event(Event.TYPE_DEVICE_ONLINE, 1L);
        var second = new Event(Event.TYPE_DEVICE_ONLINE, 1L);
        when(mail.sendAsync(notification, user, first, null))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("Delivery failed")));
        when(mail.sendAsync(notification, user, second, null))
                .thenReturn(CompletableFuture.completedFuture(null));

        manager(channels, notification, user).updateEvents(events(first, second));

        verify(mail).sendAsync(notification, user, second, null);

    }

    private static Notification notification(String... types) {
        var notification = mock(Notification.class);
        when(notification.getType()).thenReturn(Event.TYPE_DEVICE_ONLINE);
        when(notification.getNotificatorsTypes()).thenReturn(new LinkedHashSet<>(List.of(types)));
        return notification;
    }

    private static NotificationManager manager(
            NotificatorManager channels, Notification notification, User user) throws Exception {
        var config = mock(Config.class);
        when(config.getLong(Keys.NOTIFICATOR_TIME_THRESHOLD)).thenReturn(Long.MAX_VALUE);
        var cache = mock(CacheManager.class);
        when(cache.withDevice(eq(1L), any())).thenAnswer(call -> call.getArgument(1, Callable.class).call());
        when(cache.getObject(Device.class, 1L)).thenReturn(new Device());
        when(cache.getDeviceNotifications(1L)).thenReturn(Set.of(notification));
        when(cache.getNotificationUsers(0L, 1L)).thenReturn(Set.of(user));
        return new NotificationManager(config, mock(Storage.class), cache, null, channels, null);
    }

    private static LinkedHashMap<Event, Position> events(Event... batch) {
        var events = new LinkedHashMap<Event, Position>();
        for (var event : batch) {
            events.put(event, null);
        }
        return events;
    }

}
