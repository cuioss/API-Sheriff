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
package de.cuioss.sheriff.gateway.tls;

import java.util.Objects;


import de.cuioss.sheriff.gateway.config.validation.rule.RuleSupport;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.events.GatewayException;
import io.quarkus.tls.TlsConfiguration;
import lombok.experimental.UtilityClass;

/**
 * The one refusal of a named trust profile that disables certificate verification — shared by every
 * resolver that binds a {@code gateway.yaml} trust-profile name to runtime trust material: the egress
 * {@link EgressTrustProfileResolver} and the JWKS and BFF OIDC back-channel
 * {@code JwksTrustProfileResolver}.
 * <p>
 * A profile that sets {@code quarkus.tls.<name>.trust-all} carries trust options — the runtime binds it
 * to a trust-everything set — so an anchor-free check alone would let it through, and the client built
 * from it would accept <em>any</em> certificate. A named profile means <em>these anchors</em>; it never
 * means <em>no verification at all</em>. Each resolver therefore runs this check ahead of its anchor-free
 * check, and the check reads the same flag and words its refusal the same way on every leg.
 * <p>
 * Stateless and thread-safe.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@UtilityClass
public class TrustAllProfileGuard {

    /**
     * Refuses a trust profile that sets {@code trust-all}.
     *
     * <p>
     * The refusal is written to the boot log, and both the subject and the profile name carry configured
     * free-form text, so each is escaped here (CWE-117), and both uncapped through
     * {@link RuleSupport#renderForLog}: the subject so a long clause is never cut and a subject the caller
     * already escaped passes unchanged, the profile name because it is embedded in the
     * {@code quarkus.tls.<name>.*} keys the refusal points at, and a capped name would name a different
     * key than the one the runtime reads. The consequence is the caller's fixed text.
     *
     * @param configuration the runtime's configuration of the named profile
     * @param subject       the leading clause of the refusal, naming who declared which profile
     * @param tlsProfile    the logical profile name, raw, named in the runtime keys the refusal points at
     * @param consequence   the leg's own statement of what a {@code trust-all} profile would expose
     * @throws GatewayException with {@link EventType#CONFIG_INVALID} when the profile sets {@code trust-all}
     */
    public static void refuseTrustAll(TlsConfiguration configuration, String subject, String tlsProfile,
            String consequence) {
        Objects.requireNonNull(configuration, "configuration");
        if (configuration.isTrustAll()) {
            String keyProfile = RuleSupport.renderForLog(tlsProfile);
            throw new GatewayException(EventType.CONFIG_INVALID,
                    RuleSupport.renderForLog(subject) + " but that profile sets quarkus.tls." + keyProfile
                            + ".trust-all — " + consequence + "; bind the profile to real anchors via quarkus.tls."
                            + keyProfile + ".trust-store.*");
        }
    }
}
