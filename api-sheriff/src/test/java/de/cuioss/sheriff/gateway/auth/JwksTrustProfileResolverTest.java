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

import static org.junit.jupiter.api.Assertions.*;

import java.io.PrintWriter;
import java.io.StringWriter;
import javax.net.ssl.SSLContext;


import de.cuioss.sheriff.gateway.config.model.IssuerConfig;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.events.GatewayException;
import de.cuioss.sheriff.gateway.tls.TrustAllProfileGuard;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayName("JwksTrustProfileResolver — maps a logical tls_profile name to concrete trust anchors")
class JwksTrustProfileResolverTest {

    private static final String PROFILE = "corporate-idp";

    private static final IssuerConfig ISSUER = IssuerConfig.builder()
            .name("corporate")
            .issuer("https://idp.corp.internal/realms/main")
            .build();

    /**
     * Asserts the refusal of the shared {@link TrustAllProfileGuard} in its one shape: the leg's subject,
     * the {@code trust-all} key of the named profile, the leg's consequence, and the remedy pointing at the
     * profile's trust-store keys.
     *
     * @param message     the refusal message
     * @param subject     the leading clause the leg names its declaration with
     * @param consequence the leg's statement of what a {@code trust-all} profile would expose
     */
    private static void assertSharedTrustAllRefusal(String message, String subject, String consequence) {
        assertAll("the shared trust-all refusal",
                () -> assertTrue(message.startsWith(subject + " but that profile sets quarkus.tls." + PROFILE
                                + ".trust-all — "),
                        () -> "the refusal names the declaration and the trust-all key, got: " + message),
                () -> assertTrue(message.contains(consequence),
                        () -> "the refusal names what trust-all does on this leg, got: " + message),
                () -> assertTrue(message.endsWith("; bind the profile to real anchors via quarkus.tls." + PROFILE
                                + ".trust-store.*"),
                        () -> "the refusal names the remedy for the profile, got: " + message));
    }

    @Test
    @DisplayName("a defined profile resolves to the SSL context carrying its trust anchors")
    void resolvesDefinedProfile() {
        TestTlsConfigurationRegistry registry = TestTlsConfigurationRegistry.with(PROFILE);
        JwksTrustProfileResolver resolver = new JwksTrustProfileResolver(registry);

        SSLContext context = resolver.resolve(ISSUER, PROFILE);

        // Identity, not mere non-nullness: the JWKS client fabricates its own default context when no
        // profile applies, so assertNotNull would pass even if the mapping never ran
        assertSame(registry.profileContext(), context,
                "a defined trust profile must yield the context carrying that profile's anchors");
    }

    @Test
    @DisplayName("a profile whose anchors are expressed as TrustOptions resolves just as well")
    void resolvesProfileBoundThroughTrustOptions() {
        // A PEM-bound bucket carries its anchors as Vert.x TrustOptions rather than as a loaded
        // KeyStore; both are material, and refusing this shape would break real deployments
        TestTlsConfigurationRegistry registry = TestTlsConfigurationRegistry.withTrustOptionsOnly(PROFILE);
        JwksTrustProfileResolver resolver = new JwksTrustProfileResolver(registry);

        SSLContext context = resolver.resolve(ISSUER, PROFILE);

        assertSame(registry.profileContext(), context,
                "trust material expressed as TrustOptions must be accepted as material");
    }

    @Test
    @DisplayName("an undefined profile fails config-invalid rather than falling back to default trust")
    void undefinedProfileFailsFast() {
        JwksTrustProfileResolver resolver = new JwksTrustProfileResolver(TestTlsConfigurationRegistry.empty());

        GatewayException thrown = assertThrows(GatewayException.class, () -> resolver.resolve(ISSUER, PROFILE));

        // Refusing to start is the point: a silent fallback to default trust would either fail
        // obscurely on the first JWKS fetch or succeed against anchors nobody intended
        assertEquals(EventType.CONFIG_INVALID, thrown.getEventType());
    }

    @Test
    @DisplayName("the startup diagnostic names the concrete runtime key the operator must set")
    void diagnosticNamesTheConcreteRuntimeKey() {
        JwksTrustProfileResolver resolver = new JwksTrustProfileResolver(TestTlsConfigurationRegistry.empty());

        GatewayException thrown = assertThrows(GatewayException.class, () -> resolver.resolve(ISSUER, PROFILE));

        // "Config neutral, diagnostics concrete": gateway.yaml never names the runtime, but the error
        // must, or the operator is handed an abstraction instead of a next step
        String message = thrown.getMessage();
        assertAll("the diagnostic names the profile, its runtime key and the issuer",
                () -> assertTrue(message.contains(PROFILE),
                        () -> "the diagnostic must name the unresolved profile, got: " + message),
                () -> assertTrue(message.contains("quarkus.tls." + PROFILE + ".trust-store"),
                        () -> "the diagnostic must name the concrete key that binds the profile, got: " + message),
                () -> assertTrue(message.contains(ISSUER.name()),
                        () -> "the diagnostic must name the issuer that declared the profile, got: " + message));
    }

    /**
     * CWE-117: the profile name is a free-form configured string, and the unbound branch is reachable
     * with any name. Both entry points escape it in the refusal — the subject clause and the runtime key
     * alike — so a line feed in it cannot forge the boot log line the refusal is written to.
     */
    @Nested
    @DisplayName("escaped refusals — an unbound profile name carrying a line feed")
    class EscapedRefusals {

        private static final String FORGED_PROFILE = "pinned\nApiSheriff-200 forged";
        private static final String ESCAPED_PROFILE = "pinned\\u000AApiSheriff-200 forged";

        @Test
        @DisplayName("resolve escapes the profile name in the subject and in the runtime key")
        void resolveEscapesTheProfileName() {
            JwksTrustProfileResolver resolver = new JwksTrustProfileResolver(TestTlsConfigurationRegistry.empty());

            GatewayException thrown = assertThrows(GatewayException.class,
                    () -> resolver.resolve(ISSUER, FORGED_PROFILE));

            String message = thrown.getMessage();
            assertAll("the escaped refusal",
                    () -> assertTrue(message.contains("jwks.tls_profile '" + ESCAPED_PROFILE + "'"), message),
                    () -> assertTrue(message.contains("quarkus.tls." + ESCAPED_PROFILE + ".trust-store"), message),
                    () -> assertEquals(-1, message.indexOf('\n'), "no raw line feed in the refusal"));
        }

        @Test
        @DisplayName("resolveEgressProfile escapes the profile name in the subject and in the runtime key")
        void resolveEgressProfileEscapesTheProfileName() {
            JwksTrustProfileResolver resolver = new JwksTrustProfileResolver(TestTlsConfigurationRegistry.empty());

            GatewayException thrown = assertThrows(GatewayException.class,
                    () -> resolver.resolveEgressProfile("egress_tls.oidc_tls_profile", FORGED_PROFILE));

            String message = thrown.getMessage();
            assertAll("the escaped refusal",
                    () -> assertTrue(message.contains("egress_tls.oidc_tls_profile names '" + ESCAPED_PROFILE + "'"),
                            message),
                    () -> assertTrue(message.contains("quarkus.tls." + ESCAPED_PROFILE + ".trust-store"), message),
                    () -> assertEquals(-1, message.indexOf('\n'), "no raw line feed in the refusal"));
        }

        @Test
        @DisplayName("resolve escapes an issuer name carrying a line feed")
        void resolveEscapesTheIssuerName() {
            IssuerConfig forgedIssuer = IssuerConfig.builder()
                    .name("corporate\nApiSheriff-201 forged")
                    .issuer("https://idp.corp.internal/realms/main")
                    .build();
            JwksTrustProfileResolver resolver = new JwksTrustProfileResolver(TestTlsConfigurationRegistry.empty());

            GatewayException thrown = assertThrows(GatewayException.class,
                    () -> resolver.resolve(forgedIssuer, PROFILE));

            assertAll("the escaped refusal",
                    () -> assertTrue(thrown.getMessage().contains("Issuer 'corporate\\u000AApiSheriff-201 forged'"),
                            thrown.getMessage()),
                    () -> assertEquals(-1, thrown.getMessage().indexOf('\n'), "no raw line feed in the refusal"));
        }
    }

    /**
     * A refusal suggests the concrete {@code quarkus.tls.<name>.*} key the operator must set. The name
     * there is the registry's lookup key, so it is escaped but never capped: a profile name longer than
     * the 60-character echo cap would otherwise point the operator at a key the runtime never reads.
     */
    @Nested
    @DisplayName("suggested keys — a profile name longer than the echo cap stays whole")
    class SuggestedKeysKeepTheWholeName {

        /** 61 characters: one past the echo cap, so a capped rendering would cut the last one. */
        private static final String LONG_PROFILE = "corporate-idp-" + "a".repeat(46) + "z";

        @Test
        @DisplayName("an unbound profile's refusal names the whole profile in its runtime key")
        void unboundProfileKeyIsWhole() {
            JwksTrustProfileResolver resolver = new JwksTrustProfileResolver(TestTlsConfigurationRegistry.empty());

            GatewayException thrown = assertThrows(GatewayException.class,
                    () -> resolver.resolve(ISSUER, LONG_PROFILE));

            assertTrue(thrown.getMessage().contains("quarkus.tls." + LONG_PROFILE + ".trust-store.*"),
                    thrown::getMessage);
        }

        @Test
        @DisplayName("an anchor-free profile's refusal names the whole profile in its runtime key")
        void anchorFreeProfileKeyIsWhole() {
            JwksTrustProfileResolver resolver =
                    new JwksTrustProfileResolver(TestTlsConfigurationRegistry.withoutTrustMaterial(LONG_PROFILE));

            GatewayException thrown = assertThrows(GatewayException.class,
                    () -> resolver.resolveEgressProfile("egress_tls.oidc_tls_profile", LONG_PROFILE));

            assertTrue(thrown.getMessage().contains("quarkus.tls." + LONG_PROFILE + ".trust-store.*"),
                    thrown::getMessage);
        }

        @Test
        @DisplayName("a trust-all profile's refusal names the whole profile in both runtime keys")
        void trustAllProfileKeysAreWhole() {
            JwksTrustProfileResolver resolver =
                    new JwksTrustProfileResolver(TestTlsConfigurationRegistry.withTrustAll(LONG_PROFILE));

            GatewayException thrown = assertThrows(GatewayException.class,
                    () -> resolver.resolve(ISSUER, LONG_PROFILE));

            String message = thrown.getMessage();
            assertAll("both keys of the shared trust-all refusal",
                    () -> assertTrue(message.contains("quarkus.tls." + LONG_PROFILE + ".trust-all"), message),
                    () -> assertTrue(message.endsWith("quarkus.tls." + LONG_PROFILE + ".trust-store.*"), message));
        }
    }

    /**
     * CWE-117: the runtime's message for unloadable material can quote a deployment value, and the boot
     * failure report prints the cause chain of the exception that ended the boot. The refusal therefore
     * attaches an escaped copy of the cause chain — the original class names and stack frames, with
     * escaped messages — so no link of the printed chain can start a forged line.
     */
    @Test
    @DisplayName("the load failure is attached as an escaped copy that keeps class names and frames")
    void unloadableTrustMaterialAttachesAnEscapedCauseChain() {
        IllegalStateException root = new IllegalStateException("unreadable\nApiSheriff-201 forged root");
        IllegalStateException failure = new IllegalStateException("store failed\nApiSheriff-200 forged", root);
        JwksTrustProfileResolver resolver =
                new JwksTrustProfileResolver(TestTlsConfigurationRegistry.withBrokenMaterial(PROFILE, failure));

        GatewayException thrown = assertThrows(GatewayException.class, () -> resolver.resolve(ISSUER, PROFILE));

        Throwable cause = thrown.getCause();
        StringWriter printed = new StringWriter();
        thrown.printStackTrace(new PrintWriter(printed));
        assertAll("the escaped cause chain",
                () -> assertNotSame(failure, cause, "the raw failure must not be attached"),
                () -> assertEquals(IllegalStateException.class.getName() + ": store failed\\u000AApiSheriff-200 forged",
                        cause.toString(), "the link renders like the original, with its message escaped"),
                () -> assertArrayEquals(failure.getStackTrace(), cause.getStackTrace(),
                        "the original frames are kept, so the trace still says where the load failed"),
                () -> assertEquals(IllegalStateException.class.getName() + ": unreadable\\u000AApiSheriff-201 forged root",
                        cause.getCause().toString(), "every link of the chain is escaped, the root included"),
                () -> assertArrayEquals(root.getStackTrace(), cause.getCause().getStackTrace()),
                () -> assertTrue(printed.toString().lines().noneMatch(line -> line.startsWith("ApiSheriff-")),
                        () -> "no printed line of the chain may start with a forged record: " + printed));
    }

    @Test
    @DisplayName("a bound but anchor-free profile fails rather than silently using default trust")
    void trustMaterialFreeProfileFailsFast() {
        // The bucket exists (any quarkus.tls.<name>.* key registers one) but holds no anchors; the
        // gateway ships exactly such a bucket for the plain-HTTP management marker
        JwksTrustProfileResolver resolver =
                new JwksTrustProfileResolver(TestTlsConfigurationRegistry.withoutTrustMaterial(PROFILE));

        GatewayException thrown = assertThrows(GatewayException.class, () -> resolver.resolve(ISSUER, PROFILE));

        // Accepting it would reintroduce the default-trust fallback through the back door: startup
        // succeeds, gateway.yaml still reads as though the named anchors were in force, and the JWKS
        // fetch verifies against whatever the JVM happens to trust
        assertEquals(EventType.CONFIG_INVALID, thrown.getEventType());
        String message = thrown.getMessage();
        assertAll("the diagnostic names the key and the refused fallback",
                () -> assertTrue(message.contains("quarkus.tls." + PROFILE + ".trust-store"),
                        () -> "the diagnostic must name the concrete key that supplies the anchors, got: " + message),
                () -> assertTrue(message.contains("default trust store"),
                        () -> "the diagnostic must name the fallback being refused, got: " + message));
    }

    /**
     * {@code quarkus.tls.<name>.trust-all} binds the bucket to a trust-everything TrustOptions, so it
     * carries "material" by the anchor-free guard's measure while verifying nothing. The refusal is the
     * shared {@link TrustAllProfileGuard}'s: were the guard dropped, the bucket would resolve, and a
     * machine on the path to the IdP could serve the signing keys every bearer token is validated against.
     */
    @Test
    @DisplayName("a profile that disables verification is refused through the shared trust-all guard")
    void trustAllProfileFailsFast() {
        JwksTrustProfileResolver resolver =
                new JwksTrustProfileResolver(TestTlsConfigurationRegistry.withTrustAll(PROFILE));

        GatewayException thrown = assertThrows(GatewayException.class, () -> resolver.resolve(ISSUER, PROFILE));

        assertEquals(EventType.CONFIG_INVALID, thrown.getEventType());
        assertSharedTrustAllRefusal(thrown.getMessage(),
                "Issuer '" + ISSUER.name() + "' names jwks.tls_profile '" + PROFILE + "'",
                "the JWKS client would accept any certificate, so a machine on the path to the IdP could "
                        + "serve its own signing keys");
    }

    @Test
    @DisplayName("a defined profile whose trust material cannot be loaded also fails config-invalid")
    void unloadableTrustMaterialFailsFast() {
        // The profile exists but its trust store is unreadable or the password is wrong
        JwksTrustProfileResolver resolver =
                new JwksTrustProfileResolver(TestTlsConfigurationRegistry.withBrokenMaterial(PROFILE));

        GatewayException thrown = assertThrows(GatewayException.class, () -> resolver.resolve(ISSUER, PROFILE));

        // And it must fail for THIS reason: the bucket does carry material, so a message about a
        // missing one would mean the anchor-free guard swallowed the load failure
        assertEquals(EventType.CONFIG_INVALID, thrown.getEventType());
        String message = thrown.getMessage();
        assertAll("the diagnostic reports the load failure of the named profile",
                () -> assertTrue(message.contains(PROFILE),
                        () -> "the diagnostic must name the failing profile, got: " + message),
                () -> assertTrue(message.contains("could not be loaded"),
                        () -> "the diagnostic must report the load failure, not a missing profile, got: " + message));
    }

    /**
     * The leg-neutral resolution the BFF OIDC back-channel uses for {@code egress_tls.oidc_tls_profile}.
     * It shares its resolution core with {@link JwksTrustProfileResolver#resolve(IssuerConfig, String)},
     * so each of the four fail-closed refusals is asserted here again for this entry point — a core that
     * forked would pass the issuer cases above and fail one of these.
     */
    @Nested
    @DisplayName("resolveEgressProfile — the same refusals under a global egress_tls key")
    class EgressProfile {

        private static final String EGRESS_KEY = "egress_tls.oidc_tls_profile";

        @Test
        @DisplayName("a defined profile resolves to the SSL context carrying its trust anchors")
        void resolvesDefinedProfile() {
            TestTlsConfigurationRegistry registry = TestTlsConfigurationRegistry.with(PROFILE);

            SSLContext context = new JwksTrustProfileResolver(registry).resolveEgressProfile(EGRESS_KEY, PROFILE);

            assertSame(registry.profileContext(), context,
                    "a defined trust profile must yield the context carrying that profile's anchors");
        }

        @Test
        @DisplayName("an unbound profile fails config-invalid, naming the gateway key and the runtime key")
        void unboundProfileFailsFast() {
            GatewayException thrown = refusalFrom(TestTlsConfigurationRegistry.empty());

            String message = thrown.getMessage();
            assertTrue(message.contains("quarkus.tls." + PROFILE + ".trust-store"),
                    () -> "the diagnostic must name the concrete key that binds the profile, got: " + message);
        }

        @Test
        @DisplayName("a trust-all profile is refused through the shared guard, ahead of the anchor-free check")
        void trustAllProfileFailsFast() {
            GatewayException thrown = refusalFrom(TestTlsConfigurationRegistry.withTrustAll(PROFILE));

            assertSharedTrustAllRefusal(thrown.getMessage(), EGRESS_KEY + " names '" + PROFILE + "'",
                    "the client dialling through it would accept any certificate, so a machine on the path to "
                            + "the peer could impersonate it");
        }

        @Test
        @DisplayName("a bound but anchor-free profile fails rather than silently using default trust")
        void trustMaterialFreeProfileFailsFast() {
            GatewayException thrown = refusalFrom(TestTlsConfigurationRegistry.withoutTrustMaterial(PROFILE));

            String message = thrown.getMessage();
            assertTrue(message.contains("default trust store"),
                    () -> "the diagnostic must name the fallback being refused, got: " + message);
        }

        @Test
        @DisplayName("unloadable trust material fails config-invalid and reports the load failure")
        void unloadableTrustMaterialFailsFast() {
            GatewayException thrown = refusalFrom(TestTlsConfigurationRegistry.withBrokenMaterial(PROFILE));

            String message = thrown.getMessage();
            assertTrue(message.contains("could not be loaded"),
                    () -> "the diagnostic must report the load failure, not a missing profile, got: " + message);
        }

        /**
         * @param registry the registry shape under test
         * @return the refusal, already asserted to be {@code CONFIG_INVALID} naming the gateway key and
         *         the profile — the context every refusal on this entry point must carry
         */
        private GatewayException refusalFrom(TestTlsConfigurationRegistry registry) {
            JwksTrustProfileResolver resolver = new JwksTrustProfileResolver(registry);

            GatewayException thrown = assertThrows(GatewayException.class,
                    () -> resolver.resolveEgressProfile(EGRESS_KEY, PROFILE));

            assertEquals(EventType.CONFIG_INVALID, thrown.getEventType());
            String message = thrown.getMessage();
            assertTrue(message.contains(EGRESS_KEY) && message.contains(PROFILE),
                    () -> "the diagnostic must name the declaring gateway key and the profile, got: " + message);
            return thrown;
        }
    }
}
