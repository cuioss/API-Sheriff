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
package de.cuioss.sheriff.gateway.config.validation.rule;

import static de.cuioss.sheriff.gateway.config.validation.rule.RuleSupport.ANCHORS_POINTER;
import static de.cuioss.sheriff.gateway.config.validation.rule.RuleSupport.ENDPOINT_ROUTES_POINTER;
import static de.cuioss.sheriff.gateway.config.validation.rule.RuleSupport.GATEWAY_FILE;
import static de.cuioss.sheriff.gateway.config.validation.rule.RuleSupport.endpointFile;
import static de.cuioss.sheriff.gateway.config.validation.rule.RuleSupport.renderForMessage;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;


import de.cuioss.sheriff.gateway.config.PolicyBlock;
import de.cuioss.sheriff.gateway.config.PolicyBlock.Scope;
import de.cuioss.sheriff.gateway.config.PolicyBlock.ScopeChain;
import de.cuioss.sheriff.gateway.config.load.ConfigError;
import de.cuioss.sheriff.gateway.config.model.AnchorConfig;
import de.cuioss.sheriff.gateway.config.model.AuthConfig;
import de.cuioss.sheriff.gateway.config.model.EndpointConfig;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.OidcConfig;
import de.cuioss.sheriff.gateway.config.model.Require;
import de.cuioss.sheriff.gateway.config.model.RouteConfig;
import lombok.experimental.UtilityClass;

/**
 * The boot-time {@link ValidationRule} that holds {@code auth.upstream_step_up} to the two
 * preconditions the upstream-signalled step-up leg cannot act without (ADR-0071 concern class).
 * <p>
 * The key turns on the leg that answers an upstream step-up challenge instead of relaying it. That
 * leg reads the session the request was let through on, and it answers with a {@code step_up_url}
 * on the reserved step-up endpoint. A route whose effective {@code auth} block declares
 * {@code upstream_step_up: true} is therefore refused when:
 * <ul>
 *   <li>its effective posture bears no session — {@code require: none}, or {@code require: bearer}
 *       without {@code session_fallback: true}: such a route never lets a request through on a
 *       session, so the key would parse and act nowhere;</li>
 *   <li>{@code oidc.step_up.path} is not configured: the leg would have no URL to answer with.</li>
 * </ul>
 * The two refusals are independent — a block violating both yields both.
 * <p>
 * The effective block of every enabled route is resolved through {@link PolicyBlock#AUTH}, the
 * descriptor the route table resolves it with, so validation and runtime cannot disagree about
 * which {@code auth} block — and so which {@code upstream_step_up} value — a route carries. Because
 * the block is replaced wholesale, a nearer block that omits the key turns the leg off for its
 * routes, and is never refused for a broader block's {@code true}. Each refusal is reported on the
 * JSON pointer of the scope that declares the effective block, once per declaring block however
 * many routes inherit it, with a fixed detail text that echoes no configured scalar value; only the
 * owning anchor, endpoint or route id is named, through {@link RuleSupport#renderForMessage}.
 * <p>
 * Every refusal is appended to the shared list and the rule never fails fast (ADR-0009). Stateless,
 * and free of framework dependencies as the pre-boot rule requires of this package (ADR-0061,
 * ADR-0062).
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@UtilityClass
public class UpstreamStepUpRules {

    private static final String ENDPOINT_AUTH_POINTER = "/endpoint/auth";

    /**
     * The fixed detail of the refusal of {@code upstream_step_up: true} on a posture that bears no
     * session. Fixed text, so the boot log never echoes a configured scalar.
     */
    private static final String NO_SESSION_POSTURE_DETAIL =
            "declares auth.upstream_step_up: true on a posture that bears no session; the upstream-signalled "
                    + "step-up leg acts only on a request let through on a session — declare require: session, "
                    + "or require: bearer with session_fallback: true, or drop upstream_step_up";

    /**
     * The fixed detail of the refusal of {@code upstream_step_up: true} when {@code oidc.step_up.path}
     * is not configured. Fixed text, so the boot log never echoes a configured scalar.
     */
    private static final String NO_STEP_UP_PATH_DETAIL =
            "declares auth.upstream_step_up: true but oidc.step_up.path is not configured; the "
                    + "upstream-signalled step-up leg answers a challenge with a step_up_url on that path — "
                    + "declare oidc.step_up.path, or drop upstream_step_up";

    /**
     * Rule: every enabled route whose effective {@code auth} block declares
     * {@code upstream_step_up: true} must resolve a session-bearing posture, and the gateway must
     * configure {@code oidc.step_up.path}.
     * <p>
     * The effective block is the one {@link PolicyBlock#AUTH} resolves for the route. A posture bears
     * a session when it is {@code require: session}, or {@code require: bearer} with
     * {@code session_fallback: true} (its session branch); every other posture is refused. Each
     * refusal names the scope that declares the effective block — the anchor, the endpoint or the
     * route — and is reported on that scope's {@code auth} pointer once, however many routes inherit
     * the block.
     *
     * @param gateway   the bound gateway document, whose anchors and {@code oidc.step_up} block are read
     * @param endpoints the enabled endpoints whose routes' effective {@code auth} blocks are judged
     * @param errors    the shared violation list every refusal is appended to
     */
    public static void validateUpstreamStepUp(GatewayConfig gateway, List<EndpointConfig> endpoints,
            List<ConfigError> errors) {
        boolean stepUpPathConfigured = stepUpPathConfigured(gateway);
        Set<ConfigError> refusals = new LinkedHashSet<>();
        for (EndpointConfig endpoint : endpoints) {
            for (RouteConfig route : endpoint.routes()) {
                ScopeChain chain = ScopeChain.of(gateway, endpoint, route);
                AuthConfig auth = PolicyBlock.AUTH.declared(chain);
                if (auth == null || !auth.effectiveUpstreamStepUp()) {
                    continue;
                }
                DeclaringScope declaring = declaringScope(chain);
                if (!bearsSession(auth)) {
                    refusals.add(declaring.refusal(NO_SESSION_POSTURE_DETAIL));
                }
                if (!stepUpPathConfigured) {
                    refusals.add(declaring.refusal(NO_STEP_UP_PATH_DETAIL));
                }
            }
        }
        errors.addAll(refusals);
    }

    /**
     * Whether an effective {@code auth} block lets a request through on a session: a
     * {@code require: session} block, or the session branch of a {@code require: bearer} block that
     * declares {@code session_fallback: true}.
     */
    private static boolean bearsSession(AuthConfig auth) {
        return auth.require() == Require.SESSION
                || auth.require() == Require.BEARER && auth.effectiveSessionFallback();
    }

    /** Whether the gateway configures the step-up path the leg names in its {@code step_up_url}. */
    private static boolean stepUpPathConfigured(GatewayConfig gateway) {
        OidcConfig oidc = gateway.oidc();
        OidcConfig.StepUp stepUp = oidc == null ? null : oidc.stepUp();
        return stepUp != null && stepUp.path() != null;
    }

    /**
     * The scope that declares a route's effective {@code auth} block — the nearest declaring scope of
     * the chain, the one {@link PolicyBlock#declared} returns the block of — with the file and JSON
     * pointer a refusal of that block is reported on.
     * <p>
     * Only called for a chain whose effective block is declared, so at least one scope declares it;
     * {@code auth} is declarable at anchor, endpoint and route only.
     */
    private static DeclaringScope declaringScope(ScopeChain chain) {
        Set<Scope> declaring = PolicyBlock.AUTH.declaringScopes(chain);
        if (declaring.contains(Scope.ROUTE)) {
            return new DeclaringScope(endpointFile(chain.endpoint()), ENDPOINT_ROUTES_POINTER,
                    "route '%s'".formatted(renderForMessage(chain.route().id())));
        }
        if (declaring.contains(Scope.ENDPOINT)) {
            return new DeclaringScope(endpointFile(chain.endpoint()), ENDPOINT_AUTH_POINTER,
                    "endpoint '%s'".formatted(renderForMessage(chain.endpoint().id())));
        }
        AnchorConfig anchor = Objects.requireNonNull(chain.anchor(), "anchor");
        return new DeclaringScope(GATEWAY_FILE, ANCHORS_POINTER + "/" + anchor.name() + "/auth",
                "anchor '%s'".formatted(renderForMessage(anchor.name())));
    }

    /**
     * Where a refusal of one declared {@code auth} block is reported.
     *
     * @param file    the configuration file the block is declared in
     * @param pointer the JSON pointer of the block
     * @param owner   the owning anchor, endpoint or route, named for the message
     */
    private record DeclaringScope(String file, String pointer, String owner) {

        ConfigError refusal(String detail) {
            return new ConfigError(file, pointer, owner + " " + detail);
        }
    }
}
