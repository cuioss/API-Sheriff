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
package de.cuioss.sheriff.gateway.bff.challenge;

import java.util.List;
import java.util.Objects;
import java.util.Set;


import de.cuioss.sheriff.gateway.events.GatewayException;

/**
 * What the edge does with an upstream answer it has in hand and has not yet relayed a byte of, once the
 * upstream-signalled step-up leg has read it.
 * <ul>
 *   <li>{@link Relay} — the answer carries no step-up challenge the leg acts on, or the leg does not run
 *       for the request: the upstream response is relayed exactly as without the leg;</li>
 *   <li>{@link Replay} — the upstream response is discarded unread, and the bodyless request is sent to
 *       the upstream exactly once more, with only its {@code Authorization} header changed to the
 *       refreshed access token. The second response is the client's one response, carrying the refresh's
 *       {@code Set-Cookie} lines beside the ones the pipeline stages accumulated — unless it carries a
 *       step-up challenge again, which the loop guard answers instead of relaying, never with a second
 *       refresh or replay;</li>
 *   <li>{@link Answer} — the upstream response is discarded unread, and the client is answered the
 *       problem instead, through the edge's ordinary error path, with the {@code Set-Cookie} lines the
 *       pipeline stages accumulated and the ones the decision itself carries.</li>
 * </ul>
 * Immutable and thread-safe.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public sealed interface UpstreamDecision {

    /**
     * @return the decision to relay the upstream response unchanged
     */
    static UpstreamDecision relay() {
        return Relay.INSTANCE;
    }

    /**
     * @param accessToken      the refreshed access token the replay carries as {@code Authorization: Bearer}
     * @param activeScopes     the active scope set of the refreshed session — the scopes the refreshed
     *                         access token carries
     * @param setCookieHeaders the {@code Set-Cookie} values the refresh's re-bind produced
     * @return the decision to discard the upstream response and replay the request once
     */
    static UpstreamDecision replay(String accessToken, Set<String> activeScopes, List<String> setCookieHeaders) {
        return new Replay(accessToken, activeScopes, setCookieHeaders);
    }

    /**
     * @param problem the problem the client is answered instead of the upstream response
     * @return the decision to discard the upstream response and answer {@code problem}
     */
    static UpstreamDecision answer(GatewayException problem) {
        return new Answer(problem, List.of());
    }

    /**
     * @param problem          the problem the client is answered instead of the upstream response
     * @param setCookieHeaders the {@code Set-Cookie} values the answer carries beside the pipeline's
     * @return the decision to discard the upstream response and answer {@code problem}
     */
    static UpstreamDecision answer(GatewayException problem, List<String> setCookieHeaders) {
        return new Answer(problem, setCookieHeaders);
    }

    /**
     * Relay the upstream response unchanged.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    record Relay() implements UpstreamDecision {

        /** The one instance; the record carries no state. */
        static final Relay INSTANCE = new Relay();
    }

    /**
     * Discard the upstream response and send the bodyless request once more with the refreshed token.
     * <p>
     * The answer to the replay is read once more, by the loop guard
     * ({@link UpstreamStepUp#decideReplayed}): it is relayed unless it carries a step-up challenge, which is
     * answered instead — never refreshed or replayed a second time. {@code activeScopes} is what the guard
     * judges a scope challenge on the replay's answer against.
     *
     * @param accessToken      the refreshed access token, the only header value the replay changes
     * @param activeScopes     the active scope set of the refreshed session — the scopes the replayed
     *                         access token carries
     * @param setCookieHeaders the {@code Set-Cookie} values the refresh's re-bind produced, emitted on the
     *                         client's one response
     * @author API Sheriff Team
     * @since 1.0
     */
    record Replay(String accessToken, Set<String> activeScopes, List<String> setCookieHeaders)
            implements UpstreamDecision {

        /**
         * @throws NullPointerException when {@code accessToken} or {@code activeScopes} is {@code null}
         */
        public Replay {
            Objects.requireNonNull(accessToken, "accessToken");
            activeScopes = Set.copyOf(Objects.requireNonNull(activeScopes, "activeScopes"));
            setCookieHeaders = setCookieHeaders == null ? List.of() : List.copyOf(setCookieHeaders);
        }

        /**
         * Overridden to omit the token and the cookie values: both are credentials.
         *
         * @return the number of scopes and of cookies only
         */
        @Override
        public String toString() {
            return "Replay[accessToken=<redacted>, activeScopes=" + activeScopes.size() + ", setCookieHeaders="
                    + setCookieHeaders.size() + "]";
        }
    }

    /**
     * Discard the upstream response and answer the problem instead.
     *
     * @param problem          the problem rendered to the client; its message is for the log only
     * @param setCookieHeaders the {@code Set-Cookie} values the answer carries beside the pipeline's — the
     *                         clearing cookies of a session a refresh ended, or a re-bind's cookies
     * @author API Sheriff Team
     * @since 1.0
     */
    record Answer(GatewayException problem, List<String> setCookieHeaders) implements UpstreamDecision {

        /**
         * @throws NullPointerException when {@code problem} is {@code null}
         */
        public Answer {
            Objects.requireNonNull(problem, "problem");
            setCookieHeaders = setCookieHeaders == null ? List.of() : List.copyOf(setCookieHeaders);
        }

        /**
         * Overridden to omit the cookie values: a {@code Set-Cookie} value can be a session credential.
         *
         * @return the problem's event type and the number of cookies
         */
        @Override
        public String toString() {
            return "Answer[problem=" + problem.getEventType() + ", setCookieHeaders=" + setCookieHeaders.size() + "]";
        }
    }
}
