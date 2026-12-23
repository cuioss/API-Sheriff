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

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicBoolean;


import io.quarkus.runtime.annotations.RegisterForReflection;
import io.vertx.core.Handler;
import io.vertx.core.http.HttpConnection;
import io.vertx.core.net.impl.ConnectionBase;
import org.jspecify.annotations.Nullable;

/**
 * Keeps the close handler of a client connection alive across its WebSocket upgrade.
 * <p>
 * <strong>Why.</strong> Quarkus enforces the connection cap ({@code quarkus.http.limits.max-connections})
 * with one counter: it counts a connection when it is accepted and gives the slot back in the
 * {@link HttpConnection#closeHandler(Handler)} it sets there. Vert.x 5 completes a WebSocket upgrade by
 * replacing the HTTP connection object in the channel pipeline with a WebSocket one, and only the object
 * in the pipeline is told that the channel closed. The close handler of the HTTP connection is therefore
 * never called, and every upgraded connection keeps its slot for the life of the process. Once as many
 * upgrades as the cap allows have been made, the listener closes every new connection, of whatever
 * protocol, until the gateway is restarted (quarkusio/quarkus#59533).
 * <p>
 * <strong>How.</strong> {@link #retain(HttpConnection)}, called before the upgrade, also runs the
 * connection's close handler from the close of the underlying channel, which no upgrade replaces. The
 * handler runs once, whichever of the two paths reports the close first, so a connection that is not
 * upgraded after all, or a Vert.x that calls the handler after an upgrade again, gives back one slot and
 * not two. A connection without a close handler is left as it is, so this does nothing once Quarkus
 * counts by the channel itself.
 * <p>
 * Vert.x offers no way to read the handler back, so it is read from the field that holds it. A Vert.x
 * without that field fails the initialization of this class, and with it the first upgrade any test
 * makes.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
// The field is read through a VarHandle; registered so a native image keeps it.
@RegisterForReflection(targets = ConnectionBase.class, methods = false)
final class UpgradedConnectionClose {

    /** {@code ConnectionBase.closeHandler}, guarded by the connection's monitor. */
    private static final VarHandle CLOSE_HANDLER = closeHandlerField();

    private UpgradedConnectionClose() {
        // static helper only
    }

    /**
     * Makes the close handler {@code connection} carries now run when its channel closes, upgraded or
     * not. Must be called on the connection's event loop, before the upgrade. A repeated call changes
     * nothing.
     *
     * @param connection the client connection about to be upgraded
     */
    static void retain(HttpConnection connection) {
        // A channel that is closed already reports its close to the handler itself: nothing replaces the
        // HTTP connection in a pipeline that is gone.
        if (!(connection instanceof ConnectionBase transport) || !transport.channel().isActive()) {
            return;
        }
        Handler<Void> closeHandler = closeHandlerOf(transport);
        if (closeHandler == null || closeHandler instanceof RunOnce) {
            return;
        }
        RunOnce once = new RunOnce(closeHandler);
        transport.closeHandler(once);
        transport.closeFuture().onComplete(closed -> once.handle(null));
    }

    @SuppressWarnings("unchecked") // the field is declared as Handler<Void>
    private static @Nullable Handler<Void> closeHandlerOf(ConnectionBase transport) {
        synchronized (transport) { // NOSONAR java:S2445 the monitor Vert.x itself guards the field with
            return (Handler<Void>) CLOSE_HANDLER.get(transport);
        }
    }

    private static VarHandle closeHandlerField() {
        try {
            return MethodHandles.privateLookupIn(ConnectionBase.class, MethodHandles.lookup())
                    .findVarHandle(ConnectionBase.class, "closeHandler", Handler.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Hands the first close it is told about to the wrapped handler, and drops the rest. */
    private static final class RunOnce implements Handler<Void> {

        private final Handler<Void> delegate;
        private final AtomicBoolean ran = new AtomicBoolean();

        RunOnce(Handler<Void> delegate) {
            this.delegate = delegate;
        }

        @Override
        public void handle(@Nullable Void event) {
            if (ran.compareAndSet(false, true)) {
                delegate.handle(event);
            }
        }
    }
}
