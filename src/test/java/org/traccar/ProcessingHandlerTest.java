package org.traccar;

import com.google.inject.Injector;
import io.netty.channel.ChannelHandlerContext;
import io.netty.util.concurrent.DefaultEventExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.traccar.config.Config;
import org.traccar.config.Keys;
import org.traccar.database.NotificationManager;
import org.traccar.handler.BasePositionHandler;
import org.traccar.handler.FilterHandler;
import org.traccar.handler.PostProcessHandler;
import org.traccar.helper.PositionLogger;
import org.traccar.model.Position;
import org.traccar.session.cache.CacheManager;

import java.util.Date;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProcessingHandlerTest {

    private final DefaultEventExecutor executor = new DefaultEventExecutor();
    private final ChannelHandlerContext context = mock(ChannelHandlerContext.class);
    private final LinkedBlockingQueue<BasePositionHandler.Callback> callbacks = new LinkedBlockingQueue<>();

    private ProcessingHandler createHandler(int threshold) {
        Config config = new Config();
        config.setString(Keys.SERVER_BUFFERING_THRESHOLD, Integer.toString(threshold));
        when(context.executor()).thenReturn(executor);
        FilterHandler filter = mock(FilterHandler.class);
        doAnswer(call -> {
            callbacks.add(call.getArgument(1));
            return null;
        }).when(filter).handlePosition(any(), any());
        Injector injector = mock(Injector.class);
        when(injector.getInstance(FilterHandler.class)).thenReturn(filter);
        PostProcessHandler post = mock(PostProcessHandler.class);
        doAnswer(call -> {
            callbacks.add(call.getArgument(1));
            return null;
        }).when(post).handlePosition(any(), any());
        when(injector.getInstance(PostProcessHandler.class)).thenReturn(post);
        return new ProcessingHandler(injector, config, mock(CacheManager.class),
                mock(NotificationManager.class), mock(PositionLogger.class));
    }

    @AfterEach
    void close() {
        executor.shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
    }

    @Test
    void testNoPendingPositions() throws Exception {
        assertEquals(0, createHandler(0).awaitPending(60_000));
    }

    @Test
    void testPendingPostProcessing() throws Exception {
        var handler = createHandler(0);
        handler.channelRead(context, new Position());
        callbacks.remove().processed(false);
        var post = callbacks.poll(5, TimeUnit.SECONDS);
        assertEquals(1, handler.awaitPending(0));
        post.processed(false);
        assertEquals(0, handler.awaitPending(5000));
    }

    @Test
    void testPendingCallback() throws Exception {
        var handler = createHandler(0);
        handler.channelRead(context, new Position());
        assertEquals(1, handler.awaitPending(10));
        callbacks.remove().processed(true);
        assertEquals(0, handler.awaitPending(5000));
    }

    @Test
    void testBufferedPositionsWithEqualTimes() throws Exception {
        var handler = createHandler(100);
        for (int i = 0; i < 2; i++) {
            var position = new Position();
            position.setTime(new Date(0));
            position.setServerTime(new Date(0));
            position.set("reading", i);
            handler.channelRead(context, position);
        }
        assertEquals(2, handler.awaitPending(0));
        callbacks.poll(5, TimeUnit.SECONDS).processed(true);
        callbacks.poll(5, TimeUnit.SECONDS).processed(true);
        assertEquals(0, handler.awaitPending(5000));
    }

}
