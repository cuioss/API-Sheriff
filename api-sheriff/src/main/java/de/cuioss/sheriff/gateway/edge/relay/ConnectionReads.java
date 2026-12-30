/*
 * Copyright © 2025-present CUI-OpenSource-Software (info@cuioss.de)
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
package de.cuioss.sheriff.gateway.edge.relay;

import io.netty.channel.Channel;
import io.vertx.core.net.impl.VertxConnection;
import io.vertx.core.net.impl.VertxHandler;
import org.jspecify.annotations.Nullable;

/**
 * Pauses and resumes the reading of a WebSocket leg's <em>connection</em>, for the WebSocket relay.
 * <p>
 * The relay needs this for a leg whose peer reads nothing. Pausing a Vert.x WebSocket stops the
 * delivery of its frames, not the handling of what its connection reads, and Vert.x answers every
 * ping as it is read; the answers to a peer that reads none pile up without bound. A paused
 * connection handles nothing it reads: Vert.x keeps a few messages and then stops reading the
 * channel, so the flood stays in the peer's own send buffer.
 * <p>
 * It is done through Vert.x's connection and never through the channel's auto-read setting. Vert.x
 * switches auto-read off and on for this very flow control and keeps a private record of what it
 * set, so a second writer of the setting leaves that record wrong. The relay once switched auto-read
 * back on when it resumed, on a connection Vert.x had switched off and still held frames for: Vert.x,
 * trusting its record, never switched it off again, and the connection read a flooding peer into
 * memory without bound.
 * <p>
 * Vert.x offers the pause of a connection on no public type; the connection is reached through the
 * handler Vert.x installs in the channel's pipeline. A channel without one — a test double — is
 * left alone, and the leg is then paused only.
 * <p>
 * <strong>The WebSocket of the connection pauses and resumes it as well</strong>, when its queue of
 * undelivered frames fills and drains, and it calls the connection only when its own state changes.
 * So a caller resumes a connection only when that queue is known to be drained: resumed while the
 * queue is still over its mark, the connection would feed a queue that no longer pushes back.
 * {@code WebSocketRelayStage} resumes it in a task of its own behind the delivery it started, and
 * only when the relay has not been held back again by then.
 * <p>
 * Both calls hand over to the channel's event loop when made from another thread.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
final class ConnectionReads {

    private ConnectionReads() {
    }

    /**
     * @param channel the channel of the leg; {@code null} or inactive leaves nothing to do
     * @return whether the connection of the channel was told to pause
     */
    static boolean pause(@Nullable Channel channel) {
        VertxConnection connection = connectionOf(channel);
        if (channel == null || connection == null) {
            return false;
        }
        onEventLoop(channel, connection::doPause);
        return true;
    }

    /**
     * Closes a channel at once, past its pipeline. The close Vert.x offers for a WebSocket connection
     * first writes a close frame and waits for the peer's answer, which a peer that takes no bytes
     * never gives; the channel's own close discards what is still to be written and closes the socket.
     *
     * @param channel the channel to close
     */
    static void closeAtOnce(Channel channel) {
        channel.eventLoop().execute(() -> channel.unsafe().close(channel.voidPromise()));
    }

    /**
     * Resumes a connection {@link #pause} paused: what it kept is handled, and the channel is read
     * again once that is done.
     *
     * @param channel the channel of the leg; {@code null} or inactive leaves nothing to do
     */
    static void resume(@Nullable Channel channel) {
        VertxConnection connection = connectionOf(channel);
        if (channel != null && connection != null) {
            onEventLoop(channel, connection::doResume);
        }
    }

    private static @Nullable VertxConnection connectionOf(@Nullable Channel channel) {
        if (channel == null || !channel.isActive()) {
            return null;
        }
        VertxHandler<?> handler = channel.pipeline().get(VertxHandler.class);
        return handler == null ? null : handler.getConnection();
    }

    private static void onEventLoop(Channel channel, Runnable action) {
        if (channel.eventLoop().inEventLoop()) {
            action.run();
        } else {
            channel.eventLoop().execute(action);
        }
    }
}
