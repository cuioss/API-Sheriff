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
package de.cuioss.sheriff.gateway.edge.upstream;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.LongSupplier;


import de.cuioss.tools.logging.CuiLogger;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientRequest;
import io.vertx.core.http.HttpConnection;
import io.vertx.core.http.RequestOptions;

/**
 * Takes an upstream HTTP/2 connection out of use before the streams the gateway resets on it become a
 * reason for the upstream to end it.
 * <p>
 * The calls of many callers share one HTTP/2 connection, and a call its caller gives up is a stream reset
 * on it. An upstream that defends itself against a flood of resets counts them per connection and, past
 * its limit, closes the connection with every call in flight on it. One caller that opens and cancels calls
 * could so end the calls of all others. The gateway therefore counts first: the connection that carries
 * {@link #RESETS_PER_CONNECTION} resets within {@link #RESET_WINDOW} is <em>retired</em>.
 * <p>
 * <strong>A retired connection takes no new call, and its calls run to their end.</strong> It leaves the
 * client's pool, the next call opens or uses another connection, and the connection closes once its last
 * stream has ended. Nothing bounds how long that takes, as nothing bounds a long stream on a connection in
 * use. Resets of the streams still open on it go on being sent on it: at most
 * {@link EgressClients#HTTP2_STREAMS_PER_CONNECTION} less one, so a connection carries fewer than twice
 * {@link #RESETS_PER_CONNECTION} within one {@link #RESET_WINDOW}; its lifetime has no such bound.
 * <p>
 * <strong>The number of retired connections still open is bounded.</strong> Each of them carries a call, and a
 * call holds an admission permit, so there are never more of them than the gateway admits requests. The
 * same number is enforced here, never below {@link #RETIRING_FLOOR}: past it the calls still open on the
 * connection retired longest ago are reset, which closes it. Closing it directly would not do: Vert.x
 * goes on waiting for the streams of a connection it is already shutting down.
 * <p>
 * <strong>A call handed a connection at that moment is not lost.</strong> A request obtained from the pool has no
 * stream until its head is written, and a connection that is shutting down without an open stream closes
 * under it. So a connection is shut down only when no request stands between the pool and the end of its
 * {@linkplain #leavingAfter send callback}; a request obtained after the retirement is released unsent and
 * obtained again from another connection; and the head of every request still unwritten,
 * as that of a call whose body has not begun, is written before the shutdown, which opens its stream.
 * <p>
 * Only the connections of a {@linkplain #watch watched} client are counted — the forced-HTTP/2 clients of
 * {@link EgressClients}. A reset on any other connection is none of this class's business: an HTTP/1.1 reset
 * closes its connection anyway.
 * <p>
 * Thread-safe. No lock is held while a connection, a request or a promise is called.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
final class UpstreamConnectionRetirement {

    /**
     * The number of resets within {@link #RESET_WINDOW} at which a connection is retired: half of what the
     * strictest common default allows, 200 within 30 seconds in Netty, so that the streams still
     * open on the connection may be reset as well.
     */
    static final int RESETS_PER_CONNECTION = 100;

    /** The sliding window the resets of a connection are counted in, the one Netty counts in. */
    static final Duration RESET_WINDOW = Duration.ofSeconds(30);

    /** The least number of retired connections allowed to run their calls to the end, whatever the admission cap. */
    static final int RETIRING_FLOOR = 16;

    private static final CuiLogger LOGGER = new CuiLogger(UpstreamConnectionRetirement.class);

    /**
     * The time Vert.x is given to shut a connection down before it closes it forcibly. It requires one; this
     * one is never reached, so the calls in flight end the connection and no timer does.
     */
    private static final Duration UNBOUNDED_DRAIN = Duration.ofDays(365);

    private static final String WAIT_EXPIRED = "The wait for a connection in place of a retired one timed out";

    private static final String ATTEMPTS_SPENT = "Every connection obtained for the call was retired meanwhile";

    /**
     * How often a request is obtained because the connection of the one before was retired meanwhile. The last
     * attempt fails as an expired wait does; it never sends on a retired connection.
     */
    static final int MAX_ACQUISITIONS = 16;

    /**
     * The requests handed out on a watched connection, by any instance: a reset knows its request alone. A request
     * leaves with its last reference; no value refers to its request strongly, so none keeps itself here.
     */
    private static final Map<HttpClientRequest, WatchedConnection> WATCHED =
            Collections.synchronizedMap(new WeakHashMap<>());

    private final int maxRetiring;
    private final LongSupplier nanoClock;
    private final int maxAcquisitions;
    /**
     * The connections counted here. The keys are weak and no value refers to its connection, so one that closed
     * unnoticed leaves no entry behind.
     */
    private final Map<HttpConnection, WatchedConnection> connections = Collections.synchronizedMap(new WeakHashMap<>());
    /** The retired connections still open, the one retired longest ago first. Guarded by itself. */
    private final Deque<WatchedConnection> retiring = new ArrayDeque<>();

    /**
     * @param admissionCap the resolved {@code edge_hardening.admission_cap}, which bounds the retired
     *                     connections still open, never below {@link #RETIRING_FLOOR}
     */
    UpstreamConnectionRetirement(int admissionCap) {
        this(Math.max(admissionCap, RETIRING_FLOOR), System::nanoTime, MAX_ACQUISITIONS);
    }

    /**
     * <strong>Test-only.</strong> As the other constructor, with the bound taken as it is, the clock the
     * window is measured with and the number of attempts to obtain a request.
     */
    UpstreamConnectionRetirement(int maxRetiring, LongSupplier nanoClock, int maxAcquisitions) {
        this.maxAcquisitions = maxAcquisitions;
        this.maxRetiring = maxRetiring;
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
    }

    /**
     * Counts the resets on every connection of {@code client} from now on.
     *
     * @param client an HTTP/2 client no request was obtained from yet
     * @return the client to use in its place. It hands out no request on a retired connection, and every
     *         request it hands out must be passed on to a step wrapped in {@link #leavingAfter}: until then its
     *         connection is not shut down
     */
    HttpClient watch(HttpClient client) {
        return new WatchedClient(client);
    }

    /**
     * Obtains a request on a connection that is not retired. However often it has to be obtained again, the
     * wait for it is bounded once, by the connect timeout of {@code options}; and every further attempt is made
     * on the context of the first one, so the caller's next step still runs on the context of the request it is
     * given — nothing of the answer can arrive before that step returned.
     */
    private Future<HttpClientRequest> acquire(HttpClient client, RequestOptions options, int attempts) {
        long startedAt = System.nanoTime();
        return client.request(options).compose(request -> {
            WatchedConnection watched = watchedConnection(request.connection());
            if (watched.enter(request)) {
                WATCHED.put(request, watched);
                return Future.succeededFuture(request);
            }
            // Released unsent: no stream was opened for it. Its handler only keeps Vert.x from logging the
            // reset as an unhandled failure.
            request.exceptionHandler(released -> LOGGER.trace(released, "Request on a retired connection released"));
            request.reset();
            if (attempts <= 1) {
                return Future.failedFuture(new TimeoutException(ATTEMPTS_SPENT));
            }
            return onCurrentContext(within(remaining(options, startedAt), watched.outOfUse.future()))
                    .compose(_ -> {
                        long remaining = remaining(options, startedAt);
                        return remaining == 0 ? Future.failedFuture(new TimeoutException(WAIT_EXPIRED))
                                : acquire(client, new RequestOptions(options).setConnectTimeout(remaining), attempts - 1);
                    });
        });
    }

    /** What is left of the connect timeout of {@code options} in milliseconds; negative when it sets none. */
    private static long remaining(RequestOptions options, long startedAt) {
        long timeout = options.getConnectTimeout();
        return timeout < 0 ? timeout
                : Math.clamp(timeout - Duration.ofNanos(System.nanoTime() - startedAt).toMillis(), 0L, timeout);
    }

    private static Future<Void> within(long millis, Future<Void> wait) {
        if (millis < 0) {
            return wait;
        }
        return millis == 0 ? Future.failedFuture(new TimeoutException(WAIT_EXPIRED))
                : wait.timeout(millis, TimeUnit.MILLISECONDS);
    }

    /** {@code future}, completing on the context of the caller whichever thread completes it. */
    private static Future<Void> onCurrentContext(Future<Void> future) {
        Context context = Vertx.currentContext();
        Promise<Void> onContext = Promise.promise();
        future.onSuccess(_ -> context.runOnContext(_ -> onContext.complete()))
                .onFailure(failure -> context.runOnContext(_ -> onContext.fail(failure)));
        return onContext.future();
    }

    /** The count of {@code connection}, which starts with the first request obtained on it. */
    private WatchedConnection watchedConnection(HttpConnection connection) {
        WatchedConnection known = connections.get(connection);
        if (known != null) {
            return known;
        }
        WatchedConnection added = new WatchedConnection(this);
        WatchedConnection raced = connections.putIfAbsent(connection, added);
        if (raced != null) {
            return raced;
        }
        // Called on the connection's context while it is being taken out of the pool: one turn later it is out.
        connection.shutdownHandler(_ -> Vertx.currentContext().runOnContext(_ -> added.outOfUse.tryComplete()));
        return added;
    }

    /**
     * Wraps the step that sends a request, so that the watched connection it was obtained on is not shut down
     * before the step has run. A request of any other client passes through.
     *
     * @param send the step; once it returns, nothing but the head stands between the request and its stream
     * @return the step to compose onto the acquisition
     */
    static <T> Function<HttpClientRequest, Future<T>> leavingAfter(Function<HttpClientRequest, Future<T>> send) {
        return request -> {
            WatchedConnection watched = WATCHED.get(request);
            try {
                return send.apply(request);
            } finally {
                if (watched != null) {
                    watched.leave(request.connection());
                }
            }
        };
    }

    /**
     * Resets {@code request} and counts the reset on its connection. Of several threads that reset one
     * request, the first counts and sends it and the others do nothing: a second send between the count and the
     * send of the first would make that one fail and take its count back. A request whose exchange has ended
     * is not counted, since no reset is sent for it. Where it was taken for the last reset its connection was
     * allowed, the connection stays retired all the same, one reset early: that costs a reconnect, and a
     * retirement is never undone.
     *
     * @param request the upstream request to reset
     */
    static void reset(HttpClientRequest request) {
        WatchedConnection watched = WATCHED.get(request);
        if (watched == null) {
            request.reset();
        } else if (watched.requests.remove(request)) {
            watched.reset(request);
        }
    }

    /** Admits {@code connection} to the retired ones still open, ending the calls of the oldest past the bound. */
    private void admitRetiring(WatchedConnection connection) {
        WatchedConnection oldest = null;
        synchronized (retiring) {
            retiring.addLast(connection);
            if (retiring.size() > maxRetiring) {
                oldest = retiring.pollFirst();
            }
        }
        if (oldest != null) {
            LOGGER.debug("More than %s retired upstream connections are open; closing the oldest", maxRetiring);
            oldest.openRequests().forEach(HttpClientRequest::reset);
        }
    }

    private void leaveRetiring(WatchedConnection connection) {
        synchronized (retiring) {
            retiring.remove(connection);
        }
    }

    /** A client whose requests are all obtained on connections that are not retired. */
    private final class WatchedClient implements HttpClient {

        private final HttpClient delegate;

        private WatchedClient(HttpClient delegate) {
            this.delegate = delegate;
        }

        @Override
        public Future<HttpClientRequest> request(RequestOptions options) {
            return acquire(delegate, options, maxAcquisitions);
        }

        @Override
        public Future<Void> shutdown(Duration timeout) {
            return delegate.shutdown(timeout);
        }
    }

    /** One open upstream connection and the resets it carried. Its counters are guarded by itself. */
    private static final class WatchedConnection {

        private final UpstreamConnectionRetirement owner;
        /** Completes once the connection has left the pool, or was closed. */
        private final Promise<Void> outOfUse = Promise.promise();
        /** The requests handed this connection; each leaves with its reset or with its last reference. */
        private final Set<HttpClientRequest> requests =
                Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
        /** When each reset of the last window was sent, the oldest first. */
        private final Deque<Long> resets = new ArrayDeque<>();
        private int entered;
        private boolean retired;
        private boolean shutDown;

        private WatchedConnection(UpstreamConnectionRetirement owner) {
            this.owner = owner;
        }

        /**
         * @param request the request the pool handed this connection
         * @return whether the request may be sent on this connection
         */
        private synchronized boolean enter(HttpClientRequest request) {
            if (retired) {
                return false;
            }
            entered++;
            requests.add(request);
            return true;
        }

        private void leave(HttpConnection connection) {
            boolean last;
            synchronized (this) {
                entered--;
                last = retired && entered == 0 && !shutDown;
                shutDown |= last;
            }
            if (last) {
                shutDown(connection);
            }
        }

        /**
         * Counts the reset first and sends it then. The reset frees a stream, and a call that took it before
         * the reset was counted would be one more on a connection that is due to be retired.
         */
        private void reset(HttpClientRequest request) {
            long now = owner.nanoClock.getAsLong();
            boolean retiredByThis;
            boolean idle;
            synchronized (this) {
                retiredByThis = countReset(now);
                idle = retiredByThis && entered == 0;
                shutDown |= idle;
            }
            if (request.reset().failed()) {
                synchronized (this) {
                    resets.removeLastOccurrence(now);
                }
            }
            if (retiredByThis) {
                LOGGER.debug("An upstream connection carried %s resets within %s and is taken out of use",
                        RESETS_PER_CONNECTION, RESET_WINDOW);
            }
            if (idle) {
                shutDown(request.connection());
            }
        }

        /** Counts a reset sent at {@code now}; called with the lock held. Returns whether it retires the connection. */
        private boolean countReset(long now) {
            while (!resets.isEmpty() && now - resets.peekFirst() > RESET_WINDOW.toNanos()) {
                resets.removeFirst();
            }
            resets.addLast(now);
            if (retired || resets.size() < RESETS_PER_CONNECTION) {
                return false;
            }
            retired = true;
            return true;
        }

        private void shutDown(HttpConnection connection) {
            openRequests().forEach(WatchedConnection::openStream);
            owner.admitRetiring(this);
            // Never called on the connection's event loop, where it would overtake the heads other threads
            // have written and queued there; called from any other thread it is queued behind them.
            Thread.startVirtualThread(() -> connection.shutdown(UNBOUNDED_DRAIN).onComplete(_ -> {
                // The connection closed: after its last stream, or already before it could be shut down.
                owner.leaveRetiring(this);
                outOfUse.tryComplete();
            }));
        }

        private List<HttpClientRequest> openRequests() {
            synchronized (requests) {
                return List.copyOf(requests);
            }
        }

        private static void openStream(HttpClientRequest request) {
            try {
                request.writeHead();
            } catch (IllegalArgumentException | IllegalStateException alreadyWritten) {
                LOGGER.trace(alreadyWritten, "The stream of the request is open already");
            }
        }
    }
}
