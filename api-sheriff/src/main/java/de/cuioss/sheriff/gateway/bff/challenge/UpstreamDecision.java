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

import java.util.Objects;


import de.cuioss.sheriff.gateway.events.GatewayException;

/**
 * What the edge does with an upstream answer it has in hand and has not yet relayed a byte of, once the
 * upstream-signalled step-up leg has read it.
 * <ul>
 *   <li>{@link Relay} — the answer carries no step-up challenge the leg acts on, or the leg does not run
 *       for the request: the upstream response is relayed exactly as without the leg;</li>
 *   <li>{@link Answer} — the upstream response is discarded unread, and the client is answered the
 *       problem instead, through the edge's ordinary error path, with the {@code Set-Cookie} lines the
 *       pipeline stages accumulated.</li>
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
     * @param problem the problem the client is answered instead of the upstream response
     * @return the decision to discard the upstream response and answer {@code problem}
     */
    static UpstreamDecision answer(GatewayException problem) {
        return new Answer(problem);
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
     * Discard the upstream response and answer the problem instead.
     *
     * @param problem the problem rendered to the client; its message is for the log only
     * @author API Sheriff Team
     * @since 1.0
     */
    record Answer(GatewayException problem) implements UpstreamDecision {

        /**
         * @throws NullPointerException when {@code problem} is {@code null}
         */
        public Answer {
            Objects.requireNonNull(problem, "problem");
        }
    }
}
