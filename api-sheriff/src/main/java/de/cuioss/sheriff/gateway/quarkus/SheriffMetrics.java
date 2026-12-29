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
package de.cuioss.sheriff.gateway.quarkus;

import java.time.Duration;
import java.util.Locale;
import java.util.Objects;


import de.cuioss.http.security.core.UrlSecurityFailureType;
import de.cuioss.http.security.monitoring.SecurityEventCounter;
import de.cuioss.sheriff.gateway.auth.AuthBranch;
import de.cuioss.sheriff.gateway.config.model.HttpMethod;
import de.cuioss.sheriff.gateway.detection.SourceLedger;
import de.cuioss.sheriff.gateway.events.EventCategory;
import de.cuioss.sheriff.gateway.events.EventType;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jspecify.annotations.Nullable;

/**
 * The framework-bound metrics adapter that surfaces the gateway's request,
 * error, security, and upstream signals as Micrometer meters on the management port, exposed
 * as Prometheus data via {@code quarkus-micrometer-registry-prometheus}.
 * <p>
 * The meter names are the fixed contract named in
 * {@code doc/architecture/observability-and-errors.adoc} § Metrics:
 * <ul>
 *   <li>{@value #REQUESTS_TOTAL}{@code {route,method,status_family}} — the "paths" view;</li>
 *   <li>{@value #REQUEST_DURATION_SECONDS}{@code {route}} — per-route latency distribution;</li>
 *   <li>{@value #ERRORS_TOTAL}{@code {route,category,event}} — the "errors" view, keyed by
 *       {@link EventCategory} and the {@link EventType} name;</li>
 *   <li>{@value #INBOUND_BODY_ABORTS_TOTAL}{@code {route,disposition}} — the
 *       {@link EventType#INBOUND_BODY_ABORTED} ends, split by why the request body did not arrive whole:
 *       a body stream that failed, a client that left, or an idle gRPC client
 *       ({@link InboundBodyAbortDisposition});</li>
 *   <li>{@value #SECURITY_EVENTS_TOTAL}{@code {failure_type}} — the {@code cui-http}
 *       security-filter counts;</li>
 *   <li>{@value #UPSTREAM_DURATION_SECONDS}{@code {route}} — downstream-call time, separated
 *       from gateway overhead;</li>
 *   <li>{@value #SESSION_EVENTS_TOTAL}{@code {event}} — BFF events keyed by {@link EventType} name. Its
 *       one recorder is the pending-authorization store, which counts every eviction of a source's own
 *       oldest pending login as {@link EventType#PENDING_AUTHORIZATION_OWN_OLDEST_EVICTED} (ADR-0085);
 *       the session lifecycle (create, destroy, refresh, logout) is not recorded on it, and a CSRF
 *       rejection is counted on {@value #ERRORS_TOTAL};</li>
 *   <li>{@value #AUTH_BRANCH_TOTAL}{@code {route,branch}} — the authentication branch a
 *       {@code session_fallback} route selected per request, keyed by the {@link AuthBranch}
 *       label ({@code bearer} or {@code session});</li>
 *   <li>{@value #SOURCE_TRIPS_TOTAL}{@code {action}} — the per-source enumeration-detection trips,
 *       keyed by the action taken ({@code block}, {@code delay} or {@code observe}) — the configured
 *       one, except {@code observe} for the {@code unknown} source, which is never acted on;</li>
 *   <li>{@value #SOURCE_UNTRACKED_TOTAL} — the recon events the detection substrate could not count
 *       because its ledger was at the bound on tracked sources (cardinality overflow);</li>
 *   <li>{@value #THREAT_ALERTS_TOTAL} — the per-source threat-classification ALERTs, one per
 *       threat-ledger trip;</li>
 *   <li>{@value #THREAT_UNTRACKED_TOTAL} — the rejections the threat classification could not score
 *       because its ledger was at the bound on tracked sources (cardinality overflow);</li>
 *   <li>{@value #UNIFORM_NOT_FOUND_OVERRUNS_TOTAL} — the uniform {@code 404} answers whose processing
 *       ran past the first step of the response-timing floor and were released on a later step;</li>
 *   <li>{@value #FRONT_CONNECTIONS_REFUSED_TOTAL}{@code {reason}} — the connections the accept-time
 *       SNI front refused, keyed by the bound that was full, one of exactly three values:
 *       {@value #REFUSAL_REASON_CAP} for the undecided-connection cap, {@value #REFUSAL_REASON_SOURCE_SHARE}
 *       for a source's share of it, {@value #REFUSAL_REASON_DIAL_BUDGET} for a passthrough target's
 *       dial budget.</li>
 * </ul>
 * A request refused because its source is blocked is recorded on {@value #ERRORS_TOTAL} under
 * {@link EventType#SOURCE_BLOCKED}, like every other categorized rejection, with the
 * {@value #NO_ROUTE} route label — it is refused before route selection. It is counted on
 * {@value #REQUESTS_TOTAL} as well, and so is a request refused at admission, both under the
 * {@value #NO_ROUTE} route: {@value #REQUESTS_TOTAL} holds every request the edge answered with an
 * HTTP response. An established WebSocket relay is the one exception: the upgrade takes the connection
 * over, the HTTP response never ends, and the relay is not counted on this series.
 * Route cardinality is bounded (route id is a config-fixed label; unmatched requests share the
 * fixed {@value #NO_ROUTE} value) and every other label draws from a fixed set — the
 * {@code method} label of {@value #REQUESTS_TOTAL} is an {@link HttpMethod} enum name or the single
 * {@value #METHOD_OTHER} placeholder for a method the gateway does not parse, its
 * {@code status_family} label is one of the five families {@code 1xx} .. {@code 5xx} or the single
 * {@value #STATUS_FAMILY_OTHER} placeholder for a status outside {@code 100..599}, the
 * {@code branch} label of {@value #AUTH_BRANCH_TOTAL} has exactly two values, the {@code action}
 * label of {@value #SOURCE_TRIPS_TOTAL} has exactly three, the source address a trip concerns is never
 * a label, the {@code reason} label of {@value #FRONT_CONNECTIONS_REFUSED_TOTAL} has exactly three values
 * ({@value #REFUSAL_REASON_CAP}, {@value #REFUSAL_REASON_SOURCE_SHARE} and {@value #REFUSAL_REASON_DIAL_BUDGET})
 * fixed by its three record methods {@link #recordFrontConnectionRefusedAtCap()},
 * {@link #recordFrontConnectionRefusedAtSourceShare()} and {@link #recordFrontConnectionRefusedAtDialBudget()},
 * the {@code disposition} label of {@value #INBOUND_BODY_ABORTS_TOTAL} has
 * exactly three values fixed by the {@link InboundBodyAbortDisposition} parameter type of its record method,
 * and the {@code event}
 * label of {@value #ERRORS_TOTAL} is fixed at the {@link EventType} enum and never carries
 * request-derived input — so every meter is safe to keep always on. Each record call
 * resolves its meter through the {@link MeterRegistry}, which caches meters by name and tag set,
 * so the recorder holds no per-meter state and is thread-safe by delegation.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@ApplicationScoped
public class SheriffMetrics {

    /** Counter of requests per route, method, and status family — the "paths" view. */
    public static final String REQUESTS_TOTAL = "sheriff_requests_total";
    /** Per-route request latency distribution (timer). */
    public static final String REQUEST_DURATION_SECONDS = "sheriff_request_duration_seconds";
    /**
     * Counter of rejected / failed requests keyed by route, {@link EventCategory} slug and the
     * {@link EventType} name ({@code event} label).
     */
    public static final String ERRORS_TOTAL = "sheriff_errors_total";
    /**
     * Counter of {@link EventType#INBOUND_BODY_ABORTED} ends keyed by route and the
     * {@link InboundBodyAbortDisposition} label ({@code disposition} label {@code body-stream-failed},
     * {@code client-left} or {@code client-idle}). Every such end is also counted on {@link #ERRORS_TOTAL}
     * under its one {@code event} label; this counter is what tells the three apart. The {@code client-idle}
     * series also counts a gRPC request stream still open at its pre-response deadline, which
     * {@link #ERRORS_TOTAL} counts under {@link EventType#REQUEST_BODY_TIMEOUT}.
     */
    public static final String INBOUND_BODY_ABORTS_TOTAL = "sheriff_inbound_body_aborts_total";
    /** The {@code cui-http} security-filter counts, per failure type. */
    public static final String SECURITY_EVENTS_TOTAL = "sheriff_security_events_total";
    /** Per-route downstream-call time (timer). */
    public static final String UPSTREAM_DURATION_SECONDS = "sheriff_upstream_duration_seconds";
    /**
     * Counter of BFF events keyed by {@link EventType} name. Its one recorder is the pending-authorization
     * store's own-oldest eviction ({@link EventType#PENDING_AUTHORIZATION_OWN_OLDEST_EVICTED}).
     */
    public static final String SESSION_EVENTS_TOTAL = "sheriff_session_events_total";
    /**
     * Counter of authentication-branch selections on {@code session_fallback} routes, keyed by route
     * and {@link AuthBranch} label ({@code bearer} / {@code session}).
     */
    public static final String AUTH_BRANCH_TOTAL = "sheriff_auth_branch_total";
    /**
     * Counter of per-source enumeration-detection trips, keyed by the action taken
     * ({@code block} / {@code delay} / {@code observe}): the configured one, except {@code observe} for
     * the {@code unknown} source, which is never acted on.
     */
    public static final String SOURCE_TRIPS_TOTAL = "sheriff_source_trips_total";
    /**
     * Counter of recon events the detection substrate left uncounted because its ledger was at the
     * bound on tracked sources — the cardinality overflow.
     */
    public static final String SOURCE_UNTRACKED_TOTAL = "sheriff_source_untracked_total";
    /**
     * Counter of per-source threat-classification ALERTs — one per threat-ledger trip, so at most one
     * per source and episode.
     */
    public static final String THREAT_ALERTS_TOTAL = "sheriff_threat_alerts_total";
    /**
     * Counter of rejections the threat classification left unscored because its ledger was at the
     * bound on tracked sources — the cardinality overflow.
     */
    public static final String THREAT_UNTRACKED_TOTAL = "sheriff_threat_untracked_total";
    /**
     * Counter of uniform {@code 404} answers released after the first step of the response-timing
     * floor — an answer whose processing ran past the floor. A non-zero value means some path answered
     * as the unrouted {@code 404} took longer than the floor, so its answer left on a later step than an
     * absent address's.
     */
    public static final String UNIFORM_NOT_FOUND_OVERRUNS_TOTAL = "sheriff_uniform_not_found_overruns_total";
    /**
     * Counter of connections the accept-time SNI front refused — closed at accept, without reading from
     * them, or at the route decision of a passthrough match, without dialling its backend — keyed by the
     * bound that was full. The {@code reason} label has exactly three values:
     * {@value #REFUSAL_REASON_CAP}, {@value #REFUSAL_REASON_SOURCE_SHARE} and
     * {@value #REFUSAL_REASON_DIAL_BUDGET}.
     */
    public static final String FRONT_CONNECTIONS_REFUSED_TOTAL = "sheriff_front_connections_refused_total";

    /**
     * The {@code reason} label value of {@link #FRONT_CONNECTIONS_REFUSED_TOTAL} for a connection
     * refused because the front's undecided-connection cap was full.
     */
    public static final String REFUSAL_REASON_CAP = "cap";

    /**
     * The {@code reason} label value of {@link #FRONT_CONNECTIONS_REFUSED_TOTAL} for a connection
     * refused because its source already held its full share of the undecided-connection cap.
     */
    public static final String REFUSAL_REASON_SOURCE_SHARE = "source_share";

    /**
     * The {@code reason} label value of {@link #FRONT_CONNECTIONS_REFUSED_TOTAL} for a connection
     * refused at its route decision because its passthrough target already had its full dial budget in
     * flight.
     */
    public static final String REFUSAL_REASON_DIAL_BUDGET = "dial_budget";

    /** The bounded label value shared by requests that matched no route. */
    public static final String NO_ROUTE = "<no-route>";

    /**
     * The bounded {@code method} label value of {@link #REQUESTS_TOTAL} shared by every request whose
     * method is not an {@link HttpMethod} — the method token itself never becomes a label value.
     */
    public static final String METHOD_OTHER = "OTHER";

    /**
     * The bounded {@code status_family} label value of {@link #REQUESTS_TOTAL} shared by every status
     * code outside {@code 100..599} — such a status never becomes a label value of its own. Lower-case
     * to match the {@code 1xx} .. {@code 5xx} vocabulary of the label.
     */
    public static final String STATUS_FAMILY_OTHER = "other";

    private static final int MIN_STATUS_CODE = 100;
    private static final int MAX_STATUS_CODE = 599;

    private static final String TAG_ROUTE = "route";
    private static final String TAG_METHOD = "method";
    private static final String TAG_STATUS_FAMILY = "status_family";
    private static final String TAG_CATEGORY = "category";
    private static final String TAG_FAILURE_TYPE = "failure_type";
    private static final String TAG_EVENT = "event";
    private static final String TAG_BRANCH = "branch";
    private static final String TAG_ACTION = "action";
    private static final String TAG_REASON = "reason";
    private static final String TAG_DISPOSITION = "disposition";

    /**
     * Why an {@link EventType#INBOUND_BODY_ABORTED} request body did not arrive whole — the closed value set
     * of the {@code disposition} label of {@link #INBOUND_BODY_ABORTS_TOTAL}, and the fixed disposition the
     * aborted-body log record carries. None of the three describes anything the client sent.
     * <p>
     * Thread-safe: an immutable enum.
     *
     * @since 1.0
     */
    public enum InboundBodyAbortDisposition {

        /** The request body stream failed after dispatch began, such as a client disconnecting mid-upload. */
        BODY_STREAM_FAILED("body-stream-failed"),

        /** The client left before its proxied request was answered, with or without a body. */
        CLIENT_LEFT("client-left"),

        /**
         * A gRPC client held its request stream open without sending its next complete request message within
         * the message bound, or still held it open at the pre-response deadline — the client was idle, not
         * gone. The second end is a {@link EventType#REQUEST_BODY_TIMEOUT} on {@link #ERRORS_TOTAL}, not an
         * {@link EventType#INBOUND_BODY_ABORTED}; it is counted here as well so every idle-client end is
         * countable on one series.
         */
        CLIENT_IDLE("client-idle");

        private final String label;

        InboundBodyAbortDisposition(String label) {
            this.label = label;
        }

        /**
         * @return the fixed, lower-case label value of this disposition
         */
        public String label() {
            return label;
        }
    }

    private final MeterRegistry registry;

    /**
     * @param registry the Micrometer registry the meters are registered against
     */
    @Inject
    public SheriffMetrics(MeterRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    /**
     * Counts one completed request against {@link #REQUESTS_TOTAL}.
     * <p>
     * The {@code method} label is bounded here, not by the caller: it is the {@link HttpMethod#name()
     * enum name} of a parsed method, or {@value #METHOD_OTHER} when the request carried a method the
     * gateway does not parse ({@code null}). The parameter type admits no method token, so no
     * request-derived string can reach the label and its value set is exactly the {@link HttpMethod}
     * constants plus {@value #METHOD_OTHER}.
     *
     * @param route        the config-fixed route id, or {@link #NO_ROUTE} when unmatched
     * @param method       the parsed request method, or {@code null} when the request carried a
     *                     method the gateway does not parse
     * @param statusFamily the response status family as classified by {@link #statusFamily(int)}
     *                     ({@code 1xx} .. {@code 5xx}, or {@value #STATUS_FAMILY_OTHER})
     */
    public void recordRequest(String route, @Nullable HttpMethod method, String statusFamily) {
        String methodLabel = method != null ? method.name() : METHOD_OTHER;
        registry.counter(REQUESTS_TOTAL,
                TAG_ROUTE, route, TAG_METHOD, methodLabel, TAG_STATUS_FAMILY, statusFamily).increment();
    }

    /**
     * Records the total time spent handling a request against {@link #REQUEST_DURATION_SECONDS}.
     *
     * @param route    the config-fixed route id, or {@link #NO_ROUTE} when unmatched
     * @param duration the elapsed request time
     */
    public void recordRequestDuration(String route, Duration duration) {
        registry.timer(REQUEST_DURATION_SECONDS, TAG_ROUTE, route).record(duration);
    }

    /**
     * Counts one rejected / failed request against {@link #ERRORS_TOTAL}, tagged with the route, the
     * event's {@link EventCategory#slug() category slug} and the {@link EventType} name as the
     * {@code event} label.
     * <p>
     * The edge records at four sites: the pipeline's rendered {@code GatewayException} failure, the
     * pre-trust internal failure, the over-ceiling reserved-path body rejection and the source block.
     * Four directly-rendered rejections are
     * <em>not</em> counted here: a request method the gateway cannot parse ({@code 405}), a reserved
     * path carved out on a gateway without an active session runtime ({@code 404}), the withheld
     * client-JWKS path ({@code 404}), and a request refused at admission ({@code 503}), by the full
     * admission cap or by the shutdown drain. The first three surface only through the {@code 4xx}
     * bucket of {@link #REQUESTS_TOTAL}; the admission refusal through its {@code 5xx} bucket under the
     * {@value #NO_ROUTE} route, and through {@code WARN ApiSheriff-156}.
     *
     * @param route     the config-fixed route id, or {@link #NO_ROUTE} when unmatched
     * @param eventType the failure event; must carry a category
     * @throws IllegalArgumentException if {@code eventType} carries no category — a success /
     *                                  informational event is not an error
     */
    public void recordError(String route, EventType eventType) {
        Objects.requireNonNull(route, TAG_ROUTE);
        Objects.requireNonNull(eventType, "eventType");
        EventCategory category = eventType.category();
        if (category == null) {
            throw new IllegalArgumentException("sheriff_errors_total accepts only event types that carry a category");
        }
        registry.counter(ERRORS_TOTAL,
                TAG_ROUTE, route, TAG_CATEGORY, category.slug(), TAG_EVENT, eventType.name()).increment();
    }

    /**
     * Counts one {@link EventType#INBOUND_BODY_ABORTED} end against {@link #INBOUND_BODY_ABORTS_TOTAL},
     * tagged with the route id and the disposition's {@link InboundBodyAbortDisposition#label() label}. The
     * parameter type admits no other value, so the {@code disposition} label's value set is exactly
     * {@code body-stream-failed}, {@code client-left} and {@code client-idle}. The same end is counted on
     * {@link #ERRORS_TOTAL} by {@link #recordError}; this counter does not replace that one.
     *
     * @param route       the config-fixed route id, or {@link #NO_ROUTE} when unmatched
     * @param disposition why the request body did not arrive whole
     */
    public void recordInboundBodyAbort(String route, InboundBodyAbortDisposition disposition) {
        Objects.requireNonNull(route, TAG_ROUTE);
        Objects.requireNonNull(disposition, TAG_DISPOSITION);
        registry.counter(INBOUND_BODY_ABORTS_TOTAL, TAG_ROUTE, route, TAG_DISPOSITION, disposition.label())
                .increment();
    }

    /**
     * Counts one BFF event against {@link #SESSION_EVENTS_TOTAL}, keyed by the {@link EventType} name.
     * Its one caller is the pending-authorization store's event counter, which {@code BffRuntimeProducer}
     * binds here, so the series counts every eviction of a source's own oldest pending login
     * ({@link EventType#PENDING_AUTHORIZATION_OWN_OLDEST_EVICTED}, ADR-0085). The session lifecycle —
     * create, destroy, refresh, logout — is not recorded here. The {@code event} label cardinality is
     * fixed at the {@link EventType} enum (never operator-controlled input), so the meter is safe to keep
     * always on. The store calls it under its own monitor, which this method allows: it only increments
     * a meter the registry caches.
     *
     * @param eventType the BFF event to count (e.g.
     *                  {@link EventType#PENDING_AUTHORIZATION_OWN_OLDEST_EVICTED})
     */
    public void recordSessionEvent(EventType eventType) {
        Objects.requireNonNull(eventType, "eventType");
        registry.counter(SESSION_EVENTS_TOTAL, TAG_EVENT, eventType.name()).increment();
    }

    /**
     * Counts one authentication-branch selection on a {@code session_fallback} route against
     * {@link #AUTH_BRANCH_TOTAL}, tagged with the route id and the branch's lower-case
     * {@link AuthBranch#label() label}. Only the two branches a {@code session_fallback} route can
     * select are accepted, so the {@code branch} label never carries a value outside
     * {@code bearer} / {@code session}.
     *
     * @param route  the config-fixed route id of the {@code session_fallback} route
     * @param branch the selected branch, {@link AuthBranch#BEARER} or {@link AuthBranch#SESSION}
     * @throws IllegalArgumentException if {@code branch} is {@link AuthBranch#NONE}, which a
     *                                  {@code session_fallback} route never selects
     */
    public void recordAuthBranch(String route, AuthBranch branch) {
        Objects.requireNonNull(route, TAG_ROUTE);
        Objects.requireNonNull(branch, TAG_BRANCH);
        if (branch == AuthBranch.NONE) {
            throw new IllegalArgumentException("sheriff_auth_branch_total accepts only the bearer and session branches");
        }
        registry.counter(AUTH_BRANCH_TOTAL, TAG_ROUTE, route, TAG_BRANCH, branch.label()).increment();
    }

    /**
     * Counts one per-source enumeration-detection trip against {@link #SOURCE_TRIPS_TOTAL}, tagged with
     * the action the tripping ledger was configured with. The {@code action} label is the lower-case
     * name of a {@link SourceLedger.Action} constant, so its value set is exactly {@code block},
     * {@code delay} and {@code observe}; the source the trip concerns is never a label.
     *
     * @param action the action the ledger was configured with when the source tripped
     */
    public void recordSourceTrip(SourceLedger.Action action) {
        Objects.requireNonNull(action, TAG_ACTION);
        registry.counter(SOURCE_TRIPS_TOTAL, TAG_ACTION, action.name().toLowerCase(Locale.ROOT)).increment();
    }

    /**
     * Counts one recon event the detection substrate could not count against
     * {@link #SOURCE_UNTRACKED_TOTAL}: its ledger was at the bound on tracked sources and could not
     * make room, so the source was left untracked. The meter carries no label.
     */
    public void recordSourceUntracked() {
        registry.counter(SOURCE_UNTRACKED_TOTAL).increment();
    }

    /**
     * Counts one threat-classification ALERT against {@link #THREAT_ALERTS_TOTAL}: a source's threat
     * ledger reached its threshold. The meter carries no label; the source the ALERT concerns is never a
     * label value.
     */
    public void recordThreatAlert() {
        registry.counter(THREAT_ALERTS_TOTAL).increment();
    }

    /**
     * Counts one rejection the threat classification could not score against
     * {@link #THREAT_UNTRACKED_TOTAL}: its ledger was at the bound on tracked sources and could not make
     * room, so the source was left untracked. The meter carries no label.
     */
    public void recordThreatUntracked() {
        registry.counter(THREAT_UNTRACKED_TOTAL).increment();
    }

    /**
     * Counts one uniform {@code 404} answer released after the first step of the response-timing floor
     * against {@link #UNIFORM_NOT_FOUND_OVERRUNS_TOTAL}. The meter carries no label: neither the route
     * nor the path an overrun concerns ever becomes a label value.
     */
    public void recordUniformNotFoundOverrun() {
        registry.counter(UNIFORM_NOT_FOUND_OVERRUNS_TOTAL).increment();
    }

    /**
     * Counts one connection the accept-time SNI front refused because its undecided-connection cap was
     * full against {@link #FRONT_CONNECTIONS_REFUSED_TOTAL}, with the {@code reason} label
     * {@value #REFUSAL_REASON_CAP}. The peer address is never a label value.
     */
    public void recordFrontConnectionRefusedAtCap() {
        registry.counter(FRONT_CONNECTIONS_REFUSED_TOTAL, TAG_REASON, REFUSAL_REASON_CAP).increment();
    }

    /**
     * Counts one connection the accept-time SNI front refused because its source already held its full
     * share of the undecided-connection cap against {@link #FRONT_CONNECTIONS_REFUSED_TOTAL}, with the
     * {@code reason} label {@value #REFUSAL_REASON_SOURCE_SHARE}. The source address is never a label
     * value.
     */
    public void recordFrontConnectionRefusedAtSourceShare() {
        registry.counter(FRONT_CONNECTIONS_REFUSED_TOTAL, TAG_REASON, REFUSAL_REASON_SOURCE_SHARE).increment();
    }

    /**
     * Counts one connection the accept-time SNI front refused at its route decision because its
     * passthrough target already had its full dial budget in flight against
     * {@link #FRONT_CONNECTIONS_REFUSED_TOTAL}, with the {@code reason} label
     * {@value #REFUSAL_REASON_DIAL_BUDGET}. Neither the target nor the peer address is a label value.
     */
    public void recordFrontConnectionRefusedAtDialBudget() {
        registry.counter(FRONT_CONNECTIONS_REFUSED_TOTAL, TAG_REASON, REFUSAL_REASON_DIAL_BUDGET).increment();
    }

    /**
     * Binds the boot-shared {@code cui-http} {@link SecurityEventCounter} to the registry, exposing its
     * per-{@link UrlSecurityFailureType} violation counts as the {@link #SECURITY_EVENTS_TOTAL} meter.
     * One {@link FunctionCounter} is registered per failure type, so the {@code failure_type} label
     * cardinality is fixed at the {@link UrlSecurityFailureType} enum (never operator-controlled input),
     * keeping the meter safe to keep always on. Each function counter reads the live
     * {@link SecurityEventCounter#getCount(UrlSecurityFailureType) count} the security-filter stages
     * accumulate on the hot path, so a security-relevant rejection moves the meter on the next scrape
     * without any per-request recording call.
     * <p>
     * Called once at boot with the single {@link SecurityEventCounter} instance shared across the
     * baseline / thorough security-filter stages and the forwarded-header resolver, so the meter
     * reflects every {@code cui-http} violation the gateway counts, not only those observed at the edge.
     *
     * @param securityEventCounter the boot-shared cui-http security event counter (never a local instance)
     */
    public void bindSecurityEventCounter(SecurityEventCounter securityEventCounter) {
        Objects.requireNonNull(securityEventCounter, "securityEventCounter");
        for (UrlSecurityFailureType failureType : UrlSecurityFailureType.values()) {
            FunctionCounter.builder(SECURITY_EVENTS_TOTAL, securityEventCounter,
                    counter -> counter.getCount(failureType))
                    .tag(TAG_FAILURE_TYPE, failureType.name())
                    .register(registry);
        }
    }

    /**
     * Records the time spent in the downstream call against {@link #UPSTREAM_DURATION_SECONDS}.
     *
     * @param route    the config-fixed route id
     * @param duration the elapsed upstream-call time
     */
    public void recordUpstreamDuration(String route, Duration duration) {
        registry.timer(UPSTREAM_DURATION_SECONDS, TAG_ROUTE, route).record(duration);
    }

    /**
     * Classifies an HTTP status code into its bounded {@code status_family} label for the
     * {@link #REQUESTS_TOTAL} counter, keeping the {@code status_family} label cardinality fixed
     * regardless of the concrete status.
     * <p>
     * A status in {@code 100..599} maps to its leading-digit family ({@code 1xx} / {@code 2xx} /
     * {@code 3xx} / {@code 4xx} / {@code 5xx}); every other value maps to the single
     * {@value #STATUS_FAMILY_OTHER} placeholder, so the label's value set is exactly those five
     * families plus the placeholder whatever integer the caller passes.
     *
     * @param statusCode the response HTTP status code (e.g. {@code 200}, {@code 404})
     * @return the leading-digit status family (e.g. {@code "2xx"}, {@code "4xx"}), or
     *         {@value #STATUS_FAMILY_OTHER} for a status outside {@code 100..599}
     */
    public static String statusFamily(int statusCode) {
        if (statusCode < MIN_STATUS_CODE || statusCode > MAX_STATUS_CODE) {
            return STATUS_FAMILY_OTHER;
        }
        return (statusCode / 100) + "xx";
    }
}
