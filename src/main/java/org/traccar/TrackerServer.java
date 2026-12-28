/*
 * Copyright 2012 - 2026 Anton Tananaev (anton@traccar.org)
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

import io.netty.bootstrap.AbstractBootstrap;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.group.ChannelGroup;
import io.netty.channel.group.DefaultChannelGroup;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.ssl.SslHandler;
import io.netty.util.concurrent.GlobalEventExecutor;
import org.traccar.config.Config;
import org.traccar.config.Keys;

import java.net.InetSocketAddress;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;

public abstract class TrackerServer implements TrackerConnector {

    private final boolean datagram;
    private final boolean secure;

    private final AbstractBootstrap<?, ?> bootstrap;

    private final String address;

    private ChannelGroup channelGroup = new DefaultChannelGroup(GlobalEventExecutor.INSTANCE, true);

    @Override
    public boolean isDatagram() {
        return datagram;
    }

    @Override
    public boolean isSecure() {
        return secure;
    }

    public TrackerServer(Config config, String protocol, boolean datagram) {
        secure = config.getBoolean(Keys.PROTOCOL_SSL.withPrefix(protocol));
        address = config.getString(Keys.PROTOCOL_ADDRESS.withPrefix(protocol));

        BasePipelineFactory pipelineFactory = new BasePipelineFactory(this, config, protocol) {
            @Override
            protected void addTransportHandlers(PipelineBuilder pipeline) {
                try {
                    if (isSecure()) {
                        SSLEngine engine = SSLContext.getDefault().createSSLEngine();
                        engine.setUseClientMode(false);
                        pipeline.addLast(new SslHandler(engine));
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }

            @Override
            protected void addProtocolHandlers(PipelineBuilder pipeline) {
                TrackerServer.this.addProtocolHandlers(pipeline, config);
            }
        };

        this.datagram = datagram;
        var eventLoopGroupFactory = Main.getInjector().getInstance(EventLoopGroupFactory.class);
        if (datagram) {
            bootstrap = new Bootstrap()
                    .group(eventLoopGroupFactory.getWorkerGroup())
                    .channel(NioDatagramChannel.class)
                    .handler(pipelineFactory);
        } else {
            bootstrap = new ServerBootstrap()
                    .group(eventLoopGroupFactory.getBossGroup(), eventLoopGroupFactory.getWorkerGroup())
                    .channel(NioServerSocketChannel.class)
                    .childHandler(pipelineFactory);
        }
    }

    protected abstract void addProtocolHandlers(PipelineBuilder pipeline, Config config);

    public String getAddress() {
        return address;
    }

    @Override
    public void start(int port) throws Exception {
        if (bootstrap instanceof ServerBootstrap serverBootstrap) {
            serverBootstrap.childAttr(BasePipelineFactory.CHANNEL_GROUP, channelGroup);
        } else {
            bootstrap.attr(BasePipelineFactory.CHANNEL_GROUP, channelGroup);
        }
        if (address == null) {
            bind(new InetSocketAddress(port));
        } else {
            for (String value : address.split(",")) {
                bind(new InetSocketAddress(value.trim(), port));
            }
        }
    }

    private void bind(InetSocketAddress endpoint) {
        Channel channel = bootstrap.bind(endpoint).syncUninterruptibly().channel();
        if (!datagram) {
            channelGroup.add(channel);
        }
    }

    @Override
    public void stop() {
        channelGroup.close().awaitUninterruptibly();
        channelGroup = new DefaultChannelGroup(GlobalEventExecutor.INSTANCE, true);
    }

}
