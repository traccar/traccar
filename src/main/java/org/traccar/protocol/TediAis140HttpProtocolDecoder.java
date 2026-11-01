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
package org.traccar.protocol;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.ReferenceCountUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.traccar.BaseHttpProtocolDecoder;
import org.traccar.BaseProtocol;
import org.traccar.NetworkMessage;
import org.traccar.Protocol;
import org.traccar.handler.network.AcknowledgementHandler;

import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;

/**
 * HTTP decoder for the TEDI ITS-IRNS-01 (AIS-140) protocol.
 *
 * <p>The device posts its data string (LOGIN / GENERAL / HEALTH / OTA PARAMETER CHANGE /
 * BATCH - identical wire format to the TCP variant) as the raw HTTP request body. Field
 * parsing is shared with {@link TediAis140TcpProtocolDecoder} via
 * {@link TediAis140MessageDecoder}.
 */
public class TediAis140HttpProtocolDecoder extends BaseHttpProtocolDecoder {

    private static final Logger LOGGER = LoggerFactory.getLogger(TediAis140HttpProtocolDecoder.class);
    private static final String STANDARD_PROTOCOL_NAME = BaseProtocol.nameFromClass(TediAis140HttpProtocol.class);

    public TediAis140HttpProtocolDecoder(Protocol protocol) {
        super(protocol);
    }

    @Override
    public void channelRead(ChannelHandlerContext context, Object message) throws Exception {
        if (STANDARD_PROTOCOL_NAME.equals(getProtocolName())
                && message instanceof NetworkMessage networkMessage
                && networkMessage.getMessage() instanceof FullHttpRequest request) {
            FullHttpRequest retainedRequest = request.retainedDuplicate();
            SocketAddress remoteAddress = networkMessage.getRemoteAddress();
            boolean autoRead = context.channel().config().isAutoRead();

            context.channel().config().setAutoRead(false);
            ReferenceCountUtil.release(request);

            ChannelFuture response = sendImmediateAcknowledgement(context, remoteAddress);
            response.addListener(future -> {
                if (!future.isSuccess()) {
                    LOGGER.warn("Failed to send TEDI HTTP acknowledgement", future.cause());
                }
                context.channel().config().setAutoRead(autoRead);
                try {
                    TediAis140HttpProtocolDecoder.super.channelRead(
                            context, new NetworkMessage(retainedRequest, remoteAddress));
                } catch (Exception error) {
                    ReferenceCountUtil.safeRelease(retainedRequest);
                    context.fireExceptionCaught(error);
                }
            });
        } else {
            super.channelRead(context, message);
        }
    }

    @Override
    protected Object decode(
            Channel channel, SocketAddress remoteAddress, Object msg) throws Exception {

        FullHttpRequest request = (FullHttpRequest) msg;
        boolean dynamicForwarding = STANDARD_PROTOCOL_NAME.equals(getProtocolName());
        String sentence = request.content().toString(StandardCharsets.US_ASCII).trim();
        byte[] rawData = new byte[request.content().readableBytes()];
        request.content().getBytes(request.content().readerIndex(), rawData);

        Object result;
        try {
            result = TediAis140MessageDecoder.decode(
                    getProtocolName(),
                    imei -> getDeviceSession(channel, remoteAddress, imei),
                    sentence);
        } catch (RuntimeException error) {
            result = null;
        }

        if (dynamicForwarding) {
            TediAis140ForwardingContext.attach(result, rawData);
        } else {
            sendResponse(channel, result != null ? HttpResponseStatus.OK : HttpResponseStatus.BAD_REQUEST);
        }

        return result;
    }

    private static ChannelFuture sendImmediateAcknowledgement(
            ChannelHandlerContext context, SocketAddress remoteAddress) {
        ChannelHandlerContext acknowledgementContext =
                context.pipeline().context(AcknowledgementHandler.class);
        if (acknowledgementContext != null) {
            ByteBuf response = Unpooled.copiedBuffer(
                    "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n", StandardCharsets.US_ASCII);
            return acknowledgementContext.writeAndFlush(response);
        }
        return context.writeAndFlush(new NetworkMessage(createSuccessResponse(), remoteAddress));
    }

    private static DefaultFullHttpResponse createSuccessResponse() {
        DefaultFullHttpResponse response = new DefaultFullHttpResponse(
                HttpVersion.HTTP_1_1, HttpResponseStatus.OK, Unpooled.buffer(0));
        response.headers().set(HttpHeaderNames.CONTENT_LENGTH, 0);
        return response;
    }

    // BaseHttpProtocolDecoder normally sends a second response after decode() returns,
    // carrying any queued commands for the device. We already send our own response above,
    // so this must be suppressed (see OsmAndProtocolDecoder for the same pattern) - otherwise
    // two HTTP responses get written to the same connection, which corrupts the framing and
    // the client (e.g. Postman, or the device itself) just hangs waiting for a valid reply.
    @Override
    protected void sendQueuedCommands(Channel channel, SocketAddress remoteAddress, long deviceId) {
    }

}
