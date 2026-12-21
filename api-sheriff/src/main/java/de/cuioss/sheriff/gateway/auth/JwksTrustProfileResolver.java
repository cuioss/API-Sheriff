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
package de.cuioss.sheriff.gateway.auth;

import javax.net.ssl.SSLContext;


import de.cuioss.sheriff.gateway.config.model.IssuerConfig;
import de.cuioss.sheriff.gateway.config.validation.rule.RuleSupport;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.events.GatewayException;
import de.cuioss.sheriff.gateway.tls.TrustAllProfileGuard;
import io.quarkus.tls.TlsConfiguration;
import io.quarkus.tls.TlsConfigurationRegistry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * The single mapping seam between {@code gateway.yaml}'s logical identity-provider trust-profile
 * names — the per-issuer {@code token_validation.issuers[].jwks.tls_profile} and the global
 * {@code egress_tls.oidc_tls_profile} of the BFF OIDC back-channel — and the concrete trust material
 * the runtime holds.
 * <p>
 * <strong>This class is the only place in API Sheriff that knows the mapping exists.</strong>
 * {@code gateway.yaml} is API Sheriff's own configuration language, so it names a trust profile
 * in its own vocabulary — {@code tls_profile: corporate-idp} — and says nothing about how that
 * name is bound. Every other collaborator, {@link TokenValidatorProducer} and
 * {@code BffRuntimeProducer} included, deals only in that logical name and the resulting
 * {@link SSLContext}. Confining the binding here is what makes
 * a user's {@code gateway.yaml} portable: the runtime underneath can change without invalidating
 * the operator's configuration, because only this class would have to follow.
 *
 * <h2>Why the indirection, and why the material stays outside gateway.yaml</h2>
 *
 * The logical name expresses <em>intent</em> ("verify this IdP against the corporate trust
 * anchors"); the deployment supplies the <em>material</em> (the trust store, its password, its
 * rotation). That split is deliberate and buys three things:
 * <ul>
 *   <li><strong>Secrets stay out of {@code gateway.yaml}.</strong> A trust-store password never
 *       appears in the document operators edit, review, and commit.</li>
 *   <li><strong>No re-implementation of key-store handling.</strong> Loading, formats, reloads,
 *       and rotation are solved on the runtime side; API Sheriff consumes the result rather than
 *       growing a second, weaker implementation of the same thing.</li>
 *   <li><strong>Portability.</strong> The same {@code gateway.yaml} moves between environments
 *       that bind the profile to different anchors, and survives a change of runtime.</li>
 * </ul>
 *
 * <h2>Boundary rule: config neutral, diagnostics concrete</h2>
 *
 * {@code gateway.yaml} and its JSON schema never name the runtime. The startup error deliberately
 * does — an operator who names an unbound profile needs to be told exactly which knob to set, not
 * handed an abstraction. {@link #resolve(IssuerConfig, String)} and
 * {@link #resolveEgressProfile(String, String)} therefore fail with a message naming the concrete
 * runtime key.
 *
 * <h2>Failure behaviour</h2>
 *
 * A named-but-unbound profile is a hard startup failure, never a fallback to default trust.
 * Silently falling back would turn a misconfigured trust anchor into a JWKS fetch that either
 * fails obscurely later or — worse — succeeds against anchors the operator did not intend. This
 * matches {@code ConfigProducer}'s existing refuse-to-start posture for invalid configuration.
 * <p>
 * A profile that <em>is</em> bound but carries no trust material is refused for the same reason.
 * The runtime registers a named bucket as soon as any {@code quarkus.tls.<name>.*} key exists —
 * this gateway ships exactly such a material-free bucket for the plain-HTTP management marker — and
 * a bucket with no anchors yields an {@link SSLContext} backed by the JVM default trust store.
 * Accepting it would reintroduce the silent fallback through the back door: the operator named a
 * profile, the startup succeeded, and the JWKS fetch trusts anchors nobody chose.
 * <p>
 * A profile that sets {@code quarkus.tls.<name>.trust-all} is refused ahead of both, because it is
 * the same failure one step worse. Such a bucket <em>does</em> carry trust options — the runtime
 * binds it to a trust-everything {@code TrustOptions} — so it would slip past the anchor-free check
 * above, and the resulting {@link SSLContext} accepts <em>any</em> certificate. A machine on the
 * path to the IdP could then serve its own JWKS, and every signing key the gateway validates bearer
 * tokens against would be the attacker's. A named profile means <em>these anchors</em>; it never
 * means <em>no verification at all</em>. The refusal is the {@link TrustAllProfileGuard} the egress
 * sibling runs as well.
 * <p>
 * An issuer that omits {@code tls_profile}, and an {@code egress_tls} block that omits
 * {@code oidc_tls_profile}, never reach this class: the caller skips resolution entirely, so that
 * client keeps the JVM default trust store with no behavioural change.
 * <p>
 * Both entry points share one private resolution core, so the refusals above apply identically to
 * the JWKS back-channel and the BFF OIDC back-channel and cannot drift apart between them.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@ApplicationScoped
public class JwksTrustProfileResolver {

    private final TlsConfigurationRegistry registry;

    /**
     * @param registry the runtime's registry of named TLS configurations — the concrete side of
     *                 the mapping this class owns
     */
    @Inject
    public JwksTrustProfileResolver(TlsConfigurationRegistry registry) {
        this.registry = registry;
    }

    /**
     * Resolves a logical trust-profile name to the {@link SSLContext} the JWKS client uses to
     * verify the IdP's server certificate.
     *
     * @param issuer      the issuer declaring the profile, for error context
     * @param tlsProfile  the logical profile name from {@code jwks.tls_profile}
     * @return the SSL context carrying the profile's trust anchors, never {@code null}
     * @throws GatewayException with {@link EventType#CONFIG_INVALID} when the deployment defines
     *                          no such profile, when the profile disables verification entirely via
     *                          {@code trust-all}, when the profile is defined but carries no trust
     *                          material, or when its trust material cannot be turned into an
     *                          {@link SSLContext}
     */
    public SSLContext resolve(IssuerConfig issuer, String tlsProfile) {
        return resolveProfile("Issuer '" + RuleSupport.renderForMessage(issuer.name()) + "' names jwks.tls_profile '"
                + RuleSupport.renderForMessage(tlsProfile) + "'",
                "JWKS client would accept any certificate, so a machine on the path to the IdP could "
                        + "serve its own signing keys",
                tlsProfile);
    }

    /**
     * Resolves a logical trust-profile name declared under a global {@code egress_tls} key to the
     * {@link SSLContext} the governed client uses to verify its peer's server certificate.
     * <p>
     * The leg-neutral counterpart of {@link #resolve(IssuerConfig, String)}: the BFF OIDC back-channel
     * names its profile under {@code egress_tls.oidc_tls_profile} rather than per issuer, so the error
     * context is the gateway key instead of an issuer. Both resolutions run through one private core,
     * so the four fail-closed refusals — an unbound name, a {@code trust-all} profile (checked ahead of
     * the anchor-free check), an anchor-free profile, and unloadable material — cannot drift apart
     * between the legs.
     *
     * @param egressKey  the gateway key declaring the profile, for example
     *                   {@code egress_tls.oidc_tls_profile}; named in every refusal message
     * @param tlsProfile the logical profile name the key carries
     * @return the SSL context carrying the profile's trust anchors, never {@code null}
     * @throws GatewayException with {@link EventType#CONFIG_INVALID} under exactly the same four
     *                          conditions as {@link #resolve(IssuerConfig, String)}
     */
    public SSLContext resolveEgressProfile(String egressKey, String tlsProfile) {
        return resolveProfile(egressKey + " names '" + RuleSupport.renderForMessage(tlsProfile) + "'",
                "client dialling through it would accept any certificate, so a machine on the path to "
                        + "the peer could impersonate it",
                tlsProfile);
    }

    /**
     * The single fail-closed resolution core both public entry points share.
     *
     * <p>
     * The raw {@code tlsProfile} is the registry lookup key; every refusal names it only escaped, because
     * the name is a free-form configured string and the refusal is written to the boot log (CWE-117).
     * Inside a suggested {@code quarkus.tls.<name>.*} key it is escaped uncapped through
     * {@link RuleSupport#renderForLog}: a capped name would point the operator at a different key than
     * the one the registry looks up. The {@code subject} arrives already escaped, and the runtime's own
     * message for unloadable material is escaped uncapped too, since it may quote a deployment key's
     * value. The load failure is attached as its {@link RuleSupport#escapedCauseChain escaped copy}, so
     * the boot failure report that prints the cause chain cannot carry the raw message either.
     *
     * @param subject             the leading clause of every refusal, naming who declared which profile,
     *                            every configured value in it already escaped
     * @param trustAllConsequence the leg's own statement of what a {@code trust-all} profile would expose,
     *                            completing the sentence "the ... "
     * @param tlsProfile          the logical profile name, raw
     * @return the SSL context carrying the profile's trust anchors
     */
    private SSLContext resolveProfile(String subject, String trustAllConsequence, String tlsProfile) {
        String keyProfile = RuleSupport.renderForLog(tlsProfile);
        TlsConfiguration configuration = registry.get(tlsProfile)
                .orElseThrow(() -> new GatewayException(EventType.CONFIG_INVALID,
                        subject + " but no such trust profile is configured — define it via "
                                + "quarkus.tls." + keyProfile + ".trust-store.*"));
        // Checked BEFORE the anchor-free guard below: a trust-all bucket carries trust options, so
        // it would otherwise pass that guard and yield a context accepting any certificate.
        TrustAllProfileGuard.refuseTrustAll(configuration, subject, tlsProfile, "the " + trustAllConsequence);
        if (configuration.getTrustStore() == null && configuration.getTrustStoreOptions() == null) {
            throw new GatewayException(EventType.CONFIG_INVALID,
                    subject + " but that profile carries no trust material — it would verify the "
                            + "IdP against the JVM default trust store instead of the anchors the "
                            + "name promises; define it via quarkus.tls." + keyProfile
                            + ".trust-store.*");
        }
        try {
            return configuration.createSSLContext();
            // Catching Exception is forced by the contract: TlsConfiguration#createSSLContext
            // declares `throws Exception`, so there is no narrower type to catch. Every failure
            // mode behind it — unreadable store, wrong password, unsupported format — is the same
            // configuration error from the gateway's point of view.
            // cui-rewrite:disable InvalidExceptionUsageRecipe
        } catch (Exception e) {
            throw new GatewayException(EventType.CONFIG_INVALID,
                    subject + " but its trust material could not be loaded: "
                            + RuleSupport.renderForLog(String.valueOf(e.getMessage())),
                    RuleSupport.escapedCauseChain(e));
        }
    }
}
