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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Signature;
import java.time.Duration;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;


import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.cuioss.sheriff.gateway.bff.client.TestSigningKeys;
import de.cuioss.sheriff.gateway.config.model.EgressTlsConfig;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.IssuerConfig;
import de.cuioss.sheriff.gateway.config.model.TokenValidationConfig;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.events.GatewayException;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.ClosingTokenValidators;
import de.cuioss.sheriff.token.client.dpop.DpopProofGenerator;
import de.cuioss.sheriff.token.commons.error.TransportException;
import de.cuioss.sheriff.token.commons.events.SecurityEventCounter;
import de.cuioss.sheriff.token.commons.transport.EgressPolicy;
import de.cuioss.sheriff.token.commons.transport.HttpJwksLoaderConfig;
import de.cuioss.sheriff.token.commons.transport.JwksType;
import de.cuioss.sheriff.token.commons.transport.LoaderStatus;
import de.cuioss.sheriff.token.validation.TokenValidator;
import de.cuioss.sheriff.token.validation.domain.context.AccessTokenRequest;
import de.cuioss.sheriff.token.validation.domain.token.AccessTokenContent;
import de.cuioss.sheriff.token.validation.exception.TokenValidationException;
import de.cuioss.sheriff.token.validation.jwks.JwksLoader;
import de.cuioss.sheriff.token.validation.jwks.JwksLoaderFactory;
import de.cuioss.sheriff.token.validation.jwks.key.KeyInfo;
import de.cuioss.sheriff.token.validation.test.InMemoryKeyMaterialHandler;
import de.cuioss.sheriff.token.validation.test.TestTokenHolder;
import de.cuioss.sheriff.token.validation.test.generator.TestTokenGenerators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import jakarta.enterprise.inject.Disposes;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@EnableGeneratorController
@DisplayName("TokenValidatorProducer — builds the shared gateway validator from token_validation")
@Tag("isolated-fork")
class TokenValidatorProducerTest {

    /** Closes every validator a test assembles once that test is over. */
    @RegisterExtension
    static final ClosingTokenValidators VALIDATORS = new ClosingTokenValidators();

    private static final String ISSUER = "https://issuer.example";
    private static final String JWKS_URL = "https://issuer.example/jwks";

    @Test
    @DisplayName("fails config-invalid when no token_validation block is present")
    void failsWhenTokenValidationAbsent() {
        // Arrange
        TokenValidatorProducer producer = new TokenValidatorProducer(GatewayConfig.builder().version(1).build(),
                new JwksTrustProfileResolver(TestTlsConfigurationRegistry.empty()));

        // Act
        GatewayException thrown = assertThrows(GatewayException.class, producer::gatewayTokenValidator);

        // Assert
        assertEquals(EventType.CONFIG_INVALID, thrown.getEventType());
    }

    /**
     * The {@code audience} posture the producer resolves, asserted <em>behaviourally</em>.
     * <p>
     * The gateway's {@code audience} key is optional while token-sheriff requires an explicit choice
     * at build time, so {@code toValidationIssuer} either sets an expected audience or sets the
     * explicit opt-out. Neither choice is visible on the built {@link TokenValidator}, which exposes
     * no view of its issuer configs — so the posture is asserted by *validating a real token* through
     * the produced validator. That needs key material the validator can load without an IdP, which is
     * why these two cases use a {@code file} JWKS source seeded from the in-memory test key material
     * rather than the {@code http} source the surrounding cases use.
     */
    @Nested
    @DisplayName("audience posture — expected audience vs the explicit opt-out")
    class AudiencePosture {

        @TempDir
        Path jwksDir;

        @Test
        @DisplayName("a declared audience reaches the validator and refuses a token that does not carry it")
        void declaredAudienceIsEnforced() throws Exception {
            // Arrange — the declared audience is deliberately not one the generated token carries
            TestTokenHolder holder = TestTokenGenerators.accessTokens().next();
            TokenValidator declaringForeignAudience = fileIssuerValidator(holder, "an-audience-the-token-lacks");
            TokenValidator declaringOwnAudience =
                    fileIssuerValidator(holder, holder.getAudience().iterator().next());
            AccessTokenRequest request = AccessTokenRequest.of(holder.getRawToken());

            // Act + Assert — the declared audience is genuinely applied ...
            assertThrows(TokenValidationException.class,
                    () -> declaringForeignAudience.createAccessToken(request),
                    "a declared audience must reach the built validator and refuse a token without it");

            // ... and the matched control: the same token, key material and issuer pass once the
            // declared audience is one the token actually carries, so the refusal above is
            // attributable to the audience decision and not to the token or the key set.
            AccessTokenContent accepted = declaringOwnAudience.createAccessToken(request);
            assertEquals(holder.getAudience(), accepted.getAudience(),
                    "the accepted token carries exactly the audience the issuer declared");
        }

        @Test
        @DisplayName("an issuer configuring no audience disables audience validation rather than refusing the token")
        void audienceLessIssuerDisablesAudienceValidation() throws Exception {
            // Arrange — the same token and key material, this time with no audience declared at all
            TestTokenHolder holder = TestTokenGenerators.accessTokens().next();
            TokenValidator validator = fileIssuerValidator(holder, null);

            // Act
            AccessTokenContent content =
                    validator.createAccessToken(AccessTokenRequest.of(holder.getRawToken()));

            // Assert — the token validates although the producer declared no expected audience, which
            // is only possible because the audience-less branch sets the explicit opt-out. Without it
            // token-sheriff's IssuerConfig.build() refuses to build the issuer at all, so this is the
            // exact contrast with declaredAudienceIsEnforced above: swap the two arrange blocks and
            // both tests fail.
            assertEquals(holder.getAudience(), content.getAudience(),
                    "the token is admitted unchanged, audience claim included, with validation disabled");
        }

        /**
         * A producer whose single issuer loads its key set from an on-disk JWKS file, so validation
         * runs fully offline.
         *
         * @param holder   the generated token whose issuer identifier and key material are mirrored
         * @param audience the {@code audience} to declare, or {@code null} to declare none at all
         * @return the produced gateway validator
         * @throws IOException when the JWKS fixture cannot be written
         */
        private TokenValidator fileIssuerValidator(TestTokenHolder holder, @Nullable String audience)
                throws IOException {
            return offlineValidator(jwksDir, holder, audience);
        }
    }

    /**
     * The gateway's validator and a DPoP-bound access token.
     * <p>
     * Every access token the BFF obtains carries {@code cnf.jkt}, and the gateway validates it with no
     * DPoP proof at hand: at the code exchange, at every refresh and at every refresh decision the
     * token arrives from the identity provider or from the session, never from a client presenting a
     * proof. That works only while the gateway's issuers configure no DPoP validation. A later change
     * that configures it would end every session at its next refresh decision, with nothing at
     * assembly to say so — so the acceptance is pinned here, where that change turns a test red.
     */
    @Nested
    @DisplayName("sender-constrained access token — cnf.jkt is accepted without a DPoP proof")
    class SenderConstrainedAccessToken {

        private static final ObjectMapper JSON = new ObjectMapper();
        private static final Base64.Encoder BASE64_URL = Base64.getUrlEncoder().withoutPadding();
        private static final String RS256 = "RS256";

        @TempDir
        Path jwksDir;

        @Test
        @DisplayName("an access token carrying cnf.jkt validates although the request carries no DPoP header")
        void acceptsACnfCarryingAccessTokenWithoutAProof() throws Exception {
            TestTokenHolder holder = TestTokenGenerators.accessTokens().next();
            TokenValidator validator = offlineValidator(jwksDir, holder, null);
            String thumbprint = new DpopProofGenerator(TestSigningKeys.ecKeyPair(), "ES256").jkt();
            String bound = withConfirmation(holder, thumbprint);
            AccessTokenRequest withoutProof = AccessTokenRequest.of(bound);

            AccessTokenContent accepted = assertDoesNotThrow(() -> validator.createAccessToken(withoutProof),
                    "the gateway's issuers configure no DPoP validation, so a bound token needs no proof here");

            assertAll("the token that validated is the bound one, and the request carried no proof",
                    () -> assertEquals(bound, accepted.getRawToken()),
                    () -> assertEquals(thumbprint, claimsOf(bound).path("cnf").path("jkt").asText(),
                            "the validated token does carry the confirmation claim"),
                    () -> assertTrue(withoutProof.httpHeaders().isEmpty(), "no DPoP header was presented"));
        }

        /**
         * The control for the acceptance above: the same bound claims under the original token's
         * signature are refused, so the acceptance rests on a signature the validator verified and
         * not on a validator that accepts anything.
         */
        @Test
        @DisplayName("the same claims without a fresh signature are refused (matched control)")
        void refusesTheBoundClaimsUnderAStaleSignature() throws Exception {
            TestTokenHolder holder = TestTokenGenerators.accessTokens().next();
            TokenValidator validator = offlineValidator(jwksDir, holder, null);
            String[] original = holder.getRawToken().split("\\.");
            String[] bound = withConfirmation(holder,
                    new DpopProofGenerator(TestSigningKeys.ecKeyPair(), "ES256").jkt()).split("\\.");
            AccessTokenRequest forged = AccessTokenRequest.of(bound[0] + "." + bound[1] + "." + original[2]);

            assertThrows(TokenValidationException.class, () -> validator.createAccessToken(forged),
                    "a payload the signature does not cover must not validate");
        }

        /**
         * Re-issues the holder's access token with a {@code cnf} object naming {@code thumbprint}: the
         * header is kept, the claim is added to the payload, and the result is signed with the test
         * issuer's own key, so the token is one the validator's key set verifies. The test token
         * library renders a claim as a string or a list, never as an object, which is why the claim is
         * added here rather than through the holder.
         */
        private static String withConfirmation(TestTokenHolder holder, String thumbprint) throws Exception {
            String[] segments = holder.getRawToken().split("\\.");
            assertEquals(RS256, JSON.readTree(Base64.getUrlDecoder().decode(segments[0])).path("alg").asText(),
                    "this helper signs with SHA256withRSA; a holder signing another algorithm needs its own");
            ObjectNode claims = (ObjectNode) JSON.readTree(Base64.getUrlDecoder().decode(segments[1]));
            claims.putObject("cnf").put("jkt", thumbprint);
            String signingInput = segments[0] + "." + BASE64_URL.encodeToString(JSON.writeValueAsBytes(claims));
            Signature signer = Signature.getInstance("SHA256withRSA");
            signer.initSign(InMemoryKeyMaterialHandler.getPrivateKey(holder.getSigningAlgorithm(), holder.getKeyId()));
            signer.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            return signingInput + "." + BASE64_URL.encodeToString(signer.sign());
        }

        private static JsonNode claimsOf(String compactJws) throws IOException {
            return JSON.readTree(Base64.getUrlDecoder().decode(compactJws.split("\\.")[1]));
        }
    }

    /**
     * A validator whose single issuer loads its key set from an on-disk JWKS file seeded from the
     * in-memory test key material, so validation runs fully offline.
     *
     * @param jwksDir  the directory the JWKS fixture is written into
     * @param holder   the generated token whose issuer identifier and key material are mirrored
     * @param audience the {@code audience} to declare, or {@code null} to declare none at all
     * @return the produced gateway validator
     * @throws IOException when the JWKS fixture cannot be written
     */
    private static TokenValidator offlineValidator(Path jwksDir, TestTokenHolder holder, @Nullable String audience)
            throws IOException {
        Path jwks = Files.writeString(jwksDir.resolve("jwks-%s.json".formatted(audience)),
                InMemoryKeyMaterialHandler.createDefaultJwks());
        IssuerConfig.IssuerConfigBuilder issuer = IssuerConfig.builder()
                .name("primary")
                .issuer(holder.getIssuer())
                .jwks(IssuerConfig.Jwks.builder().source("file").file(jwks.toString()).build());
        if (audience != null) {
            issuer.audience(audience);
        }
        return VALIDATORS.register(producerFor(issuer.build()).gatewayTokenValidator());
    }

    @Test
    @DisplayName("fails config-invalid when an issuer declares no jwks source")
    void failsWhenIssuerHasNoJwks() {
        // Arrange
        TokenValidatorProducer producer = producerFor(IssuerConfig.builder()
                .name("primary")
                .issuer(ISSUER)
                .build());

        // Act
        GatewayException thrown = assertThrows(GatewayException.class, producer::gatewayTokenValidator);

        // Assert
        assertEquals(EventType.CONFIG_INVALID, thrown.getEventType());
    }

    /**
     * CWE-117: {@code issuers[].name} and {@code issuers[].jwks.tls_profile} are free-form strings the
     * schema constrains by type only, and a {@code CONFIG_INVALID} refusal is written to the boot log. Each
     * case plants a line feed in the configured value and asserts the refusal carries its six-character
     * {@code \}{@code u000A} escape and no raw line feed.
     */
    @Nested
    @DisplayName("escaped refusals — a configured issuer or profile name cannot forge a boot log line")
    class EscapedRefusals {

        private static final String FORGED_ISSUER_NAME = "primary\nApiSheriff-200 forged";
        private static final String ESCAPED_ISSUER_NAME = "primary\\u000AApiSheriff-200 forged";

        @Test
        @DisplayName("an issuer name carrying a line feed is escaped in the no-jwks refusal")
        void escapesTheIssuerNameInTheNoJwksRefusal() {
            TokenValidatorProducer producer = producerFor(IssuerConfig.builder()
                    .name(FORGED_ISSUER_NAME)
                    .issuer(ISSUER)
                    .build());

            GatewayException thrown = assertThrows(GatewayException.class, producer::gatewayTokenValidator);

            assertAll("the refusal names the issuer escaped",
                    () -> assertEquals(EventType.CONFIG_INVALID, thrown.getEventType()),
                    () -> assertTrue(thrown.getMessage().contains("Issuer '" + ESCAPED_ISSUER_NAME + "'"),
                            thrown.getMessage()),
                    () -> assertEquals(-1, thrown.getMessage().indexOf('\n'), "no raw line feed in the refusal"));
        }

        @Test
        @DisplayName("the issuer and the tls_profile are both escaped in the jwks_verify_hostname collision refusal")
        void escapesTheIssuerAndProfileInTheHostnameCollisionRefusal() {
            IssuerConfig issuer = IssuerConfig.builder()
                    .name(FORGED_ISSUER_NAME)
                    .issuer(ISSUER)
                    .jwks(IssuerConfig.Jwks.builder().source("http").url(JWKS_URL)
                            .tlsProfile("pinned\nApiSheriff-201 forged").build())
                    .build();
            GatewayConfig config = GatewayConfig.builder()
                    .version(1)
                    .egressTls(new EgressTlsConfig(true, false, null, true, null))
                    .tokenValidation(new TokenValidationConfig(List.of(issuer)))
                    .build();
            TokenValidatorProducer producer = new TokenValidatorProducer(config,
                    new JwksTrustProfileResolver(TestTlsConfigurationRegistry.empty()));

            GatewayException thrown = assertThrows(GatewayException.class, producer::gatewayTokenValidator);

            assertAll("the refusal names the issuer and the profile escaped",
                    () -> assertEquals(EventType.CONFIG_INVALID, thrown.getEventType()),
                    () -> assertTrue(thrown.getMessage().contains("Issuer '" + ESCAPED_ISSUER_NAME + "'"),
                            thrown.getMessage()),
                    () -> assertTrue(thrown.getMessage().contains(
                            "jwks.tls_profile 'pinned\\u000AApiSheriff-201 forged'"), thrown.getMessage()),
                    () -> assertEquals(-1, thrown.getMessage().indexOf('\n'), "no raw line feed in the refusal"));
        }
    }

    /**
     * Covers the three unusable jwks-source shapes that must all fail config-invalid:
     * an {@code http} source without a url, a {@code file} source without a file path,
     * and a source that is not supported at all.
     */
    @ParameterizedTest(name = "jwks source ''{0}''")
    @ValueSource(strings = {"http", "file", "ldap"})
    @DisplayName("fails config-invalid when a jwks source is incomplete or unsupported")
    void failsForUnusableJwksSource(String source) {
        // Arrange
        TokenValidatorProducer producer = producerFor(IssuerConfig.builder()
                .name("primary")
                .issuer(ISSUER)
                .jwks(IssuerConfig.Jwks.builder().source(source).build())
                .build());

        // Act
        GatewayException thrown = assertThrows(GatewayException.class, producer::gatewayTokenValidator);

        // Assert
        assertEquals(EventType.CONFIG_INVALID, thrown.getEventType());
    }

    /**
     * The issuer's SSRF egress allowance, asserted behaviourally through
     * {@link EgressPolicy#check(URI)} — never by equality, because {@link EgressPolicy}'s equality
     * does not carry the host allowlist, so every policy compares equal to
     * {@link EgressPolicy#secureDefault()} whatever it exempts.
     * <p>
     * An absent or empty list derives the single host of {@code jwks.url}; a non-empty list is
     * authoritative and never merged with that derived host.
     */
    @Nested
    @DisplayName("jwks.allowed_egress_hosts — SSRF egress allowlist, derived from jwks.url unless declared")
    class AllowedEgressHosts {

        /**
         * Resolves to 127.0.0.1 from the hosts file, so the loopback branch of
         * {@link EgressPolicy}'s address check fires deterministically without a DNS
         * lookup. An unresolvable name would be waved through (the policy fails open on
         * {@code UnknownHostException}) and would therefore prove nothing.
         */
        private static final String BLOCKED_HOST = "localhost";
        private static final String BLOCKED_JWKS_URL = "https://localhost:8443/jwks";
        private static final URI BLOCKED_JWKS_URI = URI.create(BLOCKED_JWKS_URL);

        @Test
        @DisplayName("omitting the field derives the jwks.url host — a private-address JWKS host is admitted")
        void omittedFieldDerivesTheJwksUrlHost() {
            // Arrange — two http issuers that say nothing about egress, differing only in the jwks.url
            // host: the one under test points at the loopback-resolving host, the control does not
            IssuerConfig.Jwks derivingLoopback = IssuerConfig.Jwks.builder()
                    .source("http")
                    .url(BLOCKED_JWKS_URL)
                    .build();
            IssuerConfig.Jwks derivingElsewhere = IssuerConfig.Jwks.builder()
                    .source("http")
                    .url(JWKS_URL)
                    .build();

            // Act
            EgressPolicy derived = egressPolicyFor(derivingLoopback);
            EgressPolicy control = egressPolicyFor(derivingElsewhere);

            // Assert — the jwks.url host is exempted ...
            assertDoesNotThrow(() -> derived.check(BLOCKED_JWKS_URI),
                    "an absent allowed_egress_hosts must exempt the host of the issuer's own jwks.url");
            // ... and the matched control attributes that admission to the derived host rather than to
            // an inert guard: a jwks.url on another host still refuses the loopback-resolving host
            assertThrows(TransportException.class, () -> control.check(BLOCKED_JWKS_URI),
                    "the derived allowance must exempt only the jwks.url host, not every host");
        }

        @Test
        @DisplayName("an empty list derives the jwks.url host exactly like an omitted one — it is not a wildcard")
        void emptyListDerivesTheJwksUrlHost() {
            // Arrange — the field is present but carries no entries, on the same two jwks.url hosts
            IssuerConfig.Jwks derivingLoopback = IssuerConfig.Jwks.builder()
                    .source("http")
                    .url(BLOCKED_JWKS_URL)
                    .allowedEgressHosts(List.of())
                    .build();
            IssuerConfig.Jwks derivingElsewhere = IssuerConfig.Jwks.builder()
                    .source("http")
                    .url(JWKS_URL)
                    .allowedEgressHosts(List.of())
                    .build();

            // Act
            EgressPolicy derived = egressPolicyFor(derivingLoopback);
            EgressPolicy control = egressPolicyFor(derivingElsewhere);

            // Assert
            assertDoesNotThrow(() -> derived.check(BLOCKED_JWKS_URI),
                    "an empty allowed_egress_hosts must exempt the host of the issuer's own jwks.url");
            assertThrows(TransportException.class, () -> control.check(BLOCKED_JWKS_URI),
                    "an empty allowlist must not exempt a host other than the jwks.url host");
        }

        @Test
        @DisplayName("an explicit list is authoritative — the jwks.url host is never merged into it")
        void explicitListWinsOverTheDerivedHost() {
            // Arrange — the jwks.url names the loopback-resolving host, the declared list another host
            IssuerConfig.Jwks jwks = IssuerConfig.Jwks.builder()
                    .source("http")
                    .url(BLOCKED_JWKS_URL)
                    .allowedEgressHosts(List.of("some-other-idp.internal"))
                    .build();

            // Act
            EgressPolicy policy = egressPolicyFor(jwks);

            // Assert — a merge of the derived host into the declared list would admit it here
            assertThrows(TransportException.class, () -> policy.check(BLOCKED_JWKS_URI),
                    "a non-empty allowed_egress_hosts must not also exempt the jwks.url host");
        }

        /**
         * A {@code jwks.url} the derivation cannot take a host from: no authority at all, a scheme
         * without one, and an authority that does not parse as a URI.
         */
        @ParameterizedTest(name = "jwks.url ''{0}''")
        @ValueSource(strings = {"https:///jwks", "file:/jwks", "https://idp example/jwks"})
        @DisplayName("a jwks.url without a host fails config-invalid at assembly, naming the issuer but not the url")
        void urlWithoutHostFailsAtAssembly(String url) {
            // Arrange — no list declared, so the allowance has to be derived from the url
            TokenValidatorProducer producer = producerFor(IssuerConfig.builder()
                    .name("hostless-issuer")
                    .issuer(ISSUER)
                    .jwks(IssuerConfig.Jwks.builder().source("http").url(url).build())
                    .build());

            // Act
            GatewayException thrown = assertThrows(GatewayException.class, producer::gatewayTokenValidator);

            // Assert
            assertEquals(EventType.CONFIG_INVALID, thrown.getEventType());
            String message = thrown.getMessage();
            assertTrue(message.contains("hostless-issuer"),
                    "the refusal must name the offending issuer: " + message);
            assertTrue(message.contains("jwks.url"), "the refusal must name the key: " + message);
            assertFalse(message.contains(url), "the refusal must not echo the raw url: " + message);
        }

        @Test
        @DisplayName("the same issuer with a hosted jwks.url assembles (matched control)")
        void urlWithHostAssembles() {
            // Arrange — identical to the hostless case above except that the url names a host, so that
            // refusal is attributable to the missing host and not to the issuer or the derivation path
            TokenValidatorProducer producer = producerFor(IssuerConfig.builder()
                    .name("hostless-issuer")
                    .issuer(ISSUER)
                    .jwks(IssuerConfig.Jwks.builder().source("http").url(JWKS_URL).build())
                    .build());

            // Act & Assert
            assertDoesNotThrow(() -> VALIDATORS.register(producer.gatewayTokenValidator()),
                    "a jwks.url naming a host derives its allowance and assembles");
        }

        @Test
        @DisplayName("a listed host is exempted from the egress check")
        void listedHostIsExempted() {
            // Arrange — the trusted IdP host is named explicitly
            IssuerConfig.Jwks jwks = IssuerConfig.Jwks.builder()
                    .source("http")
                    .url(JWKS_URL)
                    .allowedEgressHosts(List.of(BLOCKED_HOST))
                    .build();

            // Act
            EgressPolicy policy = egressPolicyFor(jwks);

            // Assert
            assertDoesNotThrow(() -> policy.check(BLOCKED_JWKS_URI),
                    "the host named in allowed_egress_hosts must be reachable");
        }

        @Test
        @DisplayName("the exemption is host-exact — an unrelated entry does not widen egress for another host")
        void exemptionIsScopedToTheListedHost() {
            // Arrange — a different host is allowlisted than the one being checked
            IssuerConfig.Jwks jwks = IssuerConfig.Jwks.builder()
                    .source("http")
                    .url(JWKS_URL)
                    .allowedEgressHosts(List.of("some-other-idp.internal"))
                    .build();

            // Act
            EgressPolicy policy = egressPolicyFor(jwks);

            // Assert
            assertThrows(TransportException.class, () -> policy.check(BLOCKED_JWKS_URI),
                    "allowlisting one host must not exempt any other host");
        }

        @Test
        @DisplayName("several trusted hosts can be allowlisted independently")
        void severalHostsAreAllowlisted() {
            // Arrange
            IssuerConfig.Jwks jwks = IssuerConfig.Jwks.builder()
                    .source("http")
                    .url(JWKS_URL)
                    .allowedEgressHosts(List.of("some-other-idp.internal", BLOCKED_HOST))
                    .build();

            // Act
            EgressPolicy policy = egressPolicyFor(jwks);

            // Assert
            assertDoesNotThrow(() -> policy.check(BLOCKED_JWKS_URI),
                    "every entry in allowed_egress_hosts must be applied, not just the first");
        }

        /**
         * The built {@link TokenValidator} exposes no view of its issuer configs, so the last hop of
         * the assembly is asserted at the producer's own {@code toHttpJwksLoaderConfig} seam driven
         * with the very issuer the public entry point consumed. Driving
         * {@link TokenValidatorProducer#gatewayTokenValidator()} first is what proves the allowlist
         * does not abort the whole-graph assembly; the policy assertions are what prove it survived
         * rather than being silently replaced by the allowance derived from {@code jwks.url}.
         */
        @Test
        @DisplayName("the allowlist is carried through the full producer path, not only the seam")
        void allowlistSurvivesTheProducerPath() {
            // Arrange — a declared allowlist, and the matched control that differs from it in exactly
            // one respect: the absence of that declaration
            IssuerConfig.Jwks declaringAllowlist = IssuerConfig.Jwks.builder()
                    .source("http")
                    .url(JWKS_URL)
                    .allowedEgressHosts(List.of(BLOCKED_HOST))
                    .build();
            IssuerConfig.Jwks declaringNothing = IssuerConfig.Jwks.builder()
                    .source("http")
                    .url(JWKS_URL)
                    .build();

            // Act — both policies come from the public producer entry point, not from the seam alone
            EgressPolicy withAllowlist = producerPathEgressPolicy(declaringAllowlist);
            EgressPolicy withoutAllowlist = producerPathEgressPolicy(declaringNothing);

            // Assert — the declared allowlist survived the assembly ...
            assertDoesNotThrow(() -> withAllowlist.check(BLOCKED_JWKS_URI),
                    "the allowlisted host must be reachable through the policy the producer path builds");

            // ... and the admission is attributable to the allowlist rather than to an inert guard:
            // once the allowlist is gone, the allowance is derived from the jwks.url host
            // (issuer.example), and the same path refuses the checked host. Asserting the policy is not
            // EgressPolicy.secureDefault() would NOT do this job — EgressPolicy's equality does not
            // carry the host allowlist, so an allowlisted policy compares equal to the secure default.
            assertThrows(TransportException.class, () -> withoutAllowlist.check(BLOCKED_JWKS_URI),
                    "without the declared allowlist the same producer path must exempt only the jwks.url "
                            + "host, not the checked one");
        }

        private static EgressPolicy egressPolicyFor(IssuerConfig.Jwks jwks) {
            IssuerConfig issuer = IssuerConfig.builder().name("primary").issuer(ISSUER)
                    .jwks(jwks).build();
            return producerFor(issuer).toHttpJwksLoaderConfig(issuer, jwks).getEgressPolicy();
        }

        /**
         * The egress policy reached through the <em>full</em> producer path: unlike
         * {@link #egressPolicyFor(IssuerConfig.Jwks)} this drives
         * {@link TokenValidatorProducer#gatewayTokenValidator()} first, so a declaration that aborted
         * the whole-graph assembly could never reach the seam the policy is read from.
         *
         * @param jwks the jwks block whose egress declaration is under test
         * @return the egress policy the public producer entry point ends up with
         */
        private static EgressPolicy producerPathEgressPolicy(IssuerConfig.Jwks jwks) {
            IssuerConfig issuer = IssuerConfig.builder()
                    .name("benchmark-keycloak")
                    .issuer(ISSUER)
                    .jwks(jwks)
                    .build();
            TokenValidatorProducer producer = producerFor(issuer);
            VALIDATORS.register(producer.gatewayTokenValidator());
            return producer.toHttpJwksLoaderConfig(issuer, jwks).getEgressPolicy();
        }
    }

    @Nested
    @DisplayName("jwks.tls_profile — logical trust profile for the JWKS client")
    class TlsProfile {

        private static final String PROFILE = "corporate-idp";

        @Test
        @DisplayName("omitting the field keeps default trust — the profile's anchors are not applied")
        void omittedProfileKeepsDefaultTrust() {
            // Arrange — the profile IS defined, but this issuer does not name it
            TestTlsConfigurationRegistry registry = TestTlsConfigurationRegistry.with(PROFILE);
            IssuerConfig.Jwks jwks = IssuerConfig.Jwks.builder()
                    .source("http")
                    .url(JWKS_URL)
                    .build();
            IssuerConfig issuer = issuerWith(jwks);

            // Act
            HttpJwksLoaderConfig config = producerFor(issuer, registry).toHttpJwksLoaderConfig(issuer, jwks);

            // Assert — an absent tls_profile must leave the client on whatever trust it had before
            // the feature existed. Asserting identity (not nullness) is deliberate: the JWKS client
            // fabricates its own default context, so a null check would prove nothing.
            assertNotSame(registry.profileContext(), config.getHttpHandler().getSslContext(),
                    "an absent tls_profile must not apply any profile's trust anchors");
        }

        @Test
        @DisplayName("an absent tls_profile never consults the resolver at all")
        void omittedProfileNeverConsultsTheResolver() {
            // Arrange — a resolver whose registry would fail any lookup
            IssuerConfig.Jwks jwks = IssuerConfig.Jwks.builder()
                    .source("http")
                    .url(JWKS_URL)
                    .build();
            IssuerConfig issuer = issuerWith(jwks);

            // Act & Assert — reaching the resolver would throw, so completing proves it was skipped
            assertDoesNotThrow(() -> producerFor(issuer, TestTlsConfigurationRegistry.empty())
                            .toHttpJwksLoaderConfig(issuer, jwks),
                    "an absent tls_profile must short-circuit before the mapping seam");
        }

        @Test
        @DisplayName("a named profile is resolved and applied to the JWKS client")
        void namedProfileIsApplied() {
            // Arrange
            IssuerConfig.Jwks jwks = IssuerConfig.Jwks.builder()
                    .source("http")
                    .url(JWKS_URL)
                    .tlsProfile(PROFILE)
                    .build();
            IssuerConfig issuer = issuerWith(jwks);

            // Act
            TestTlsConfigurationRegistry registry = TestTlsConfigurationRegistry.with(PROFILE);
            HttpJwksLoaderConfig config = producerFor(issuer, registry).toHttpJwksLoaderConfig(issuer, jwks);

            // Assert — the exact context the profile resolved to reaches the JWKS client
            assertSame(registry.profileContext(), config.getHttpHandler().getSslContext(),
                    "a named tls_profile must put its own trust anchors on the JWKS client");
        }

        @Test
        @DisplayName("an unresolvable profile fails the whole producer path rather than degrading")
        void unresolvableProfileFailsTheProducer() {
            // Arrange — the profile is named but the deployment bound nothing
            IssuerConfig issuer = issuerWith(IssuerConfig.Jwks.builder()
                    .source("http")
                    .url(JWKS_URL)
                    .tlsProfile(PROFILE)
                    .build());

            // Act
            TokenValidatorProducer producer = producerFor(issuer, TestTlsConfigurationRegistry.empty());
            GatewayException thrown = assertThrows(GatewayException.class, producer::gatewayTokenValidator);

            // Assert — the failure surfaces at validator assembly, which boot forces, so the
            // gateway refuses to start instead of silently validating against default trust
            assertEquals(EventType.CONFIG_INVALID, thrown.getEventType());
        }

        @Test
        @DisplayName("tls_profile and allowed_egress_hosts apply together on one issuer")
        void profileAndEgressAllowlistCombine() {
            // Arrange — the real deployment shape: a private-network IdP behind an internal CA, with
            // its egress allowance pinned by an explicit list and its anchors named by a trust profile
            IssuerConfig.Jwks jwks = IssuerConfig.Jwks.builder()
                    .source("http")
                    .url("https://localhost:8443/jwks")
                    .allowedEgressHosts(List.of("localhost"))
                    .tlsProfile(PROFILE)
                    .build();
            IssuerConfig issuer = issuerWith(jwks);

            // Act
            TestTlsConfigurationRegistry registry = TestTlsConfigurationRegistry.with(PROFILE);
            HttpJwksLoaderConfig config = producerFor(issuer, registry).toHttpJwksLoaderConfig(issuer, jwks);

            // Assert — the two knobs are independent; applying one must not drop the other
            assertSame(registry.profileContext(), config.getHttpHandler().getSslContext(),
                    "the trust profile must survive alongside the egress allowlist");
            assertDoesNotThrow(() -> config.getEgressPolicy().check(URI.create("https://localhost:8443/jwks")),
                    "the egress allowlist must survive alongside the trust profile");
        }

        private static IssuerConfig issuerWith(IssuerConfig.Jwks jwks) {
            return IssuerConfig.builder().name("corporate").issuer(ISSUER).jwks(jwks).build();
        }
    }

    /**
     * The {@code egress_tls.jwks_verify_hostname} reader, asserted <em>behaviourally</em> against a
     * real TLS dial.
     * <p>
     * <strong>Why a real server rather than a seam assertion.</strong> The flag reaches token-sheriff
     * through {@code HttpJwksLoaderConfigBuilder#verifyHostname(boolean)} and is not readable back off
     * the built {@link HttpJwksLoaderConfig} — and even if it were, a getter assertion would prove the
     * value was <em>carried</em>, never that it <em>acts</em>. That distinction is the whole subject of
     * {@code doc/development/declared-limit-assertion-coverage.adoc}: this key was declared, bindable
     * and schema-valid for a whole release while no production code read it, and every visible signal
     * agreed it was fine. So the assertion here is a dial against
     * {@link SanMismatchedJwksServer}, whose certificate is trusted but names the wrong host.
     * <p>
     * <strong>The falsification check.</strong> Deleting the {@code .verifyHostname(verify)} call from
     * {@link TokenValidatorProducer#toHttpJwksLoaderConfig} must turn
     * {@link #hostnameVerificationGatesTheJwksFetch()}'s negative leg red — token-sheriff's own
     * default verifies, so without the call the strict leg would keep failing for the right reason and
     * the test would be vacuous only if the DEFAULT changed. It is the relaxed leg that is
     * load-bearing: with no {@code verifyHostname} call at all it fails, which is what makes this pair
     * evidence about the reader rather than about token-sheriff's default.
     */
    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @DisplayName("egress_tls.jwks_verify_hostname — hostname matching on the JWKS back-channel")
    class JwksVerifyHostname {

        private static final String PROFILE = "corporate-idp";

        /**
         * The offline issuer's name, chosen so it is <em>not</em> a substring of {@link #PROFILE}.
         * The boot refusal interpolates the issuer name and the profile into one message, so an
         * issuer named {@code corporate} would let the issuer-name assertion in
         * {@link #relaxedHostnameWithTlsProfileIsRefusedAtBoot()} pass on the {@code corporate-idp}
         * substring alone — green even if the issuer name were dropped from the message entirely.
         */
        private static final String COLLIDING_ISSUER_NAME = "colliding-issuer";

        private Path fixtureDir;
        private SanMismatchedJwksServer server;
        private TestTokenHolder holder;

        @BeforeAll
        void startFixtureServer() throws Exception {
            // One holder for every case below, so the two legs of the matched control share not just
            // the same server and certificate but the same issuer identifier and the same key set.
            holder = TestTokenGenerators.accessTokens().next();
            fixtureDir = Files.createTempDirectory("san-mismatched-jwks");
            server = SanMismatchedJwksServer.start(fixtureDir,
                    InMemoryKeyMaterialHandler.createDefaultJwks());
        }

        @AfterAll
        void stopFixtureServer() throws IOException {
            if (server != null) {
                server.close();
            }
            if (fixtureDir != null) {
                try (Stream<Path> entries = Files.walk(fixtureDir)) {
                    entries.sorted(Comparator.reverseOrder()).forEach(TokenValidatorProducerTest::deleteQuietly);
                }
            }
        }

        @Test
        @DisplayName("the flag decides a real dial: verifying refuses the SAN-mismatched JWKS host, relaxed accepts it")
        void hostnameVerificationGatesTheJwksFetch() {
            // Arrange — one server, one certificate, one issuer, one key set. The two validators differ
            // in exactly one respect: the value of egress_tls.jwks_verify_hostname.
            TokenValidator verifying = fixtureValidator(new EgressTlsConfig(true, true, null, true, null));
            TokenValidator relaxed = fixtureValidator(new EgressTlsConfig(true, false, null, true, null));
            AccessTokenRequest request = AccessTokenRequest.of(holder.getRawToken());

            // Act & Assert — the negative leg: chain trust succeeds (the fixture's root is a JVM trust
            // anchor), so the ONLY thing left to fail on is the dialled 127.0.0.1 not being named by
            // the certificate.
            assertThrows(TokenValidationException.class, () -> verifying.createAccessToken(request),
                    "with jwks_verify_hostname true the JWKS fetch must fail against a certificate that "
                            + "does not name the dialled host");

            // ... and the matched positive control: the same server, the same certificate, the same
            // issuer and the same key material succeed once the flag is false. That is what makes the
            // refusal above attributable to hostname matching rather than to trust, egress, the JWKS
            // document or the token.
            AccessTokenContent accepted = assertDoesNotThrow(() -> relaxed.createAccessToken(request),
                    "with jwks_verify_hostname false the same dial must succeed — the relaxation is "
                            + "hostname matching only, and every other input is identical");
            assertEquals(holder.getAudience(), accepted.getAudience(),
                    "the token validated against keys fetched over the relaxed dial");
        }

        @Test
        @DisplayName("an omitted egress_tls block resolves to true, not to Jackson's primitive false")
        void omittedBlockVerifiesHostname() {
            // Arrange — no egress_tls block at all, which is what a gateway.yaml that never mentions
            // egress TLS produces. The producer must read EgressTlsConfig.defaults() here; reading the
            // primitive default instead would silently relax the JWKS leg for every such document.
            TokenValidator omitted = fixtureValidator(null);
            TokenValidator relaxed = fixtureValidator(new EgressTlsConfig(true, false, null, true, null));
            AccessTokenRequest request = AccessTokenRequest.of(holder.getRawToken());

            // Act & Assert — the absent block behaves exactly like an explicit true ...
            assertThrows(TokenValidationException.class, () -> omitted.createAccessToken(request),
                    "an absent egress_tls block must verify the hostname, not silently relax it");

            // ... and the control proves the refusal is the flag's doing and not an unreachable server:
            // the same dial succeeds under an explicit false.
            assertDoesNotThrow(() -> relaxed.createAccessToken(request),
                    "the control must reach the same server, or the assertion above proves nothing "
                            + "about the omitted block");
        }

        @Test
        @DisplayName("with the flag false an UNTRUSTED JWKS chain is still refused — the relaxation is not a TLS disable")
        void relaxedHostnameStillRefusesAnUntrustedChain() throws Exception {
            // Arrange — the inverse fixture: its certificate NAMES the dialled address, so hostname
            // matching cannot be what refuses this dial, and its root is never installed as an anchor.
            // "Verification off" is the phrase operators reach for and is broader than what the key
            // does; this is the leg that would refute that reading if the two mechanisms were coupled.
            try (SanMismatchedJwksServer untrusted =
                         SanMismatchedJwksServer.startUntrusted(InMemoryKeyMaterialHandler.createDefaultJwks())) {
                IssuerConfig issuer = IssuerConfig.builder()
                        .name("untrusted-chain")
                        .issuer(holder.getIssuer())
                        .jwks(IssuerConfig.Jwks.builder()
                                .source("http")
                                .url(untrusted.jwksUrl())
                                .allowedEgressHosts(List.of(SanMismatchedJwksServer.dialledHost()))
                                .build())
                        .build();
                TokenValidator relaxed = VALIDATORS.register(producerWith(
                        new EgressTlsConfig(true, false, null, true, null), issuer,
                        TestTlsConfigurationRegistry.empty()).gatewayTokenValidator());
                // Built outside the lambda so the assertion below can only be satisfied by
                // createAccessToken throwing — request construction is not the subject here.
                AccessTokenRequest request = AccessTokenRequest.of(holder.getRawToken());

                // Act & Assert — chain trust is a separate mechanism and the flag does not reach it.
                assertThrows(TokenValidationException.class,
                        () -> relaxed.createAccessToken(request),
                        "jwks_verify_hostname false must relax hostname matching ONLY — a JWKS endpoint "
                                + "whose certificate does not chain to a trusted anchor must still be "
                                + "refused, or the key is a general TLS disable rather than the narrow "
                                + "relaxation it is documented as");
            }
        }

        @Test
        @DisplayName("jwks_verify_hostname false collides with a per-issuer jwks.tls_profile and is refused at boot")
        void relaxedHostnameWithTlsProfileIsRefusedAtBoot() {
            // Arrange — an issuer naming a profile the deployment DOES define, so the refusal cannot be
            // confused with the unresolvable-profile refusal next door. No dial happens on this path.
            IssuerConfig withProfile = offlineIssuer(IssuerConfig.Jwks.builder()
                    .source("http")
                    .url(JWKS_URL)
                    .tlsProfile(PROFILE)
                    .build());
            TokenValidatorProducer producer = producerWith(new EgressTlsConfig(true, false, null, true, null),
                    withProfile, TestTlsConfigurationRegistry.with(PROFILE));

            // Act
            GatewayException thrown = assertThrows(GatewayException.class, producer::gatewayTokenValidator);

            // Assert — a configuration error naming both keys and the issuer, raised by the gateway
            // ahead of token-sheriff's own IllegalArgumentException from build(). Asserting only the
            // event type would not distinguish this from any other CONFIG_INVALID on the same path.
            assertEquals(EventType.CONFIG_INVALID, thrown.getEventType());
            String message = thrown.getMessage();
            assertTrue(message.contains("jwks.tls_profile") && message.contains(PROFILE),
                    "the refusal must name the colliding per-issuer key and the profile: " + message);
            assertTrue(message.contains("egress_tls.jwks_verify_hostname"),
                    "the refusal must name the global key that collided: " + message);
            assertTrue(message.contains(COLLIDING_ISSUER_NAME),
                    "the refusal must name the offending issuer so an operator can find it: " + message);
        }

        @Test
        @DisplayName("the same false flag without a tls_profile assembles cleanly (matched control)")
        void relaxedHostnameWithoutTlsProfileAssembles() {
            // Arrange — identical to the case above in every respect except the one key under test, so
            // the refusal there is attributable to the collision rather than to the false flag itself.
            IssuerConfig withoutProfile = offlineIssuer(IssuerConfig.Jwks.builder()
                    .source("http")
                    .url(JWKS_URL)
                    .build());
            TokenValidatorProducer producer = producerWith(new EgressTlsConfig(true, false, null, true, null),
                    withoutProfile, TestTlsConfigurationRegistry.with(PROFILE));

            // Act & Assert
            assertDoesNotThrow(() -> VALIDATORS.register(producer.gatewayTokenValidator()),
                    "jwks_verify_hostname false is a legitimate posture on its own; only the collision "
                            + "with a per-issuer tls_profile is refused");
        }

        @Test
        @DisplayName("with no allowed_egress_hosts the relaxed dial succeeds through the allowance derived from jwks.url")
        void derivedAllowanceReachesTheRelaxedDial() {
            // Arrange — the relaxed-dial acceptance of the case above, minus the declared list: the
            // loopback JWKS host is now reachable only because it is derived from the issuer's jwks.url
            TokenValidator derived = fixtureValidator(new EgressTlsConfig(true, false, null, true, null), List.of());
            AccessTokenRequest request = AccessTokenRequest.of(holder.getRawToken());

            // Act
            AccessTokenContent accepted = assertDoesNotThrow(() -> derived.createAccessToken(request),
                    "with no allowed_egress_hosts the jwks.url host must be exempted from the SSRF egress "
                            + "guard, or the loopback dial never reaches the handshake");

            // Assert
            assertEquals(holder.getAudience(), accepted.getAudience(),
                    "the token validated against keys fetched through the derived egress allowance");
        }

        @Test
        @DisplayName("an explicit list naming another host refuses the dial the derived allowance would admit")
        void explicitListNamingAnotherHostRefusesTheDial() {
            // Arrange — the same server, token and relaxed flag as the relaxed-dial acceptance in
            // hostnameVerificationGatesTheJwksFetch, which is this case's matched control. The single
            // difference is the declared list, which does not name the dialled host.
            TokenValidator mismatched = fixtureValidator(new EgressTlsConfig(true, false, null, true, null),
                    List.of("some-other-idp.internal"));
            TokenValidator control = fixtureValidator(new EgressTlsConfig(true, false, null, true, null));
            AccessTokenRequest request = AccessTokenRequest.of(holder.getRawToken());

            // Act & Assert — an explicit list is authoritative: merging the derived jwks.url host into
            // it would let this dial through
            assertThrows(TokenValidationException.class, () -> mismatched.createAccessToken(request),
                    "a non-empty allowed_egress_hosts that does not name the jwks.url host must keep the "
                            + "SSRF egress guard refusing it");
            assertDoesNotThrow(() -> control.createAccessToken(request),
                    "the matched control must reach the same server, or the refusal above proves nothing "
                            + "about the declared list");
        }

        /**
         * A validator whose single issuer fetches its keys from the SAN-mismatched fixture server and
         * declares the dialled host explicitly.
         *
         * @param egressTls the global block to bind, or {@code null} to declare none at all
         * @return the produced gateway validator
         */
        private TokenValidator fixtureValidator(@Nullable EgressTlsConfig egressTls) {
            // Named explicitly, although the allowance derived from jwks.url would yield the same host:
            // these legs are about hostname verification, and an explicit entry keeps them independent
            // of the derivation, which derivedAllowanceReachesTheRelaxedDial covers on its own.
            return fixtureValidator(egressTls, List.of(SanMismatchedJwksServer.dialledHost()));
        }

        /**
         * A validator whose single issuer fetches its keys from the SAN-mismatched fixture server.
         *
         * @param egressTls          the global block to bind, or {@code null} to declare none at all
         * @param allowedEgressHosts the issuer's declared allowlist; empty derives the jwks.url host
         * @return the produced gateway validator
         */
        private TokenValidator fixtureValidator(@Nullable EgressTlsConfig egressTls, List<String> allowedEgressHosts) {
            IssuerConfig issuer = IssuerConfig.builder()
                    .name("san-mismatch")
                    .issuer(holder.getIssuer())
                    .jwks(IssuerConfig.Jwks.builder()
                            .source("http")
                            .url(server.jwksUrl())
                            .allowedEgressHosts(allowedEgressHosts)
                            .build())
                    .build();
            return VALIDATORS.register(producerWith(egressTls, issuer, TestTlsConfigurationRegistry.empty())
                    .gatewayTokenValidator());
        }

        private IssuerConfig offlineIssuer(IssuerConfig.Jwks jwks) {
            return IssuerConfig.builder().name(COLLIDING_ISSUER_NAME).issuer(ISSUER).jwks(jwks).build();
        }

        private TokenValidatorProducer producerWith(@Nullable EgressTlsConfig egressTls, IssuerConfig issuer,
                TestTlsConfigurationRegistry registry) {
            GatewayConfig config = GatewayConfig.builder()
                    .version(1)
                    .tokenValidation(new TokenValidationConfig(List.of(issuer)))
                    .egressTls(egressTls)
                    .build();
            return new TokenValidatorProducer(config, new JwksTrustProfileResolver(registry));
        }
    }

    /**
     * The three JWKS refresh keys, each asserted to <em>act</em> and not merely to parse: every case
     * pairs a declaration with a matched control that differs only in the absence of that key, and the
     * two report different effective values. Deleting the pass-through line a case covers in
     * {@link TokenValidatorProducer} makes the declared leg report the control's value and turns that
     * case red.
     */
    @Nested
    @DisplayName("jwks refresh cadence — each key reaches the loader it configures")
    class JwksRefreshCadence {

        /** The token library's own defaults, which an omitted key must leave in effect. */
        private static final int LIBRARY_REFRESH_INTERVAL_SECONDS = 600;
        private static final Duration LIBRARY_KEY_ROTATION_GRACE_PERIOD = Duration.ofSeconds(300);

        @Test
        @DisplayName("refresh_interval_seconds is the library loader's refresh interval; omitted keeps 600")
        void refreshIntervalReachesTheLibraryConfig() {
            // Arrange
            IssuerConfig.Jwks declaring = httpJwks().refreshIntervalSeconds(120).build();
            IssuerConfig.Jwks omitting = httpJwks().build();

            // Act
            int declared = loaderConfigFor(declaring).getRefreshIntervalSeconds();
            int control = loaderConfigFor(omitting).getRefreshIntervalSeconds();

            // Assert
            assertEquals(120, declared, "a declared refresh_interval_seconds must reach the library loader");
            assertEquals(LIBRARY_REFRESH_INTERVAL_SECONDS, control,
                    "an omitted refresh_interval_seconds must keep the library default");
        }

        @Test
        @DisplayName("key_rotation_grace_period_seconds is the library loader's grace period; omitted keeps the default")
        void gracePeriodReachesTheLibraryConfig() {
            // Arrange
            IssuerConfig.Jwks declaring = httpJwks().keyRotationGracePeriodSeconds(45).build();
            IssuerConfig.Jwks omitting = httpJwks().build();

            // Act
            Duration declared = loaderConfigFor(declaring).getKeyRotationGracePeriod();
            Duration control = loaderConfigFor(omitting).getKeyRotationGracePeriod();

            // Assert
            assertEquals(Duration.ofSeconds(45), declared,
                    "a declared key_rotation_grace_period_seconds must reach the library loader");
            assertEquals(LIBRARY_KEY_ROTATION_GRACE_PERIOD, control,
                    "an omitted key_rotation_grace_period_seconds must keep the library default");
        }

        @Test
        @DisplayName("a grace period of zero reaches the library loader as zero")
        void zeroGracePeriodReachesTheLibraryConfig() {
            // Arrange — the lower bound ConfigValidator admits must be a value the library accepts
            IssuerConfig.Jwks declaring = httpJwks().keyRotationGracePeriodSeconds(0).build();

            // Act
            Duration declared = loaderConfigFor(declaring).getKeyRotationGracePeriod();

            // Assert
            assertEquals(Duration.ZERO, declared);
        }

        @Test
        @DisplayName("unknown_kid_refresh_window_seconds is the gateway loader's window; omitted resolves to 30 s")
        void windowReachesTheGatewayLoader() {
            // Arrange
            IssuerConfig declaring = httpIssuer(httpJwks().unknownKidRefreshWindowSeconds(7).build());
            IssuerConfig omitting = httpIssuer(httpJwks().build());

            // Act
            try (RetryingJwksLoader declared = producerFor(declaring).toJwksLoader(declaring);
                 RetryingJwksLoader control = producerFor(omitting).toJwksLoader(omitting)) {

                // Assert
                assertEquals(Duration.ofSeconds(7), declared.unknownKeyIdWindow(),
                        "a declared unknown_kid_refresh_window_seconds must be the window the loader uses");
                assertEquals(Duration.ofSeconds(30), control.unknownKeyIdWindow(),
                        "an omitted unknown_kid_refresh_window_seconds must resolve to 30 seconds");
            }
        }

        @Test
        @DisplayName("the gateway loader retires a replaced key set after the library's effective grace period")
        void gatewayLoaderUsesTheEffectiveGracePeriod() {
            // Arrange
            IssuerConfig declaring = httpIssuer(httpJwks().keyRotationGracePeriodSeconds(45).build());
            IssuerConfig omitting = httpIssuer(httpJwks().build());

            // Act
            try (RetryingJwksLoader declared = producerFor(declaring).toJwksLoader(declaring);
                 RetryingJwksLoader control = producerFor(omitting).toJwksLoader(omitting)) {

                // Assert — read back from the built library config, so the two can never drift apart
                assertEquals(Duration.ofSeconds(45), declared.keyRotationGracePeriod());
                assertEquals(LIBRARY_KEY_ROTATION_GRACE_PERIOD, control.keyRotationGracePeriod());
            }
        }

        @Test
        @DisplayName("a file source disables the unknown-key-id refresh: zero window, zero grace period")
        void fileSourceDisablesTheRefresh(@TempDir Path jwksDir) throws Exception {
            // Arrange
            Path jwks = Files.writeString(jwksDir.resolve("jwks.json"), InMemoryKeyMaterialHandler.createDefaultJwks());
            IssuerConfig issuer = IssuerConfig.builder().name("primary").issuer(ISSUER)
                    .jwks(IssuerConfig.Jwks.builder().source("file").file(jwks.toString()).build())
                    .build();

            // Act
            try (RetryingJwksLoader loader = producerFor(issuer).toJwksLoader(issuer)) {

                // Assert
                assertEquals(Duration.ZERO, loader.unknownKeyIdWindow());
                assertEquals(Duration.ZERO, loader.keyRotationGracePeriod());
            }
        }

        private static IssuerConfig.Jwks.JwksBuilder httpJwks() {
            return IssuerConfig.Jwks.builder().source("http").url(JWKS_URL);
        }

        private static IssuerConfig httpIssuer(IssuerConfig.Jwks jwks) {
            return IssuerConfig.builder().name("primary").issuer(ISSUER).jwks(jwks).build();
        }

        private static HttpJwksLoaderConfig loaderConfigFor(IssuerConfig.Jwks jwks) {
            IssuerConfig issuer = httpIssuer(jwks);
            return producerFor(issuer).toHttpJwksLoaderConfig(issuer, jwks);
        }
    }

    @Nested
    @DisplayName("onStartup — forces eager validator assembly at boot")
    class OnStartup {

        /**
         * The {@code @GatewayValidator TokenValidator} is injected as a lazy {@code @ApplicationScoped}
         * client proxy, so ArC does not run {@link TokenValidatorProducer#gatewayTokenValidator()}
         * until a business method is called on that proxy. {@code onStartup} therefore MUST invoke a
         * method on the injected validator — the pre-fix no-op body ignored the parameter entirely and
         * would not dereference it. Passing a {@code null} validator proves a method is dereferenced:
         * the fixed body throws {@link NullPointerException}, the old body would complete silently.
         */
        @Test
        @DisplayName("dereferences the injected validator so contextual-instance creation is forced")
        void forcesEagerAssemblyByInvokingTheValidator() {
            // Arrange — config is irrelevant; onStartup only touches the validator parameter
            TokenValidatorProducer producer = producerFor(IssuerConfig.builder()
                    .name("primary")
                    .issuer(ISSUER)
                    .jwks(IssuerConfig.Jwks.builder().source("http").url(JWKS_URL).build())
                    .build());

            // Act & Assert — a no-op onStartup would not dereference the validator and would not throw
            assertThrows(NullPointerException.class, () -> producer.onStartup(null, null),
                    "onStartup must invoke a method on the injected validator to force eager assembly");
        }

        @Test
        @DisplayName("completes cleanly when the injected validator assembles without error")
        void completesForAValidlyConfiguredValidator() {
            // Arrange — a good http issuer whose validator assembles without a config error
            TokenValidatorProducer producer = producerFor(IssuerConfig.builder()
                    .name("primary")
                    .issuer(ISSUER)
                    .jwks(IssuerConfig.Jwks.builder().source("http").url(JWKS_URL).build())
                    .build());
            TokenValidator validator = VALIDATORS.register(producer.gatewayTokenValidator());

            // Act & Assert — forcing assembly of a validly-configured validator must not fail startup
            assertDoesNotThrow(() -> producer.onStartup(null, validator),
                    "forcing eager assembly of a valid validator must not abort startup");
        }
    }

    /**
     * The gateway validator is closed when its context is destroyed. Nothing else closes it: the
     * validation extension closes only the unqualified validator its own producer builds, and a CDI
     * disposer is bound to the producer method of its own bean class — so the disposer must be declared
     * here, on the {@link GatewayValidator} qualifier, and must close what it is handed.
     */
    @Nested
    @DisplayName("closeGatewayTokenValidator — the CDI disposer of the gateway validator")
    class Disposal {

        @TempDir
        Path jwksDir;

        @Test
        @DisplayName("is declared as the disposer of the @GatewayValidator validator")
        void isTheDisposerOfTheGatewayValidator() throws Exception {
            Method disposer = TokenValidatorProducer.class.getDeclaredMethod("closeGatewayTokenValidator",
                    TokenValidator.class);

            Parameter disposed = disposer.getParameters()[0];

            assertAll("the container calls it for the gateway validator, and only for that one",
                    () -> assertTrue(disposed.isAnnotationPresent(Disposes.class),
                            "the parameter is the disposed parameter, so the container calls the method"),
                    () -> assertTrue(disposed.isAnnotationPresent(GatewayValidator.class),
                            "it disposes of the qualified gateway validator this class produces"));
        }

        @Test
        @DisplayName("closes the validator it is handed, which closes the issuer loader the validator holds")
        void closesTheValidatorAndItsLoader() throws Exception {
            Path jwks = Files.writeString(jwksDir.resolve("jwks.json"), InMemoryKeyMaterialHandler.createDefaultJwks());
            CloseTrackingLoader loader = new CloseTrackingLoader(jwks);
            TokenValidator validator = TokenValidator.builder()
                    .issuerConfig(de.cuioss.sheriff.token.validation.IssuerConfig.builder()
                            .issuerIdentifier(ISSUER)
                            .audienceValidationDisabled(true)
                            .jwksLoader(loader)
                            .build())
                    .build();
            TokenValidatorProducer producer = producerFor(IssuerConfig.builder()
                    .name("primary")
                    .issuer(ISSUER)
                    .jwks(IssuerConfig.Jwks.builder().source("http").url(JWKS_URL).build())
                    .build());
            assertFalse(loader.closed.get(), "precondition: building the validator closes nothing");

            producer.closeGatewayTokenValidator(validator);

            assertTrue(loader.closed.get(), "disposing of the validator closes the loader it holds");
        }
    }

    /**
     * A file-backed library loader that records whether it was closed — the observable the validator's
     * own close reaches for every {@link AutoCloseable} issuer loader it holds.
     */
    private static final class CloseTrackingLoader implements JwksLoader, AutoCloseable {

        private final JwksLoader keys;
        private final AtomicBoolean closed = new AtomicBoolean();

        CloseTrackingLoader(Path jwks) {
            this.keys = JwksLoaderFactory.createFileLoader(jwks.toString());
        }

        @Override
        public Optional<KeyInfo> getKeyInfo(String kid) {
            return keys.getKeyInfo(kid);
        }

        @Override
        public Set<String> getKeyIds() {
            return keys.getKeyIds();
        }

        @Override
        public JwksType getJwksType() {
            return keys.getJwksType();
        }

        @Override
        public Optional<String> getIssuerIdentifier() {
            return keys.getIssuerIdentifier();
        }

        @Override
        public CompletableFuture<LoaderStatus> initJWKSLoader(SecurityEventCounter securityEventCounter) {
            return keys.initJWKSLoader(securityEventCounter);
        }

        @Override
        public LoaderStatus getLoaderStatus() {
            return keys.getLoaderStatus();
        }

        @Override
        public void close() {
            closed.set(true);
        }
    }

    /**
     * The per-issuer key-set view produced alongside the validator: it covers every configured
     * issuer, is backed by the same loaders the validator uses, and exposes no URL.
     */
    @Nested
    @DisplayName("IssuerKeySetStatus — produced alongside the validator")
    class KeySetStatusProduction {

        @TempDir
        Path jwksDir;

        @Test
        @DisplayName("lists every configured issuer and turns LOADED once the validator's loaders have loaded")
        void listsEveryConfiguredIssuer() throws Exception {
            // Arrange — two offline file issuers, so the load needs no network
            Path jwks = Files.writeString(jwksDir.resolve("jwks.json"), InMemoryKeyMaterialHandler.createDefaultJwks());
            IssuerConfig.Jwks fileSource = IssuerConfig.Jwks.builder().source("file").file(jwks.toString()).build();
            GatewayConfig config = GatewayConfig.builder()
                    .version(1)
                    .tokenValidation(new TokenValidationConfig(List.of(
                            IssuerConfig.builder().name("first").issuer(ISSUER).jwks(fileSource).build(),
                            IssuerConfig.builder().name("second").issuer("https://second.example").jwks(fileSource)
                                    .build())))
                    .build();
            TokenValidatorProducer producer = new TokenValidatorProducer(config,
                    new JwksTrustProfileResolver(TestTlsConfigurationRegistry.empty()));

            // Act
            TokenValidator validator = VALIDATORS.register(producer.gatewayTokenValidator());
            IssuerKeySetStatus status = producer.issuerKeySetStatus(validator);

            // Assert
            assertEquals(2, status.configuredCount(), "every configured issuer is listed");
            Awaits.until(status::allLoaded, "both file issuers to report a loaded key set", 10);
            assertEquals(2, status.loadedCount());
            assertTrue(status.toString().contains("configured=2"));
        }

        @Test
        @DisplayName("an http issuer's boot refusal still aborts assembly through the wrapper")
        void bootRefusalSurvivesTheWrapper() {
            // Arrange — the same missing-url refusal failsForUnusableJwksSource pins, asserted on the
            // status producer path too: the view never exists without an assembled validator
            TokenValidatorProducer producer = producerFor(IssuerConfig.builder()
                    .name("primary")
                    .issuer(ISSUER)
                    .jwks(IssuerConfig.Jwks.builder().source("http").build())
                    .build());

            // Act
            GatewayException thrown = assertThrows(GatewayException.class, producer::gatewayTokenValidator);

            // Assert
            assertEquals(EventType.CONFIG_INVALID, thrown.getEventType());
        }

        @Test
        @DisplayName("the view is not produced from an unassembled validator")
        void refusesUnassembledValidator() {
            // Arrange — a validator from a different producer: this producer never assembled one
            TokenValidatorProducer producer = producerFor(IssuerConfig.builder()
                    .name("primary")
                    .issuer(ISSUER)
                    .jwks(IssuerConfig.Jwks.builder().source("http").url(JWKS_URL).build())
                    .build());
            TokenValidator foreign = VALIDATORS.register(producerFor(IssuerConfig.builder()
                    .name("other")
                    .issuer(ISSUER)
                    .jwks(IssuerConfig.Jwks.builder().source("http").url(JWKS_URL).build())
                    .build()).gatewayTokenValidator());

            // Act + Assert
            assertThrows(NullPointerException.class, () -> producer.issuerKeySetStatus(foreign));
        }
    }

    /**
     * {@code jwks.max_staleness_seconds}, traced in two links whose join is the library's own staleness
     * check.
     * <p>
     * The first link is the gateway's: the key, declared on the model, reaches the library's loader
     * configuration through {@code toHttpJwksLoaderConfig} as {@code getMaxStaleness()}, and an omitted
     * key leaves the bound off. Deleting the key at any layer — the record component, the builder call
     * — turns {@link #declaredBoundReachesTheLibraryLoaderConfig()} red, so the key is not one that
     * parses without acting. The second link is the consequence: a library loader that no longer
     * reports its key set usable makes the gateway's validator reject a validly signed token, while the
     * same token is accepted by the matched control whose loader still reports it usable. The join —
     * the library degrading a loader built with {@code maxStaleness} once the bound has passed — is
     * driven against the real library loader in {@code RetryingJwksLoaderTest}; it cannot be driven
     * from {@code gateway.yaml} here, because the smallest admitted bound is 60 seconds of wall clock.
     */
    @Nested
    @DisplayName("jwks.max_staleness_seconds — passed to the library only when declared, and a degraded issuer rejects")
    class MaxStaleness {

        @TempDir
        Path jwksDir;

        @Test
        @DisplayName("a declared bound reaches the library loader config as its maximum staleness")
        void declaredBoundReachesTheLibraryLoaderConfig() {
            IssuerConfig.Jwks jwks = IssuerConfig.Jwks.builder()
                    .source("http")
                    .url(JWKS_URL)
                    .maxStalenessSeconds(1800)
                    .build();
            IssuerConfig issuer = IssuerConfig.builder().name("primary").issuer(ISSUER).jwks(jwks).build();

            HttpJwksLoaderConfig config = producerFor(issuer).toHttpJwksLoaderConfig(issuer, jwks);

            assertEquals(Optional.of(Duration.ofSeconds(1800)), config.getMaxStaleness(),
                    "the declared max_staleness_seconds is the library's staleness bound");
        }

        @Test
        @DisplayName("an omitted bound leaves the library's staleness check off (matched control)")
        void omittedBoundLeavesTheCheckOff() {
            IssuerConfig.Jwks jwks = IssuerConfig.Jwks.builder().source("http").url(JWKS_URL).build();
            IssuerConfig issuer = IssuerConfig.builder().name("primary").issuer(ISSUER).jwks(jwks).build();

            HttpJwksLoaderConfig config = producerFor(issuer).toHttpJwksLoaderConfig(issuer, jwks);

            assertTrue(config.getMaxStaleness().isEmpty(),
                    "an omitted key passes nothing, so loaded keys stay usable while refreshes fail");
        }

        @Test
        @DisplayName("a validator whose loader reports its key set no longer usable rejects a valid token; the undegraded control accepts it")
        void degradedLoaderRejectsAValidTokenFailClosed() throws Exception {
            TestTokenHolder holder = TestTokenGenerators.accessTokens().next();
            Path jwks = Files.writeString(jwksDir.resolve("jwks.json"), InMemoryKeyMaterialHandler.createDefaultJwks());
            AccessTokenRequest request = AccessTokenRequest.of(holder.getRawToken());
            DegradableLoader undegraded = new DegradableLoader(jwks);
            DegradableLoader degraded = new DegradableLoader(jwks);
            TokenValidator control = validatorOver(holder, undegraded);
            degraded.degraded = true;
            TokenValidator degradedValidator = validatorOver(holder, degraded);

            assertDoesNotThrow(() -> control.createAccessToken(request),
                    "the control: the same token and key set validate while the loader reports them usable");
            assertThrows(TokenValidationException.class, () -> degradedValidator.createAccessToken(request),
                    "a stale-degraded issuer is rejected fail-closed by the library's issuer cache");
            assertTrue(degraded.getKeyIds().contains(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID),
                    "the degraded loader still holds the key the token is signed with");
        }

        @Test
        @DisplayName("an issuer admitted by a validated token is refused once its loader degrades, and admitted again once it recovers")
        void loaderDegradedAfterAdmissionRejectsTheNextValidTokenFailClosed() throws Exception {
            // Arrange — a validator built over a loader that reports its key set usable, and two distinct
            // valid tokens of the same issuer, so the second is not one the validator has seen before
            TestTokenHolder admitting = TestTokenGenerators.accessTokens().next();
            TestTokenHolder next = TestTokenGenerators.accessTokens().next();
            assertEquals(admitting.getIssuer(), next.getIssuer(), "precondition: both tokens name one issuer");
            String admittingToken = admitting.getRawToken();
            String nextToken = next.getRawToken();
            assertNotEquals(admittingToken, nextToken, "precondition: the second token is a different token");
            AccessTokenRequest admittingRequest = AccessTokenRequest.of(admittingToken);
            AccessTokenRequest nextRequest = AccessTokenRequest.of(nextToken);
            Path jwks = Files.writeString(jwksDir.resolve("jwks.json"), InMemoryKeyMaterialHandler.createDefaultJwks());
            DegradableLoader delegate = new DegradableLoader(jwks);
            TokenValidator validator = validatorOver(admitting, delegate);
            assertDoesNotThrow(() -> validator.createAccessToken(admittingRequest),
                    "precondition: the issuer is admitted while its loader reports the key set usable");

            // Act — the loader degrades after the issuer was admitted
            delegate.degraded = true;
            TokenValidationException refused = assertThrows(TokenValidationException.class,
                    () -> validator.createAccessToken(nextRequest),
                    "an admitted issuer is not admitted for good: the issuer cache re-reads the loader status per validation");
            delegate.degraded = false;

            // Assert — the refusal is the missing-issuer verdict, and the matched control shows it came from
            // the degradation alone: the same token validates once the loader reports its keys usable again
            assertEquals(SecurityEventCounter.EventType.NO_ISSUER_CONFIG, refused.getEventType(),
                    "a degraded issuer is refused as unconfigured, before any key is looked up");
            assertDoesNotThrow(() -> validator.createAccessToken(nextRequest),
                    "the control: the same token validates once the loader recovers");
        }

        /**
         * A gateway-owned loader over {@code delegate}, already loaded, assembled into a validator the way
         * the producer assembles one: through the library's public {@code jwksLoader(..)} seam.
         */
        private TokenValidator validatorOver(TestTokenHolder holder, DegradableLoader delegate) throws Exception {
            RetryingJwksLoader loader = new RetryingJwksLoader("primary", () -> delegate, Duration.ZERO,
                    Duration.ZERO, Duration.ZERO);
            loader.initJWKSLoader(new SecurityEventCounter()).get(10, TimeUnit.SECONDS);
            return VALIDATORS.register(TokenValidator.builder()
                    .issuerConfig(de.cuioss.sheriff.token.validation.IssuerConfig.builder()
                            .issuerIdentifier(holder.getIssuer())
                            .audienceValidationDisabled(true)
                            .jwksLoader(loader)
                            .build())
                    .build());
        }
    }

    /**
     * A file-backed library loader whose reported status a test can move off {@code OK} while it keeps
     * its keys — what the library's HTTP loader does once its staleness bound has passed.
     */
    private static final class DegradableLoader implements JwksLoader {

        private final JwksLoader keys;
        private volatile boolean degraded;

        DegradableLoader(Path jwks) {
            this.keys = JwksLoaderFactory.createFileLoader(jwks.toString());
        }

        @Override
        public Optional<KeyInfo> getKeyInfo(String kid) {
            return keys.getKeyInfo(kid);
        }

        @Override
        public Set<String> getKeyIds() {
            return keys.getKeyIds();
        }

        @Override
        public JwksType getJwksType() {
            return keys.getJwksType();
        }

        @Override
        public Optional<String> getIssuerIdentifier() {
            return keys.getIssuerIdentifier();
        }

        @Override
        public CompletableFuture<LoaderStatus> initJWKSLoader(SecurityEventCounter securityEventCounter) {
            return keys.initJWKSLoader(securityEventCounter);
        }

        @Override
        public LoaderStatus getLoaderStatus() {
            return degraded ? LoaderStatus.UNDEFINED : keys.getLoaderStatus();
        }
    }

    @Test
    @DisplayName("an absent allowed_egress_hosts binds to an empty list on the model")
    void jwksNormalizesAbsentEgressAllowlist() {
        // Arrange & Act
        IssuerConfig.Jwks jwks = IssuerConfig.Jwks.builder().source("http").build();

        // Assert
        assertEquals(List.of(), jwks.allowedEgressHosts(),
                "an omitted allowed_egress_hosts normalizes to an empty list, never null");
    }

    /**
     * Deletes one entry of the SAN-mismatch fixture's temp tree, turning the checked
     * {@link IOException} into an unchecked one so the walk can be a plain {@code forEach}.
     * <p>
     * The fixture directory is created with {@code Files.createTempDirectory} rather than
     * {@code @TempDir} because it must exist before the nested class's {@code @BeforeAll} runs, and a
     * failure to clean it up is a real leak worth surfacing rather than swallowing.
     *
     * @param path the entry to delete
     */
    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            throw new UncheckedIOException("could not clean up the SAN-mismatch fixture at " + path, e);
        }
    }

    private static TokenValidatorProducer producerFor(IssuerConfig issuer) {
        return producerFor(issuer, TestTlsConfigurationRegistry.empty());
    }

    private static TokenValidatorProducer producerFor(IssuerConfig issuer, TestTlsConfigurationRegistry registry) {
        GatewayConfig config = GatewayConfig.builder()
                .version(1)
                .tokenValidation(new TokenValidationConfig(List.of(issuer)))
                .build();
        return new TokenValidatorProducer(config, new JwksTrustProfileResolver(registry));
    }
}
