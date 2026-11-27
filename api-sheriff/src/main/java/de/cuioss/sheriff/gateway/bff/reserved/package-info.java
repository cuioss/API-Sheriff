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
 * The gateway's reserved OIDC endpoints, carved out of the proxy route table (D2/D2c).
 * <p>
 * The BFF variants reserve up to eight gateway-owned paths — the {@code oidc.redirect_uri} callback, the
 * RP-initiated logout path, its return leg, the back-channel logout receiver, the user-info fold,
 * the login-initiation fold, the step-up entry point and the client JWKS endpoint — each matched
 * exactly. The six a browser reaches are matched on the OIDC host only; the two the identity provider
 * dials server-to-server, the back-channel logout receiver and the client JWKS endpoint, are matched
 * on every host. A reserved path is an exact-match carve-out resolved ahead of the route table, not an
 * anchor: it claims one path and nothing beneath it, and the {@code /bff/*} spelling the samples use is
 * a naming convention that nothing validates. This package owns the carve-out and the endpoints behind
 * it:
 * <ul>
 *   <li>{@link de.cuioss.sheriff.gateway.bff.reserved.ReservedPathRegistry} classifies an exact
 *       host+path match to a reserved endpoint. The edge consults it <em>before</em> the route
 *       table, so a proxy route such as {@code path_prefix: /bff} never swallows the exact
 *       {@code /bff/callback}.</li>
 *   <li>{@link de.cuioss.sheriff.gateway.bff.reserved.CallbackEndpoint} handles the OIDC
 *       auth-code callback: it parses the <em>raw</em> query (BFF-13 duplicate-parameter
 *       defence), resolves the browser-bound pending-authorization record, and drives the engine's
 *       code exchange and token validation. A login callback creates the session; a widening
 *       callback merges the grant into the live session. Both redirect to the recorded return
 *       URL, except a widening with the {@code OPENER} landing, which answers the completion page
 *       instead of redirecting.</li>
 *   <li>{@link de.cuioss.sheriff.gateway.bff.reserved.LogoutEndpoint} serves RP-initiated logout
 *       and its return leg.</li>
 *   <li>{@link de.cuioss.sheriff.gateway.bff.reserved.BackchannelLogoutEndpoint} receives the
 *       identity provider's back-channel logout token.</li>
 *   <li>{@link de.cuioss.sheriff.gateway.bff.reserved.UserInfoEndpoint} serves the curated
 *       session/user-info view, capped by the operator claim allowlist.</li>
 *   <li>{@link de.cuioss.sheriff.gateway.bff.reserved.LoginInitiationEndpoint} starts a login for a
 *       browser that asks for one.</li>
 *   <li>{@link de.cuioss.sheriff.gateway.bff.reserved.StepUpEndpoint} starts the widening of a live
 *       session for a browser sent to a session route's {@code step_up_url}. Its second,
 *       upstream-signalled trigger starts a widening or an RFC 9470 step-up of the live session for a
 *       browser sent to the {@code step_up_url} of an upstream's challenge, behind a same-origin
 *       navigation proof.</li>
 *   <li>{@link de.cuioss.sheriff.gateway.bff.reserved.StepUpCompletionPage} renders the nonce-CSP page
 *       an upstream-signalled step-up lands on, which reports {@code completed} or {@code refused} to
 *       the window that opened it.</li>
 *   <li>{@link de.cuioss.sheriff.gateway.bff.reserved.ClientJwksEndpoint} publishes the
 *       client-authentication public key the identity provider verifies the gateway's
 *       {@code private_key_jwt} client assertion with; with a client secret configured it answers
 *       {@code 404} instead, and the path stays reserved.</li>
 * </ul>
 * The classes are framework-agnostic (no CDI, no JAX-RS/Vert.x coupling), so they are
 * unit-testable without a container; the session runtime wires them to the request/response edge.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@NullMarked
package de.cuioss.sheriff.gateway.bff.reserved;

import org.jspecify.annotations.NullMarked;
