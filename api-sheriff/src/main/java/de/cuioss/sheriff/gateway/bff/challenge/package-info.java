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
/**
 * The upstream-signalled step-up leg of a session route: reading a step-up challenge off an upstream
 * answer and deciding, per request, what the browser is answered instead of that challenge.
 * <p>
 * The leg runs only on a route whose effective {@code auth} block declares
 * {@code upstream_step_up: true}, and only for a request a session was let through with — a
 * {@code require: session} route, or the session branch of a {@code session_fallback} route. Every other
 * upstream answer is relayed unchanged.
 * <ul>
 *   <li>{@link de.cuioss.sheriff.gateway.bff.challenge.UpstreamChallenge} classifies the upstream status
 *       and its {@code WWW-Authenticate} lines: an RFC 6750 {@code insufficient_scope} challenge answered
 *       {@code 403}, an RFC 9470 {@code insufficient_user_authentication} challenge answered {@code 401}
 *       (whose {@code acr_values} / {@code max_age} the engine parses), or no challenge at all. Upstream
 *       text is untrusted, so the parse never throws and keeps only scope tokens that passed a fixed
 *       grammar and bound.</li>
 *   <li>{@link de.cuioss.sheriff.gateway.bff.challenge.UpstreamStepUp} decides a challenge: one refresh
 *       and one replay of a bodyless request for a scope the session was granted, the browser step-up
 *       answer otherwise, and — the loop guard — the terminal answer without a {@code step_up_url} for a
 *       challenge the relayed token already satisfies, on the first answer or on the answer to the one
 *       replay, which is never refreshed or replayed again.</li>
 *   <li>{@link de.cuioss.sheriff.gateway.bff.challenge.UpstreamDecision} is what the edge does with the
 *       challenged answer: relay it, discard it and replay the request once, or discard it and answer the
 *       problem the decision carries.</li>
 * </ul>
 * <p>
 * <strong>Reached through the BFF runtime only.</strong> The package is framework-free — no CDI, no
 * Vert.x, no JAX-RS — and the edge calls into it solely through
 * {@link de.cuioss.sheriff.gateway.bff.runtime.BffRuntime}, which the edge's terminal dispatch already
 * depends on; of this package the edge sees only the decision that call returns. The edge keeps only
 * the transport: reading the upstream head before any client byte is written, discarding a challenged
 * response and relaying.
 * <p>
 * <strong>Thread safety.</strong> Every type is safe to share across threads: the challenge and the
 * decision are immutable, and the step-up leg holds immutable collaborators beside a concurrent latch of
 * the route and challenge kinds it has already recorded.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@NullMarked
package de.cuioss.sheriff.gateway.bff.challenge;

import org.jspecify.annotations.NullMarked;
