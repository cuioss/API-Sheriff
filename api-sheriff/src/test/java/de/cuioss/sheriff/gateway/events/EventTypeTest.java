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
package de.cuioss.sheriff.gateway.events;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;


import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Pins {@link EventType}'s category, HTTP-status and WebSocket-close mappings.
 * <p>
 * Every constant is claimed by exactly one of five buckets — success / informational, boot-only
 * configuration, WebSocket-close, a failure rendered as another event, and the request-time error
 * contract. Bucket <em>membership</em> is DERIVED from {@link EventType}'s own accessors
 * ({@code hasHttpMapping}, {@code wsCloseCode}, {@code category}), not hand-listed: a guard that merely
 * detects an omission still lets the second registry drift first, whereas a derived set cannot drift at
 * all. The one exception is the rendered-as-another bucket, whose accessor combination equals a
 * configuration event's and which is therefore written out. A constant added to the enum lands in its
 * bucket automatically, and {@link ContractCoverage} asserts the five buckets remain a true partition
 * so a constant can never fall into none or two of them.
 * <p>
 * What stays literal is the thing that carries independent information: {@link #ERROR_CONTRACT}
 * states each mapped event's expected status and category as written-out values rather than
 * re-reading them from the enum under test, so the mapping assertions cannot pass vacuously. The
 * split is deliberate — derive the membership, state the mapping.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@DisplayName("EventType — category and HTTP-status mapping")
class EventTypeTest {

    /** Success / informational events: no category, no HTTP mapping, no WebSocket-close mapping. */
    private static final Set<EventType> SUCCESS_EVENTS =
            classify(eventType -> !eventType.hasHttpMapping()
                    && eventType.wsCloseCode() == 0
                    && eventType.category() == null);

    /**
     * Selects the constants matching {@code predicate}. Membership is DERIVED from {@link EventType}'s
     * own accessors rather than hand-listed, so a constant added to the enum lands in its bucket
     * automatically and cannot be silently omitted from the suite.
     */
    private static Set<EventType> classify(Predicate<EventType> predicate) {
        return EnumSet.allOf(EventType.class).stream()
                .filter(predicate)
                .collect(() -> EnumSet.noneOf(EventType.class), Set::add, Set::addAll);
    }

    /**
     * Request-time failures counted under their own name but rendered as another event's answer: a
     * category, so the error metric counts them, and no HTTP mapping of their own. Stated literally
     * rather than derived: the accessor combination is the same as a boot-only configuration event's, so
     * only the written-out set tells the two apart, and a new constant with that combination lands in the
     * configuration bucket, whose category assertion then fails until it is placed deliberately.
     */
    private static final Set<EventType> RENDERED_AS_ANOTHER_EVENTS =
            EnumSet.of(EventType.PRE_TRUST_INTERNAL_FAILURE);

    /** Boot-only configuration failures: a category, but never an HTTP response. */
    private static final Set<EventType> CONFIGURATION_EVENTS =
            classify(eventType -> !eventType.hasHttpMapping()
                    && eventType.wsCloseCode() == 0
                    && eventType.category() != null
                    && !RENDERED_AS_ANOTHER_EVENTS.contains(eventType));

    /**
     * Events that terminate an <em>established</em> WebSocket relay: no HTTP mapping (they occur
     * after the {@code 101} upgrade) but a non-zero close code.
     */
    private static final Set<EventType> WEBSOCKET_CLOSE_EVENTS =
            classify(eventType -> !eventType.hasHttpMapping() && eventType.wsCloseCode() > 0);

    /**
     * The request-time error contract: one row per event the edge renders as an HTTP status, with the
     * status and category the contract in {@code doc/architecture/observability-and-errors.adoc} promises.
     */
    private static final List<Arguments> ERROR_CONTRACT = List.of(
            arguments(EventType.SECURITY_FILTER_VIOLATION, 400, EventCategory.INPUT_VALIDATION),
            arguments(EventType.PATH_NOT_ALLOWED, 400, EventCategory.INPUT_VALIDATION),
            arguments(EventType.PARAMETER_LIMIT_EXCEEDED, 400, EventCategory.INPUT_VALIDATION),
            arguments(EventType.NO_ROUTE_MATCHED, 404, EventCategory.ROUTING),
            arguments(EventType.PASSTHROUGH_HOST_SMUGGLED, 404, EventCategory.ROUTING),
            arguments(EventType.METHOD_NOT_ALLOWED, 405, EventCategory.ROUTING),
            arguments(EventType.RESERVED_BODY_TOO_LARGE, 413, EventCategory.INPUT_VALIDATION),
            arguments(EventType.CONTENT_TOO_LARGE, 413, EventCategory.INPUT_VALIDATION),
            arguments(EventType.INBOUND_BODY_ABORTED, 400, EventCategory.INPUT_VALIDATION),
            arguments(EventType.REQUEST_BODY_TIMEOUT, 408, EventCategory.INPUT_VALIDATION),
            arguments(EventType.TOKEN_MISSING, 401, EventCategory.AUTHENTICATION),
            arguments(EventType.TOKEN_INVALID, 401, EventCategory.AUTHENTICATION),
            arguments(EventType.LOGOUT_TOKEN_INVALID, 400, EventCategory.AUTHENTICATION),
            arguments(EventType.SCOPE_MISSING, 403, EventCategory.AUTHORIZATION),
            arguments(EventType.CSRF_REJECTED, 403, EventCategory.AUTHORIZATION),
            arguments(EventType.UPSTREAM_STEP_UP_REQUIRED, 403, EventCategory.AUTHORIZATION),
            arguments(EventType.WEBSOCKET_ORIGIN_REJECTED, 403, EventCategory.AUTHORIZATION),
            arguments(EventType.UPSTREAM_ERROR, 502, EventCategory.UPSTREAM),
            arguments(EventType.UPSTREAM_CIRCUIT_OPEN, 503, EventCategory.UPSTREAM),
            arguments(EventType.UPSTREAM_POOL_SATURATED, 503, EventCategory.UPSTREAM),
            arguments(EventType.UPSTREAM_TIMEOUT, 504, EventCategory.UPSTREAM),
            arguments(EventType.SOURCE_BLOCKED, 429, EventCategory.RATE_LIMITING),
            arguments(EventType.PENDING_AUTHORIZATION_SATURATED, 503, EventCategory.RATE_LIMITING));

    static Stream<EventType> successEvents() {
        return SUCCESS_EVENTS.stream();
    }

    static Stream<EventType> configurationEvents() {
        return CONFIGURATION_EVENTS.stream();
    }

    static Stream<EventType> websocketCloseEvents() {
        return WEBSOCKET_CLOSE_EVENTS.stream();
    }

    static Stream<Arguments> errorContract() {
        return ERROR_CONTRACT.stream();
    }

    private static Set<EventType> errorContractKeys() {
        return ERROR_CONTRACT.stream()
                .map(row -> (EventType) row.get()[0])
                .collect(() -> EnumSet.noneOf(EventType.class), Set::add, Set::addAll);
    }

    @Nested
    @DisplayName("Success / informational events")
    class SuccessEvents {

        @ParameterizedTest
        @MethodSource("de.cuioss.sheriff.gateway.events.EventTypeTest#successEvents")
        @DisplayName("Should carry no category and no HTTP mapping")
        void shouldCarryNoCategoryAndNoHttpMapping(EventType eventType) {
            assertAll("success event " + eventType,
                    () -> assertNull(eventType.category(), "Success events carry a null category"),
                    () -> assertFalse(eventType.isFailure(), "Success events are not failures"),
                    () -> assertEquals(0, eventType.httpStatus(), "Success events have no HTTP status"),
                    () -> assertFalse(eventType.hasHttpMapping(), "Success events have no HTTP mapping"),
                    () -> assertEquals(0, eventType.wsCloseCode(), "Success events have no WebSocket-close mapping"));
        }
    }

    @Nested
    @DisplayName("Boot-only configuration events")
    class ConfigurationEvents {

        @ParameterizedTest
        @MethodSource("de.cuioss.sheriff.gateway.events.EventTypeTest#configurationEvents")
        @DisplayName("Should be failures in the CONFIGURATION category with no HTTP mapping")
        void shouldBeConfigurationFailuresWithoutHttpMapping(EventType eventType) {
            assertAll("configuration event " + eventType,
                    () -> assertEquals(EventCategory.CONFIGURATION, eventType.category(),
                            "Configuration events carry the CONFIGURATION category"),
                    () -> assertTrue(eventType.isFailure(), "Configuration events are failures"),
                    () -> assertEquals(0, eventType.httpStatus(), "Configuration events never surface as HTTP"),
                    () -> assertFalse(eventType.hasHttpMapping(), "Configuration events have no HTTP mapping"));
        }
    }

    @Nested
    @DisplayName("Request-time failure events (error contract)")
    class FailureEvents {

        @ParameterizedTest(name = "{0} -> {1} ({2})")
        @MethodSource("de.cuioss.sheriff.gateway.events.EventTypeTest#errorContract")
        @DisplayName("Should map each error-contract row to its status and category")
        void shouldMapEachErrorContractRow(EventType eventType, int expectedStatus, EventCategory expectedCategory) {
            assertAll("failure event " + eventType,
                    () -> assertEquals(expectedCategory, eventType.category(), "Category must match the contract"),
                    () -> assertEquals(expectedStatus, eventType.httpStatus(), "Status must match the contract"),
                    () -> assertTrue(eventType.isFailure(), "Request-time rejections are failures"),
                    () -> assertTrue(eventType.hasHttpMapping(), "Request-time rejections map to a status"));
        }
    }

    @Nested
    @DisplayName("Established-relay WebSocket-close events")
    class WebSocketCloseEvents {

        @ParameterizedTest
        @MethodSource("de.cuioss.sheriff.gateway.events.EventTypeTest#websocketCloseEvents")
        @DisplayName("Should carry a close code and no HTTP mapping")
        void shouldCarryCloseCodeWithoutHttpMapping(EventType eventType) {
            assertAll("websocket-close event " + eventType,
                    () -> assertNull(eventType.category(),
                            "A reclaimed relay is not a request-time rejection, so it carries no category"),
                    () -> assertFalse(eventType.isFailure(), "WebSocket-close events are not failures"),
                    () -> assertEquals(0, eventType.httpStatus(),
                            "The close happens after the 101 upgrade, so there is no HTTP status to render"),
                    () -> assertFalse(eventType.hasHttpMapping(), "WebSocket-close events have no HTTP mapping"),
                    () -> assertTrue(eventType.wsCloseCode() > 0, "WebSocket-close events carry a close code"));
        }

        @Test
        @DisplayName("Should close an idle relay with 1001 Going Away")
        void shouldCloseIdleRelayWithGoingAway() {
            // The literal close code, stated independently of the enum: the parameterized test above
            // derives its membership from wsCloseCode(), so it cannot also be what pins the value.
            assertEquals(1001, EventType.WEBSOCKET_IDLE_TIMEOUT.wsCloseCode(),
                    "An idle relay is closed with 1001 Going Away");
        }
    }

    @Nested
    @DisplayName("Contract coverage (drift guards)")
    class ContractCoverage {

        @Test
        @DisplayName("Should cover exactly the HTTP-mapped constants in the error-contract table")
        void shouldCoverExactlyTheHttpMappedConstants() {
            Set<EventType> mapped = EnumSet.allOf(EventType.class).stream()
                    .filter(EventType::hasHttpMapping)
                    .collect(() -> EnumSet.noneOf(EventType.class), Set::add, Set::addAll);

            assertEquals(mapped, errorContractKeys(),
                    "Every EventType with hasHttpMapping() must have an error-contract row, and no row may"
                            + " name an unmapped constant — add the row in the same change as the constant");
        }

        @Test
        @DisplayName("Should claim every EventType constant in exactly one bucket")
        void shouldClaimEveryConstantExactlyOnce() {
            List<EventType> claimed = Stream
                    .of(SUCCESS_EVENTS, CONFIGURATION_EVENTS, WEBSOCKET_CLOSE_EVENTS, RENDERED_AS_ANOTHER_EVENTS,
                            errorContractKeys())
                    .flatMap(Collection::stream)
                    .toList();

            // The three membership sets are derived from the enum, so this is not guarding against a
            // forgotten list entry — it guards the PREDICATES. A constant whose accessor combination
            // no shape covers (or that two shapes both claim) means the four predicates have stopped
            // being a partition, and the buckets would silently disagree about who owns it.
            assertAll("bucket partition",
                    () -> assertEquals(EnumSet.allOf(EventType.class), EnumSet.copyOf(claimed),
                            "Every EventType constant must be claimed by one of the five buckets —"
                                    + " an unclaimed constant means the predicates no longer cover the enum"),
                    () -> assertEquals(claimed.size(), EnumSet.copyOf(claimed).size(),
                            "No EventType constant may be claimed by more than one bucket predicate"));
        }
    }

    @Test
    @DisplayName("Should derive the RFC 9457 problem type from the category slug")
    void shouldDeriveProblemTypeFromCategorySlug() {
        assertAll("problem type",
                () -> assertEquals("urn:api-sheriff:problem:input-validation",
                        EventCategory.INPUT_VALIDATION.problemType()),
                () -> assertEquals("urn:api-sheriff:problem:upstream",
                        EventCategory.UPSTREAM.problemType()),
                () -> assertEquals("Input Validation", EventCategory.INPUT_VALIDATION.title()),
                () -> assertEquals("urn:api-sheriff:problem:routing", EventCategory.ROUTING.problemType()),
                () -> assertEquals("Routing", EventCategory.ROUTING.title()),
                () -> assertEquals("urn:api-sheriff:problem:rate-limiting", EventCategory.RATE_LIMITING.problemType()),
                () -> assertEquals("Rate Limiting", EventCategory.RATE_LIMITING.title()));
    }

    @Test
    @DisplayName("Should count a pre-trust internal failure as a routing failure with no status of its own")
    void shouldMapThePreTrustInternalFailure() {
        EventType failure = EventType.PRE_TRUST_INTERNAL_FAILURE;

        assertAll("pre-trust internal failure",
                () -> assertEquals(EventCategory.ROUTING, failure.category(),
                        "categorized as the unrouted answer it is rendered as, so the error metric counts it"),
                () -> assertTrue(failure.isFailure(), "an internal failure is a failure"),
                () -> assertFalse(failure.hasHttpMapping(),
                        "it is never rendered as itself: the caller is answered NO_ROUTE_MATCHED"),
                () -> assertEquals(0, failure.httpStatus(), "no HTTP status of its own"),
                () -> assertEquals(0, failure.wsCloseCode(), "no WebSocket-close mapping"));
    }

    @Test
    @DisplayName("Should keep a source trip informational and a blocked source a 429 rate-limiting failure")
    void shouldMapTheTwoSourceDetectionEvents() {
        // Stated literally: the bucket predicates derive membership from the accessors under test, so
        // they cannot by themselves pin which bucket these two constants belong in.
        assertAll("per-source detection events",
                () -> assertNull(EventType.SOURCE_TRIPPED.category(), "A trip describes a source, not a request"),
                () -> assertFalse(EventType.SOURCE_TRIPPED.isFailure(), "A trip is not a request failure"),
                () -> assertFalse(EventType.SOURCE_TRIPPED.hasHttpMapping(), "A trip is never rendered"),
                () -> assertEquals(EventCategory.RATE_LIMITING, EventType.SOURCE_BLOCKED.category(),
                        "A blocked source is a rate-limiting failure"),
                () -> assertTrue(EventType.SOURCE_BLOCKED.isFailure(), "A blocked source is a failure"),
                () -> assertEquals(429, EventType.SOURCE_BLOCKED.httpStatus(), "A blocked source is answered 429"));
    }

    @Test
    @DisplayName("Should map a saturated pending-authorization store to a 503 rate-limiting failure")
    void shouldMapThePendingStoreSaturation() {
        // Stated literally beside the error-contract row: it pins the problem type the edge renders for the
        // refusal, which the row's category alone does not name.
        EventType saturated = EventType.PENDING_AUTHORIZATION_SATURATED;

        assertAll("saturated pending store",
                () -> assertEquals(EventCategory.RATE_LIMITING, saturated.category(),
                        "a capacity refusal, counted under rate limiting"),
                () -> assertTrue(saturated.isFailure(), "a refused login start is a failure"),
                () -> assertTrue(saturated.hasHttpMapping(), "it is rendered as itself"),
                () -> assertEquals(503, saturated.httpStatus(), "answered 503, the store is temporarily full"),
                () -> assertEquals(0, saturated.wsCloseCode(), "no WebSocket-close mapping"),
                () -> assertEquals("urn:api-sheriff:problem:rate-limiting", saturated.category().problemType()));
    }
}
