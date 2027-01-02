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
package de.cuioss.sheriff.gateway.quarkus;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.InaccessibleObjectException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.stream.Stream;


import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.cuioss.http.security.data.CanonicalPath;
import de.cuioss.http.security.monitoring.SecurityEventCounter;
import de.cuioss.sheriff.gateway.auth.JwksTrustProfileResolver;
import de.cuioss.sheriff.gateway.auth.SanMismatchedJwksServer;
import de.cuioss.sheriff.gateway.auth.TestTlsConfigurationRegistry;
import de.cuioss.sheriff.gateway.bff.BffLogMessages;
import de.cuioss.sheriff.gateway.bff.challenge.UpstreamChallenge;
import de.cuioss.sheriff.gateway.bff.challenge.UpstreamDecision;
import de.cuioss.sheriff.gateway.bff.challenge.UpstreamStepUp;
import de.cuioss.sheriff.gateway.bff.client.TestSigningKeys;
import de.cuioss.sheriff.gateway.bff.cookie.CookieSessionBinding;
import de.cuioss.sheriff.gateway.bff.cookie.SealedSessionCookieCodec;
import de.cuioss.sheriff.gateway.bff.cookie.SealedSessionPayload;
import de.cuioss.sheriff.gateway.bff.cookie.SessionActivityCookieCodec;
import de.cuioss.sheriff.gateway.bff.csrf.CsrfDefence;
import de.cuioss.sheriff.gateway.bff.login.LoginFlow;
import de.cuioss.sheriff.gateway.bff.login.ReturnTargetScopes;
import de.cuioss.sheriff.gateway.bff.login.ScopedEngineFlows;
import de.cuioss.sheriff.gateway.bff.login.SessionWidening;
import de.cuioss.sheriff.gateway.bff.logout.BackchannelLogoutReceiver;
import de.cuioss.sheriff.gateway.bff.logout.RpInitiatedLogout;
import de.cuioss.sheriff.gateway.bff.logout.VerifiedLogoutToken;
import de.cuioss.sheriff.gateway.bff.pending.BindingCookieCodec;
import de.cuioss.sheriff.gateway.bff.pending.InMemoryPendingAuthorizationStore;
import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationRecord;
import de.cuioss.sheriff.gateway.bff.refresh.BoundedEndedRefreshTokens;
import de.cuioss.sheriff.gateway.bff.refresh.EndedRefreshTokens;
import de.cuioss.sheriff.gateway.bff.refresh.StepUpCoordinator;
import de.cuioss.sheriff.gateway.bff.refresh.TokenRefreshCoordinator;
import de.cuioss.sheriff.gateway.bff.reserved.CallbackEndpoint;
import de.cuioss.sheriff.gateway.bff.reserved.ReservedPathRegistry;
import de.cuioss.sheriff.gateway.bff.reserved.ReservedPathRegistry.ReservedEndpoint;
import de.cuioss.sheriff.gateway.bff.reserved.StepUpEndpoint;
import de.cuioss.sheriff.gateway.bff.reserved.UserInfoEndpoint;
import de.cuioss.sheriff.gateway.bff.runtime.BffRuntime;
import de.cuioss.sheriff.gateway.bff.runtime.ForwardedTrust;
import de.cuioss.sheriff.gateway.bff.runtime.GatewayJson;
import de.cuioss.sheriff.gateway.bff.runtime.PendingQuotaKeys;
import de.cuioss.sheriff.gateway.bff.runtime.SessionAuthenticationStage;
import de.cuioss.sheriff.gateway.bff.session.InMemorySessionStore;
import de.cuioss.sheriff.gateway.bff.session.ServerSessionBinding;
import de.cuioss.sheriff.gateway.bff.session.SessionBinding;
import de.cuioss.sheriff.gateway.bff.session.SessionCookieCodec;
import de.cuioss.sheriff.gateway.bff.session.SessionRecord;
import de.cuioss.sheriff.gateway.bff.session.SessionRelayRegistry;
import de.cuioss.sheriff.gateway.config.ConfigLogMessages;
import de.cuioss.sheriff.gateway.config.model.AuthConfig;
import de.cuioss.sheriff.gateway.config.model.EgressTlsConfig;
import de.cuioss.sheriff.gateway.config.model.ForwardedConfig;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.HttpMethod;
import de.cuioss.sheriff.gateway.config.model.MatchConfig;
import de.cuioss.sheriff.gateway.config.model.OidcConfig;
import de.cuioss.sheriff.gateway.config.model.Require;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.config.model.SecurityDefaultsConfig;
import de.cuioss.sheriff.gateway.config.model.SecurityProfile;
import de.cuioss.sheriff.gateway.detection.SourceKey;
import de.cuioss.sheriff.gateway.detection.SourceKeyResolver;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.events.GatewayException;
import de.cuioss.sheriff.gateway.http.GatewayCookies;
import de.cuioss.sheriff.gateway.http.PathParameterPolicy;
import de.cuioss.sheriff.gateway.pipeline.PipelineRequest;
import de.cuioss.sheriff.gateway.routing.Route;
import de.cuioss.sheriff.gateway.routing.RouteTable;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.ClosingTokenValidators;
import de.cuioss.sheriff.gateway.testsupport.ConfigFixtures;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import de.cuioss.sheriff.gateway.testsupport.SheriffDebugCapture;
import de.cuioss.sheriff.gateway.testsupport.StubDiscovery;
import de.cuioss.sheriff.gateway.testsupport.StubIdentityProvider;
import de.cuioss.sheriff.gateway.testsupport.UnreachablePort;
import de.cuioss.sheriff.token.client.auth.ClientAuthentication;
import de.cuioss.sheriff.token.client.config.ClientConfiguration;
import de.cuioss.sheriff.token.client.discovery.CachingDiscoveryResolver;
import de.cuioss.sheriff.token.client.discovery.DiscoveryCacheStatus;
import de.cuioss.sheriff.token.client.discovery.DiscoveryResolver;
import de.cuioss.sheriff.token.client.discovery.ProviderMetadata;
import de.cuioss.sheriff.token.client.dpop.DpopProofGenerator;
import de.cuioss.sheriff.token.client.flow.AuthorizationCodeFlow;
import de.cuioss.sheriff.token.client.flow.CredentialRejectedException;
import de.cuioss.sheriff.token.client.flow.FlowContext;
import de.cuioss.sheriff.token.client.flow.ParClient;
import de.cuioss.sheriff.token.client.flow.RefreshFailureClassification;
import de.cuioss.sheriff.token.client.flow.RefreshFlow;
import de.cuioss.sheriff.token.client.flow.StepUpChallengeParser.StepUpChallenge;
import de.cuioss.sheriff.token.client.flow.TokenEndpointClient;
import de.cuioss.sheriff.token.client.lifecycle.RevocationClient;
import de.cuioss.sheriff.token.client.token.IdTokenValidationBridge;
import de.cuioss.sheriff.token.client.token.RotationResult;
import de.cuioss.sheriff.token.commons.error.TransportException;
import de.cuioss.sheriff.token.validation.IssuerConfig;
import de.cuioss.sheriff.token.validation.TokenType;
import de.cuioss.sheriff.token.validation.TokenValidator;
import de.cuioss.sheriff.token.validation.domain.claim.ClaimName;
import de.cuioss.sheriff.token.validation.domain.claim.ClaimValue;
import de.cuioss.sheriff.token.validation.domain.token.AccessTokenContent;
import de.cuioss.sheriff.token.validation.domain.token.IdTokenContent;
import de.cuioss.sheriff.token.validation.exception.TokenValidationException;
import de.cuioss.sheriff.token.validation.test.InMemoryKeyMaterialHandler;
import de.cuioss.sheriff.token.validation.test.JwtTokenTamperingUtil;
import de.cuioss.sheriff.token.validation.test.TestTokenHolder;
import de.cuioss.sheriff.token.validation.test.generator.ClaimControlParameter;
import de.cuioss.sheriff.token.validation.test.generator.TestTokenGenerators;
import de.cuioss.sheriff.token.validation.util.JwkThumbprintUtil;
import de.cuioss.test.generator.Generators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import de.cuioss.test.juli.LogAsserts;
import de.cuioss.test.juli.TestLogLevel;
import de.cuioss.test.juli.TestLoggerFactory;
import de.cuioss.test.juli.junit5.EnableTestLogger;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Vetoed;
import jakarta.enterprise.util.TypeLiteral;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Covers {@link BffRuntimeProducer}: the runtime is active (and its reserved handlers and session
 * stage are wired) only when a global {@code oidc} block with {@code session.mode=server} and a
 * {@code redirect_uri} is configured, and inert (bearer-only) otherwise. Assembly resolves no OIDC
 * discovery (that is deferred to first engine use), so the producer builds a working runtime without
 * a live IdP, and the readiness view it publishes over its {@link CachingDiscoveryResolver} reports
 * {@code not-attempted} until an engine use asks for the provider metadata. The requests a produced
 * runtime sends on its back-channel — discovery, the pushed authorization request, the code exchange, the refresh grant and revocation — are asserted against
 * {@link StubIdentityProvider}; the round-trips that need a real grant are covered by the Keycloak
 * integration tests.
 */
@EnableGeneratorController
@DisplayName("BffRuntimeProducer — server-mode activation and inert bearer-only default")
@Tag("isolated-fork")
class BffRuntimeProducerTest {

    private static final String ORIGIN = "https://gw.example.com";
    private static final String REDIRECT_URI = ORIGIN + "/auth/callback";
    private static final String ISSUER = "https://idp.example.com";
    private static final String SUBJECT = "session-subject";
    /** The quota key a directly-dispatched reserved request or a coordinated step-up carries. */
    private static final String QUOTA_KEY = "192.0.2.10";
    /**
     * Deliberately a fixed literal, not generated: the rotated-session assertion's whole content is
     * that the mediated token is <em>this</em> value rather than the pre-refresh one the session was
     * built with, so the two must be distinguishable by construction.
     */
    private static final String ROTATED_ACCESS_TOKEN = "rotated-access-token";

    /** The scope a scoped endpoint adds on top of {@code oidc.scopes = [openid]}. */
    private static final String SCOPED_ENDPOINT_SCOPE = "orders:read";

    /** Stands in for the Quarkus-managed virtual-thread executor the producer hands the refresh coordinator. */
    private static final ExecutorService REVOCATION_EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();

    /** The bundled gateway schema, read off the classpath so the contract sees the shipped copy. */
    private static final String GATEWAY_SCHEMA_RESOURCE = "/schema/gateway.schema.json";

    /** JSON pointer to the {@code oidc.session.refresh.on_failure} enum array in the bundled gateway schema. */
    private static final String ON_FAILURE_ENUM_POINTER =
            "/properties/oidc/properties/session/properties/refresh/properties/on_failure/enum";

    /**
     * The in-memory issuer backing both the validator and the signature-only verifier below.
     * <p>
     * The three fixtures are built once for the class, not once per test instance. The producer only
     * holds the validator and the verifier and hands them on, as it does in production with the
     * gateway's one shared validator, and no test here reads state off either of them.
     */
    private static final IssuerConfig TEST_ISSUER = TestTokenGenerators.accessTokens().next().getIssuerConfig();

    /**
     * Closes {@link #TOKEN_VALIDATOR} once the class is over, and any validator a test builds once that
     * test is over. Declared ahead of the validator, whose static initializer registers with it.
     */
    @RegisterExtension
    static final ClosingTokenValidators VALIDATORS = new ClosingTokenValidators();

    private static final TokenValidator TOKEN_VALIDATOR =
            VALIDATORS.register(TokenValidator.builder().issuerConfig(TEST_ISSUER).build());

    /**
     * The engine ID-token bridge the directly built refresh coordinators verify a refreshed ID token
     * through, over the class's one validator as the producer binds it. The seam rotations carry no ID
     * token, so the bridge is never asked to validate one; it is present because the coordinator requires it.
     */
    private static final IdTokenValidationBridge ID_TOKEN_VALIDATION = new IdTokenValidationBridge(TOKEN_VALIDATOR);

    /** Numbers the sealing-key files written to {@link #sealingKeyDirectory}, so none overwrites another. */
    private static final AtomicInteger SEALING_KEY_FILES = new AtomicInteger();

    /** The directory every cookie-mode sealing-key file of this class is written to. */
    @TempDir
    static Path sealingKeyDirectory;

    /**
     * The three engine bindings the producer makes, each pinned so that changing it turns a case red:
     * the back-channel logout receiver verifies through the signature-only entry point
     * ({@code VerifiedLogoutToken.of(validator.verifySignature(..))}), the user-info endpoint discloses the
     * raw claims of the engine-validated ID token ({@code getRawClaims(..validateRefreshedIdToken(..))}),
     * and the caching discovery resolver is built with {@link BffRuntimeProducer#DISCOVERY_TTL} and
     * {@link BffRuntimeProducer#DISCOVERY_GRACE_PERIOD} in that order. Each positive case has a matched
     * control that differs only in the input the binding judges.
     */
    @Nested
    @DisplayName("Engine bindings — back-channel verification, user-info claims, discovery cache")
    class EngineBindings {

        private static final String BACKCHANNEL_LOGOUT_EVENT = "http://schemas.openid.net/event/backchannel-logout";
        private static final Instant NOW = Instant.parse("2026-07-25T10:00:00Z");

        /**
         * A spec-shaped back-channel logout token of the class's test issuer: signed, carrying
         * {@code sid}, {@code jti} and the logout event, and no {@code sub} and no {@code azp}. The ID-token
         * pipeline refuses exactly this shape, so only the signature-only binding accepts it.
         */
        private TestTokenHolder logoutToken() {
            return new TestTokenHolder(TokenType.ID_TOKEN, ClaimControlParameter.builder()
                    .missingSubject(true)
                    .missingAuthorizedParty(true)
                    .build())
                    .withClaim("sid", ClaimValue.forPlainString(Generators.letterStrings(8, 16).next()))
                    .withClaim("jti", ClaimValue.forPlainString(Generators.letterStrings(16, 24).next()))
                    .withClaim("events", ClaimValue.forPlainString("{\"" + BACKCHANNEL_LOGOUT_EVENT + "\":{}}"));
        }

        /** The signature seam the produced server-mode runtime bound its back-channel receiver to. */
        private BackchannelLogoutReceiver.LogoutTokenVerifier producedVerifier() {
            return single(reachableInstancesOf(producer(serverModeOidc()).bffRuntime(),
                    BackchannelLogoutReceiver.LogoutTokenVerifier.class), "back-channel logout verifier");
        }

        @Test
        @DisplayName("the produced back-channel verifier accepts a signed sid-only, azp-less logout token")
        void backchannelAcceptsSpecShapedLogoutToken() {
            TestTokenHolder token = logoutToken();

            VerifiedLogoutToken verified = producedVerifier().verify(token.getRawToken());

            assertAll("only the signature-only binding hands this token on; the ID-token pipeline refuses it",
                    () -> assertEquals(token.getRawToken(), verified.content().getRawToken()),
                    () -> assertTrue(verified.content().getSubject().isEmpty(),
                            "the token carries no sub, and none is invented on the way"));
        }

        @Test
        @DisplayName("the produced back-channel verifier refuses the same token with a tampered signature (matched control)")
        void backchannelRefusesTamperedLogoutToken() {
            String tampered = JwtTokenTamperingUtil.applyTamperingStrategy(logoutToken().getRawToken(),
                    JwtTokenTamperingUtil.TamperingStrategy.MODIFY_SIGNATURE_LAST_CHAR);
            BackchannelLogoutReceiver.LogoutTokenVerifier verifier = producedVerifier();

            assertThrows(TokenValidationException.class, () -> verifier.verify(tampered),
                    "the acceptance above rests on a signature the binding verified");
        }

        @Test
        @DisplayName("the produced user-info claim source discloses the raw claims of the validated ID token")
        void producedUserInfoClaimSourceIsTheRawClaimsBinding() {
            TestTokenHolder idToken = new TestTokenHolder(TokenType.ID_TOKEN,
                    ClaimControlParameter.defaultForTokenType(TokenType.ID_TOKEN))
                    .withClaim(ClaimName.SUBJECT.getName(), ClaimValue.forPlainString(SUBJECT));
            SessionRecord session = SessionRecord.builder().sessionId(SessionRecord.newSessionId())
                    .accessToken("access").idToken(idToken.getRawToken()).sub(SUBJECT)
                    .expiresAt(NOW.plusSeconds(3600)).build();
            UserInfoEndpoint.ClaimSource produced = single(reachableInstancesOf(
                    producer(serverModeOidc()).bffRuntime(), UserInfoEndpoint.ClaimSource.class), "user-info claim source");

            Map<String, Object> claims = produced.claims(session);

            assertInstanceOf(Number.class, claims.get(ClaimName.EXPIRATION.getName()),
                    "the produced runtime reads the raw-claims view, so exp keeps its native JSON number type");
        }

        @Test
        @DisplayName("the user-info claim source reads the validated ID token's claims in their native JSON types")
        void userInfoClaimsAreTheRawClaimsOfTheValidatedIdToken() {
            TestTokenHolder idToken = new TestTokenHolder(TokenType.ID_TOKEN,
                    ClaimControlParameter.defaultForTokenType(TokenType.ID_TOKEN))
                    .withClaim(ClaimName.SUBJECT.getName(), ClaimValue.forPlainString(SUBJECT));
            SessionRecord session = SessionRecord.builder().sessionId(SessionRecord.newSessionId())
                    .accessToken("access").idToken(idToken.getRawToken()).sub(SUBJECT)
                    .expiresAt(NOW.plusSeconds(3600)).build();

            Map<String, Object> claims = BffRuntimeProducer
                    .userInfoClaims(TOKEN_VALIDATOR, new IdTokenValidationBridge(TOKEN_VALIDATOR)).claims(session);

            assertAll("the raw-claims view of the validated ID token",
                    () -> assertEquals(SUBJECT, claims.get(ClaimName.SUBJECT.getName())),
                    () -> assertInstanceOf(Number.class, claims.get(ClaimName.EXPIRATION.getName()),
                            "exp keeps its native JSON number type; the mapped claim model would hand on a string"));
        }

        @Test
        @DisplayName("the user-info claim source refuses an ID token with a tampered signature (matched control)")
        void userInfoClaimsRefuseATamperedIdToken() {
            TestTokenHolder idToken = new TestTokenHolder(TokenType.ID_TOKEN,
                    ClaimControlParameter.defaultForTokenType(TokenType.ID_TOKEN));
            SessionRecord session = SessionRecord.builder().sessionId(SessionRecord.newSessionId())
                    .accessToken("access")
                    .idToken(JwtTokenTamperingUtil.applyTamperingStrategy(idToken.getRawToken(),
                            JwtTokenTamperingUtil.TamperingStrategy.MODIFY_SIGNATURE_LAST_CHAR))
                    .sub(SUBJECT).expiresAt(NOW.plusSeconds(3600)).build();
            UserInfoEndpoint.ClaimSource claimSource = BffRuntimeProducer
                    .userInfoClaims(TOKEN_VALIDATOR, new IdTokenValidationBridge(TOKEN_VALIDATOR));

            assertThrows(TokenValidationException.class, () -> claimSource.claims(session),
                    "the claims are read only off an ID token the engine validated");
        }

        @Test
        @DisplayName("the discovery cache serves a resolved document for DISCOVERY_TTL, then refreshes it")
        void discoveryCacheRefreshesAfterTheTimeToLive() {
            AtomicInteger fetches = new AtomicInteger();
            AtomicReference<Instant> now = new AtomicReference<>(NOW);
            CachingDiscoveryResolver cache = BffRuntimeProducer.cachingDiscovery(StubDiscovery.fetching(() -> {
                fetches.incrementAndGet();
                return StubDiscovery.metadata();
            }), now::get);

            cache.resolve();
            now.set(NOW.plus(BffRuntimeProducer.DISCOVERY_TTL).minusSeconds(1));
            cache.resolve();
            int withinTheTimeToLive = fetches.get();
            now.set(NOW.plus(BffRuntimeProducer.DISCOVERY_TTL).plusSeconds(1));
            cache.resolve();

            assertAll("the time to live the producer hands the engine",
                    () -> assertEquals(BffRuntimeProducer.DISCOVERY_TTL, Duration.ofHours(1)),
                    () -> assertEquals(1, withinTheTimeToLive, "a fresh document is served from the cache"),
                    () -> assertEquals(2, fetches.get(), "a document past its time to live is refreshed on use"));
        }

        @Test
        @DisplayName("while refreshes fail the last document is served for DISCOVERY_GRACE_PERIOD past its TTL, then resolution fails closed")
        void discoveryCacheServesStaleForTheGracePeriodOnly() {
            AtomicBoolean failing = new AtomicBoolean();
            AtomicReference<Instant> now = new AtomicReference<>(NOW);
            CachingDiscoveryResolver cache = BffRuntimeProducer.cachingDiscovery(StubDiscovery.fetching(() -> {
                if (failing.get()) {
                    throw new IllegalStateException("discovery refused");
                }
                return StubDiscovery.metadata();
            }), now::get);
            ProviderMetadata resolved = cache.resolve();
            failing.set(true);
            Instant expired = NOW.plus(BffRuntimeProducer.DISCOVERY_TTL);

            now.set(expired.plus(BffRuntimeProducer.DISCOVERY_GRACE_PERIOD).minusSeconds(1));
            ProviderMetadata insideGrace = cache.resolve();
            now.set(expired.plus(BffRuntimeProducer.DISCOVERY_GRACE_PERIOD).plusSeconds(1));

            assertAll("the grace period the producer hands the engine",
                    () -> assertEquals(BffRuntimeProducer.DISCOVERY_GRACE_PERIOD, Duration.ofHours(24)),
                    () -> assertEquals(resolved.issuer, insideGrace.issuer,
                            "the last document is still served just inside the grace period"),
                    () -> assertThrows(RuntimeException.class, cache::resolve,
                            "past the grace period the resolution fails closed"));
        }
    }

    @Nested
    @DisplayName("Active server-mode runtime")
    class Active {

        private final BffRuntime runtime = producer(serverModeOidc()).bffRuntime();

        @Test
        @DisplayName("Should activate the runtime and expose the session stage and CSRF defence")
        void shouldActivate() {
            assertTrue(runtime.isActive());
            assertNotNull(runtime.sessionStage());
            assertNotNull(runtime.csrfDefence());
            assertNotNull(runtime.stepUpCoordinator());
        }

        /**
         * Assembly must not perform an OIDC discovery round-trip — that is deferred to first engine
         * use, which is what lets the gateway boot without a live IdP. A bare
         * {@code assertDoesNotThrow} cannot say this: a producer that <em>did</em> resolve discovery
         * against a reachable IdP would complete just as quietly. The issuer here is therefore on
         * {@code 192.0.2.0/24} (RFC 5737 TEST-NET-1, guaranteed unroutable), so a discovery attempt
         * would burn the connect timeout instead of returning — which the preemptive bound catches.
         */
        @Test
        @DisplayName("Should assemble without resolving OIDC discovery (no live IdP required)")
        void shouldAssembleWithoutDiscovery() {
            // Arrange — a well-formed server-mode configuration whose issuer nothing can reach
            OidcConfig unreachableIssuer = OidcConfig.builder()
                    .issuer("https://192.0.2.1:9999/realms/nowhere")
                    .clientId("gateway-client")
                    .clientSecret("secret")
                    .scopes(List.of("openid"))
                    .redirectUri(REDIRECT_URI)
                    .session(OidcConfig.Session.builder().mode("server").ttlSeconds(3600).build())
                    .userInfo(OidcConfig.UserInfo.builder()
                            .path("/auth/userinfo")
                            .allowedClaims(List.of("sub", "name"))
                            .defaultView(List.of("sub"))
                            .build())
                    .login(OidcConfig.Login.builder().path("/auth/login").build())
                    .build();

            // Act
            BffRuntime assembled = assertTimeoutPreemptively(Duration.ofSeconds(10),
                    () -> producer(unreachableIssuer).bffRuntime(),
                    "assembly must not reach the IdP — a discovery round-trip against an unroutable "
                            + "issuer would exhaust the connect timeout instead of returning");

            // Assert — and what came back is a fully wired runtime, not a degraded or inert one
            assertTrue(assembled.isActive(),
                    "an unreachable issuer still yields an active runtime, because discovery is deferred");
            assertEquals(401, assembled.dispatch(ReservedEndpoint.USER_INFO,
                            new BffRuntime.ReservedHttpRequest("", null, null, null, null, null, null, null, null, "GET", QUOTA_KEY),
                            Instant.parse("2026-07-25T10:00:00Z")).status(),
                    "the reserved endpoints are wired although no discovery ever ran");
        }

        @Test
        @DisplayName("Should keep the back-channel path un-gated — an absent logout_token yields the 400 contract")
        void shouldNotGateBackchannelInServerMode() {
            BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.BACKCHANNEL_LOGOUT,
                    new BffRuntime.ReservedHttpRequest("", null, null, null, null, null, null, null, "other=value", "POST",
                            QUOTA_KEY),
                    Instant.parse("2026-07-25T10:00:00Z"));

            assertEquals(400, response.status(),
                    "the store-backed binding supports IdP destruction, so the endpoint stays open");
        }

        @Test
        @DisplayName("Should wire the user-info fold reachably — no session yields 401")
        void shouldWireUserInfo() {
            BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.USER_INFO,
                    new BffRuntime.ReservedHttpRequest("", null, null, null, null, null, null, null, null, "GET", QUOTA_KEY),
                    Instant.parse("2026-07-25T10:00:00Z"));
            assertEquals(401, response.status());
        }

        /**
         * The wiring-level half of the response-mode assertion — the seam's own behaviour, that every
         * request it starts names {@code response_mode=query}, is pinned by {@code ScopedEngineFlowsTest}.
         * <p>
         * This exists because the failure mode it guards is an <em>omission</em>, and an omission is
         * invisible to a behavioural test of the seam. The engine requests {@code response_mode=form_post}
         * unless a call names another mode, so a future refactor that started an authorization request on
         * the engine flow directly, bypassing {@link ScopedEngineFlows}, would compile, pass every seam
         * test, and quietly reintroduce the cross-site POST callback on which the {@code SameSite=Lax}
         * binding cookie is dropped.
         * <p>
         * The assertion is therefore made against the object graph the producer actually built, and it
         * is <strong>type-directed rather than name-directed</strong>: the runtime holds exactly one
         * engine {@link AuthorizationCodeFlow}, it is the one the one {@link ScopedEngineFlows} drives,
         * and the login and the widening seam each reach that seam. Renaming an engine field does not
         * break it; a second flow, or a seam wired past {@link ScopedEngineFlows}, does.
         */
        @Test
        @DisplayName("Should start every engine authorization request through the one ScopedEngineFlows")
        void shouldStartEveryAuthorizationRequestThroughTheScopedSeam() {
            AuthorizationCodeFlow engineFlow = single(reachableInstancesOf(runtime, AuthorizationCodeFlow.class),
                    "engine authorization-code flow");
            ScopedEngineFlows scopedFlows = single(reachableInstancesOf(runtime, ScopedEngineFlows.class),
                    "per-call scope seam");
            LoginFlow loginFlow = single(reachableInstancesOf(runtime, LoginFlow.class), "login flow");
            SessionWidening widening = single(reachableInstancesOf(runtime, SessionWidening.class), "session widening");

            assertAll("one flow, driven through the one seam that names response_mode=query",
                    () -> assertSame(engineFlow, single(reachableInstancesOf(scopedFlows, AuthorizationCodeFlow.class),
                            "flow behind the seam"), "the seam drives the runtime's one flow"),
                    () -> assertSame(scopedFlows, single(reachableInstancesOf(loginFlow, ScopedEngineFlows.class),
                            "seam behind the login flow"), "a login starts its request through the seam"),
                    () -> assertSame(scopedFlows, single(reachableInstancesOf(widening, ScopedEngineFlows.class),
                            "seam behind the widening"), "a widening starts its request through the seam"));
        }
    }

    /**
     * Every return-target reader of the runtime (the login flow, the session widening, the login and
     * step-up endpoints, the scope lookup) is handed the path-parameter policy of the gateway-wide
     * profile. The readers are reached through the object graph, so a reader wired with a fixed
     * policy shows up as a second value.
     */
    @Nested
    @DisplayName("Path-parameter policy of the return-target readers")
    class PathParameterPolicyWiring {

        private List<PathParameterPolicy> policiesUnder(@Nullable String profile) {
            GatewayConfig gatewayConfig = GatewayConfig.builder().version(1).oidc(serverModeOidc())
                    .securityDefaults(SecurityDefaultsConfig.builder().profile(profile).build())
                    .build();
            BffRuntime runtime = producer(gatewayConfig, TestTlsConfigurationRegistry.empty(),
                    new RouteTable(List.of()), new RecordingTimers()).bffRuntime();
            return reachableInstancesOf(runtime, PathParameterPolicy.class);
        }

        @Test
        @DisplayName("Should admit the path parameter in every reader on a lenient gateway")
        void shouldAdmitOnALenientGateway() {
            assertEquals(List.of(PathParameterPolicy.ADMIT), policiesUnder("lenient"),
                    "every reader holds ADMIT, and none a fixed REFUSE");
        }

        @ParameterizedTest(name = "security_defaults.profile {0}")
        @EnumSource(value = SecurityProfile.class, mode = EnumSource.Mode.EXCLUDE, names = "LENIENT")
        @DisplayName("Should refuse the path parameter in every reader on any other gateway")
        void shouldRefuseOnAnyOtherGateway(SecurityProfile profile) {
            assertEquals(List.of(PathParameterPolicy.REFUSE),
                    policiesUnder(profile.name().toLowerCase(Locale.ROOT)),
                    "every reader holds REFUSE");
        }

        @Test
        @DisplayName("Should refuse the path parameter where no profile is declared")
        void shouldRefuseWithoutADeclaredProfile() {
            assertEquals(List.of(PathParameterPolicy.REFUSE), policiesUnder(null));
        }
    }

    /**
     * Collects every instance of {@code target} reachable from {@code root} by walking instance
     * fields, following lambda captures so a collaborator held only inside a closure is still seen.
     * <p>
     * The walk is bounded to the gateway's and the engine's own packages: it never descends into JDK
     * or container types, which keeps it away from the strongly-encapsulated {@code java.*} modules
     * and stops it wandering through collections and class loaders. A field the JVM refuses to open
     * is skipped rather than failing the walk — the caller's non-empty assertion is what guarantees
     * the result is still meaningful.
     * <p>
     * Every caller that asserts an <em>absence</em> MUST be paired with one asserting the matching
     * presence, because an over-skipped walk returns the empty list too: only the positive control
     * distinguishes "the producer did not wire it" from "the walk could not see it".
     *
     * @param root   the assembled object graph to search
     * @param target the collaborator type to collect
     * @param <T>    the collaborator type
     * @return every reachable instance of {@code target}, in walk order
     */
    private static <T> List<T> reachableInstancesOf(Object root, Class<T> target) {
        List<T> found = new ArrayList<>();
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Object> pending = new ArrayDeque<>();
        pending.push(root);
        while (!pending.isEmpty()) {
            Object current = pending.pop();
            if (current == null || !seen.add(current)) {
                continue;
            }
            if (target.isInstance(current)) {
                found.add(target.cast(current));
                continue;
            }
            for (Class<?> type = current.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
                for (Field field : type.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) {
                        continue;
                    }
                    try {
                        field.setAccessible(true);
                        Object value = field.get(current);
                        if (value != null && isWalkable(value.getClass())) {
                            pending.push(value);
                        }
                    } catch (ReflectiveOperationException | InaccessibleObjectException _) {
                        // A field the JVM will not open tells us nothing; the non-empty assertion above
                        // is what keeps an over-skipped walk from passing vacuously. Only the two
                        // exceptions setAccessible/get can actually raise here are caught: a broader
                        // catch would swallow a genuine defect in the walk itself.
                    }
                }
            }
        }
        return found;
    }

    /** Restricts the walk to gateway and engine types — never JDK, container or collection internals. */
    private static boolean isWalkable(Class<?> type) {
        String name = type.getName();
        return name.startsWith("de.cuioss.sheriff.gateway.") || name.startsWith("de.cuioss.sheriff.token.client.");
    }

    /**
     * The one instance a walk is expected to find. Exactly one, not merely at least one: zero means
     * the caller would go on to assert nothing, and more than one means the first hit can no longer be
     * assumed to be the instance the runtime actually uses.
     *
     * @param found the result of {@link #reachableInstancesOf(Object, Class)}
     * @param what  what was searched for, for the failure message
     * @param <T>   the collaborator type
     * @return the single instance
     */
    private static <T> T single(List<T> found, String what) {
        assertEquals(1, found.size(), "exactly one " + what + " is reachable from the assembled runtime — "
                + "this test must never pass vacuously; if the producer's wiring moved, retarget the walk");
        return found.getFirst();
    }

    /**
     * Every {@link ParClient} reachable from {@code root}, the engine-owned one included. The runtime
     * dials the pushed-authorization-request endpoint through exactly two: the one the engine's
     * {@link AuthorizationCodeFlow} owns, which pushes every login and widening request
     * ({@code authorizePushed}), and the one {@link ScopedEngineFlows} owns for the RFC 9470 step-up
     * re-drive, which the engine offers no pushed entry point for. Nothing is excluded, so a third
     * client the producer or a collaborator might build is visible to the caller's count;
     * {@code pushedRequestClientsAreTheEngineFlowsAndTheStepUpSeams} pins which client belongs to which
     * leg.
     *
     * @param root the assembled object graph to search
     * @return every reachable {@link ParClient}, in walk order
     */
    private static List<ParClient> gatewayParClients(Object root) {
        return reachableInstancesOf(root, ParClient.class);
    }

    /**
     * The produced runtime tracks a long-lived relay under its session. In server mode the session
     * store the producer built reports every session it ends to the registry the runtime tracks in —
     * the two are wired together by the producer and nowhere else, so these cases reach the store
     * through the assembled object graph and end sessions on it directly.
     */
    @Nested
    @DisplayName("Session relays — the produced store reports session ends to the produced registry")
    class SessionRelays {

        private SessionRecord newSession(String sid) {
            return SessionRecord.builder().sessionId(SessionRecord.newSessionId())
                    .accessToken(Generators.letterStrings(16, 32).next())
                    .idToken(Generators.letterStrings(16, 32).next())
                    .sub(SUBJECT).sid(sid).expiresAt(Instant.now().plusSeconds(3600)).build();
        }

        @Test
        @DisplayName("server mode: a session the store destroys closes the relay tracked through the runtime")
        void serverModeStoreEndClosesTrackedRelay() {
            BffRuntime runtime = producer(serverModeOidc()).bffRuntime();
            InMemorySessionStore store = single(reachableInstancesOf(runtime, InMemorySessionStore.class),
                    "session store");
            String sid = Generators.letterStrings(8, 16).next();
            SessionRecord session = newSession(sid);
            store.create(session, "handle-" + SessionRecord.newSessionId(), Instant.now());
            AtomicInteger closes = new AtomicInteger();
            SessionRelayRegistry.Tracked relay = runtime.trackSessionRelay(session.sessionId(), session.expiresAt())
                    .orElseThrow();
            relay.onSessionEnd(closes::incrementAndGet);
            assertFalse(relay.sessionEnded(), "precondition: the runtime found the session held by the store");

            int destroyed = store.destroyBySid(sid);

            assertAll("the store's end reached the relay",
                    () -> assertEquals(1, destroyed, "the store ended the session"),
                    () -> assertEquals(1, closes.get(), "the relay's close action ran once"),
                    () -> assertTrue(relay.sessionEnded()));
        }

        @Test
        @DisplayName("server mode: the sweep removing an expired session closes the relay tracked through the runtime")
        void serverModeSweepClosesTrackedRelay() {
            BffRuntime runtime = producer(serverModeOidc()).bffRuntime();
            InMemorySessionStore store = single(reachableInstancesOf(runtime, InMemorySessionStore.class),
                    "session store");
            SessionRecord session = newSession(Generators.letterStrings(8, 16).next());
            store.create(session, "handle-" + SessionRecord.newSessionId(), Instant.now());
            AtomicInteger closes = new AtomicInteger();
            runtime.trackSessionRelay(session.sessionId(), session.expiresAt()).orElseThrow()
                    .onSessionEnd(closes::incrementAndGet);

            int swept = store.sweepExpired(session.expiresAt().plusSeconds(1));

            assertEquals(1, swept, "precondition: the sweep removed the session");
            assertEquals(1, closes.get(), "the relay's close action ran once");
        }

        @Test
        @DisplayName("server mode: a relay tracked for a session the store does not hold is ended at once")
        void serverModeLooksTheSessionUpInTheStore() {
            BffRuntime runtime = producer(serverModeOidc()).bffRuntime();

            SessionRelayRegistry.Tracked relay = runtime
                    .trackSessionRelay(SessionRecord.newSessionId(), Instant.now().plusSeconds(3600)).orElseThrow();

            assertTrue(relay.sessionEnded(), "the lookup after tracking asks the store, which holds no such session");
        }

        @Test
        @DisplayName("cookie mode: no store exists to report an end; the relay carries the session's absolute expiry")
        void cookieModeHasOnlyTheAbsoluteExpiry() {
            BffRuntime runtime = producer(cookieModeOidc()).bffRuntime();

            SessionRelayRegistry.Tracked relay = runtime
                    .trackSessionRelay(SessionRecord.newSessionId(), Instant.now().plusSeconds(3600)).orElseThrow();
            Duration untilExpiry = relay.untilAbsoluteExpiry().orElseThrow();

            assertAll("a stateless session ends for a relay at its absolute expiry only",
                    () -> assertEquals(List.of(), reachableInstancesOf(runtime, InMemorySessionStore.class),
                            "no server-side store is wired (the server-mode cases above find theirs)"),
                    () -> assertFalse(relay.sessionEnded(), "a session nothing holds server-side is not reported gone"),
                    () -> assertTrue(untilExpiry.compareTo(Duration.ofSeconds(3600)) <= 0
                            && untilExpiry.compareTo(Duration.ofSeconds(3500)) > 0,
                            "the time left is the session's own: " + untilExpiry));
        }

        @Test
        @DisplayName("tracks at most 10 000 relays and hands back nothing for the next")
        void boundsTheTrackedRelays() {
            BffRuntime runtime = producer(cookieModeOidc()).bffRuntime();
            Instant expiry = Instant.now().plusSeconds(3600);
            for (int tracked = 0; tracked < 10_000; tracked++) {
                assertTrue(runtime.trackSessionRelay("session-" + tracked, expiry).isPresent(),
                        "relay " + tracked + " is inside the bound");
            }

            assertEquals(Optional.empty(), runtime.trackSessionRelay("session-beyond", expiry));
        }
    }

    /**
     * {@code oidc.session.max_sessions_per_subject} acts: the store the producer builds applies the
     * declared bound, and the documented default when the key is omitted. Each case logs one subject in
     * repeatedly on the store reached through the assembled runtime.
     */
    @Nested
    @DisplayName("Per-subject session bound — oidc.session.max_sessions_per_subject reaches the produced store")
    class PerSubjectSessionBound {

        private InMemorySessionStore storeFor(OidcConfig.Session session) {
            OidcConfig oidc = OidcConfig.builder()
                    .issuer(ISSUER)
                    .clientId("gateway-client")
                    .clientSecret("secret")
                    .scopes(List.of("openid"))
                    .redirectUri(REDIRECT_URI)
                    .session(session)
                    .build();
            return single(reachableInstancesOf(producer(oidc).bffRuntime(), InMemorySessionStore.class),
                    "session store");
        }

        /** Logs {@link #SUBJECT} in {@code logins} times and returns the session identities in login order. */
        private List<String> logIn(InMemorySessionStore store, int logins) {
            List<String> sessionIds = new ArrayList<>();
            Instant login = Instant.now();
            for (int index = 0; index < logins; index++) {
                SessionRecord session = SessionRecord.builder().sessionId(SessionRecord.newSessionId())
                        .accessToken(Generators.letterStrings(16, 32).next())
                        .idToken(Generators.letterStrings(16, 32).next())
                        .sub(SUBJECT).expiresAt(login.plusSeconds(3600)).build();
                store.create(session, "handle-" + SessionRecord.newSessionId(), login);
                sessionIds.add(session.sessionId());
            }
            return sessionIds;
        }

        private List<String> held(InMemorySessionStore store, List<String> sessionIds) {
            return sessionIds.stream().filter(store::isHeld).toList();
        }

        @Test
        @DisplayName("a declared bound of 1 ends the subject's first session at its second login")
        void declaredBoundIsApplied() {
            InMemorySessionStore store = storeFor(
                    OidcConfig.Session.builder().mode("server").maxSessionsPerSubject(1).build());

            List<String> sessions = logIn(store, 2);

            assertEquals(List.of(sessions.get(1)), held(store, sessions),
                    "only the newest session of the subject is held");
        }

        @Test
        @DisplayName("an omitted key bounds a subject at 10: the eleventh login ends the first session")
        void omittedKeyAppliesTheDefault() {
            InMemorySessionStore store = storeFor(OidcConfig.Session.builder().mode("server").build());

            List<String> ten = logIn(store, 10);
            List<String> heldAfterTen = held(store, ten);
            List<String> eleventh = logIn(store, 1);

            assertAll("the default bound is ten sessions per subject",
                    () -> assertEquals(ten, heldAfterTen, "ten logins of one subject are all held"),
                    () -> assertEquals(ten.subList(1, 10), held(store, ten),
                            "the eleventh login ended the first session and no other"),
                    () -> assertTrue(store.isHeld(eleventh.getFirst()), "and the eleventh session is held"));
        }

        @Test
        @DisplayName("an omitted key is capped at max_sessions: a subject filling a store of 3 is not refused")
        void omittedKeyIsCappedAtMaxSessions() {
            InMemorySessionStore store = storeFor(
                    OidcConfig.Session.builder().mode("server").maxSessions(3).build());
            List<String> three = logIn(store, 3);

            List<String> fourth = assertDoesNotThrow(() -> logIn(store, 1),
                    "the subject's own bound of 3 frees a slot before the store-wide bound is tested");

            assertAll("the subject's oldest session made room",
                    () -> assertEquals(three.subList(1, 3), held(store, three)),
                    () -> assertTrue(store.isHeld(fourth.getFirst())),
                    () -> assertEquals(3, store.size()));
        }
    }

    /**
     * The by-construction guard between the cookies the produced runtime sets and the gateway cookies
     * the edge derives from the configuration ({@link GatewayCookies#of}): every name the assembled
     * session binding clears — one per cookie it sets, by its contract — plus the login-binding and the
     * logout-state cookie is a gateway cookie of the same configuration. A cookie the runtime set
     * outside that definition would be one an upstream response could overwrite.
     */
    @Nested
    @DisplayName("Gateway cookies — every cookie the produced runtime sets is a gateway cookie of its configuration")
    class GatewayCookieNames {

        private static final String CONFIGURED_NAME = "__Host-shop-session";

        /**
         * Builds the runtime for {@code session}, reads the cookie names its binding clears, and asserts
         * those names are exactly {@code expectedBindingCookies} and — with the binding and logout-state
         * cookie — all gateway cookies of the configuration the runtime was built from.
         */
        private void assertRuntimeCookiesAreGatewayCookies(OidcConfig.Session session,
                Class<? extends SessionBinding> bindingType, List<String> expectedBindingCookies) {
            OidcConfig oidc = OidcConfig.builder()
                    .issuer(ISSUER)
                    .clientId("gateway-client")
                    .clientSecret("secret")
                    .scopes(List.of("openid"))
                    .redirectUri(REDIRECT_URI)
                    .session(session)
                    .build();
            SessionBinding binding = single(reachableInstancesOf(producer(oidc).bffRuntime(), bindingType),
                    "session binding");
            List<String> bindingCookies = binding.clearingSetCookieHeaders().stream()
                    .map(clearing -> clearing.substring(0, clearing.indexOf('=')))
                    .toList();
            List<String> runtimeCookies = new ArrayList<>(bindingCookies);
            runtimeCookies.add(BindingCookieCodec.COOKIE_NAME);
            runtimeCookies.add(RpInitiatedLogout.LOGOUT_STATE_COOKIE_NAME);
            GatewayCookies gatewayCookies = GatewayCookies.of(GatewayConfig.builder().version(1).oidc(oidc).build());

            assertAll("the runtime's cookies against the configuration's gateway cookies",
                    () -> assertEquals(expectedBindingCookies, bindingCookies,
                            "precondition: the cookies the assembled binding sets"),
                    () -> assertEquals(List.of(),
                            runtimeCookies.stream().filter(name -> !gatewayCookies.matchesName(name)).toList(),
                            "no cookie the runtime sets lies outside the gateway's own cookies"));
        }

        @Test
        @DisplayName("server mode: the default session cookie, the login-binding and the logout-state cookie")
        void serverModeDefaultName() {
            assertRuntimeCookiesAreGatewayCookies(OidcConfig.Session.builder().mode("server").build(),
                    ServerSessionBinding.class, List.of(SessionCookieCodec.DEFAULT_COOKIE_NAME));
        }

        @Test
        @DisplayName("server mode: a configured cookie_name outside the reserved prefix is a gateway cookie")
        void serverModeConfiguredName() {
            assertRuntimeCookiesAreGatewayCookies(
                    OidcConfig.Session.builder().mode("server").cookieName(CONFIGURED_NAME).build(),
                    ServerSessionBinding.class, List.of(CONFIGURED_NAME));
        }

        @Test
        @DisplayName("cookie mode: the session cookie and its activity cookie are gateway cookies")
        void cookieModeDefaultName() {
            assertRuntimeCookiesAreGatewayCookies(cookieSession(null), CookieSessionBinding.class,
                    List.of(SessionCookieCodec.DEFAULT_COOKIE_NAME,
                            SessionCookieCodec.DEFAULT_COOKIE_NAME + SessionActivityCookieCodec.COOKIE_NAME_SUFFIX));
        }

        @Test
        @DisplayName("cookie mode: a configured cookie_name and its activity cookie are gateway cookies")
        void cookieModeConfiguredName() {
            assertRuntimeCookiesAreGatewayCookies(cookieSession(CONFIGURED_NAME), CookieSessionBinding.class,
                    List.of(CONFIGURED_NAME, CONFIGURED_NAME + SessionActivityCookieCodec.COOKIE_NAME_SUFFIX));
        }

        private static OidcConfig.Session cookieSession(@Nullable String cookieName) {
            return OidcConfig.Session.builder().mode("cookie").cookieName(cookieName).build();
        }
    }

    @Nested
    @DisplayName("Active cookie-mode runtime")
    class ActiveCookieMode {

        private final BffRuntime runtime = producer(cookieModeOidc()).bffRuntime();

        @Test
        @DisplayName("Should activate the runtime for session.mode=cookie, exactly as for server mode")
        void shouldActivateForCookieMode() {
            assertTrue(runtime.isActive(), "cookie mode is a recognised BFF mode, not a bearer-only gateway");
            assertNotNull(runtime.sessionStage());
            assertNotNull(runtime.csrfDefence());
            assertNotNull(runtime.stepUpCoordinator());
        }

        @Test
        @DisplayName("Should wire the same reserved endpoints — no session yields 401 from the user-info fold")
        void shouldWireTheSameReservedEndpoints() {
            BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.USER_INFO,
                    new BffRuntime.ReservedHttpRequest("", null, null, null, null, null, null, null, null, "GET", QUOTA_KEY),
                    Instant.parse("2026-07-25T10:00:00Z"));
            assertEquals(401, response.status(), "both modes drive identical wiring above the session binding");
        }

        @Test
        @DisplayName("Should still register the back-channel path, answering a deliberate uncacheable 404")
        void shouldRegisterBackchannelPathGatedTo404() {
            BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.BACKCHANNEL_LOGOUT,
                    new BffRuntime.ReservedHttpRequest("", null, null, null, null, null, null, null,
                            "logout_token=abc.def.ghi", "POST", QUOTA_KEY),
                    Instant.parse("2026-07-25T10:00:00Z"));

            assertEquals(404, response.status(),
                    "the reserved path stays registered and returns a deliberate 404, never falling through");
            assertEquals("no-store", response.headers().get("Cache-Control"),
                    "the gated outcome is served uncacheable exactly as the 200/400 outcomes are");
        }

        @Test
        @DisplayName("Should boot cookie mode without a key_file, generating a key on startup")
        void shouldBootCookieModeWithoutKey() {
            OidcConfig noKey = OidcConfig.builder()
                    .issuer(ISSUER)
                    .clientId("gateway-client")
                    .clientSecret("secret")
                    .scopes(List.of("openid"))
                    .redirectUri(REDIRECT_URI)
                    .session(OidcConfig.Session.builder().mode("cookie").build())
                    .build();

            BffRuntime generated = producer(noKey).bffRuntime();
            BffRuntime secondBoot = producer(noKey).bffRuntime();

            // isActive() and a non-null sessionStage say the runtime came up; neither says a key was
            // generated, and both are satisfied by a cookie-mode runtime that came up with no key at
            // all. Reach the codec the producer actually assembled and make it do the one thing a key
            // is for — then prove the key is fresh per startup rather than a shipped constant.
            SealedSessionCookieCodec codec = assembledCodecOf(generated);
            SealedSessionPayload session = cookieSession();
            String sealed = assertDoesNotThrow(() -> codec.seal(session));

            assertAll("cookie mode generated a usable, per-startup key",
                    () -> assertTrue(generated.isActive(),
                            "omitting the key selects generate-on-startup, a supported production mode "
                                    + "— not a boot failure"),
                    () -> assertNotNull(generated.sessionStage()),
                    () -> assertEquals(Optional.of(new SealedSessionCookieCodec.Unsealed(session)),
                            codec.unseal(sealed),
                            "the generated key seals and unseals a real session"),
                    () -> assertTrue(assembledCodecOf(secondBoot).unseal(sealed).isEmpty(),
                            "and the key is generated per startup: a second boot cannot open the first "
                                    + "boot's cookie, which a hard-coded or absent key would"));
        }

        @Test
        @DisplayName("Should seal under the provided key file, so a second boot on the same file opens the cookie")
        void shouldSealUnderTheProvidedKeyFile() {
            OidcConfig provided = cookieModeOidc();
            SealedSessionCookieCodec firstBoot = assembledCodecOf(producer(provided).bffRuntime());
            SealedSessionCookieCodec secondBoot = assembledCodecOf(producer(provided).bffRuntime());
            SealedSessionPayload session = cookieSession();

            String sealed = assertDoesNotThrow(() -> firstBoot.seal(session));

            // The matched counterpart of shouldBootCookieModeWithoutKey: a generated key cannot open the
            // first boot's cookie, so a second boot opening it proves the key came from the file.
            assertEquals(Optional.of(new SealedSessionCookieCodec.Unsealed(session)), secondBoot.unseal(sealed),
                    "two boots reading the same oidc.session.key_file seal under the same key, which is what "
                            + "lets a session survive a restart and replicas share it");
        }

        /**
         * QR-215: the producer hands the codec the issuer and the client id of the {@code oidc} block,
         * so two deployments that share the key file and the cookie name but are clients of another
         * identity provider, or another client of the same one, do not read each other's cookies. The
         * matched control is the second boot of the same deployment.
         */
        @ParameterizedTest(name = "issuer {0}, client {1}")
        @CsvSource({
                "https://other-idp.example.com, gateway-client",
                "https://idp.example.com, other-client"})
        @DisplayName("Should bind issuer and client id into the cookie: another deployment on the same key reads no session")
        void shouldBindIssuerAndClientIdIntoTheSealedCookie(String otherIssuer, String otherClientId) {
            String keyFileContent = Base64.getEncoder().encodeToString(distinctKey());
            SealedSessionCookieCodec sealing = assembledCodecOf(
                    producer(cookieModeOidcWithKey(keyFileContent, ISSUER, "gateway-client")).bffRuntime());
            SealedSessionCookieCodec sameDeployment = assembledCodecOf(
                    producer(cookieModeOidcWithKey(keyFileContent, ISSUER, "gateway-client")).bffRuntime());
            SealedSessionCookieCodec otherDeployment = assembledCodecOf(
                    producer(cookieModeOidcWithKey(keyFileContent, otherIssuer, otherClientId)).bffRuntime());
            SealedSessionPayload session = cookieSession();

            String sealed = assertDoesNotThrow(() -> sealing.seal(session));

            assertAll("one key file, two deployments",
                    () -> assertTrue(sameDeployment.unseal(sealed).isPresent(), "the same deployment reads it"),
                    () -> assertEquals(Optional.empty(), otherDeployment.unseal(sealed),
                            "the other deployment reads no session from it"));
        }

        /** Thirty-two key bytes that are no placeholder. */
        private static byte[] distinctKey() {
            byte[] key = new byte[32];
            for (int index = 0; index < key.length; index++) {
                key[index] = (byte) (0x27 + index * index);
            }
            return key;
        }

        /**
         * The single {@link SealedSessionCookieCodec} the cookie-mode producer wired, located by the
         * same bounded object-graph walk the query-mode assertions use.
         *
         * @param runtime the assembled cookie-mode runtime
         * @return the codec the producer built
         */
        private SealedSessionCookieCodec assembledCodecOf(BffRuntime runtime) {
            List<SealedSessionCookieCodec> wired =
                    reachableInstancesOf(runtime, SealedSessionCookieCodec.class);
            // Exactly one, not merely at least one. The walk de-duplicates by identity but returns every
            // DISTINCT codec, so a second one reaching the graph would leave getFirst() free to hand back
            // the codec the runtime path does not use — and every assertion built on it would then be
            // about the wrong object while still passing.
            assertEquals(1, wired.size(),
                    "the cookie-mode runtime must expose exactly one reachable SealedSessionCookieCodec — "
                            + "zero means this test would pass vacuously and the walk needs retargeting "
                            + "because the producer's wiring moved; more than one means getFirst() can no "
                            + "longer be assumed to be the codec the runtime actually seals with");
            return wired.getFirst();
        }

        /** A minimal but real cookie session; the login instant carries no sub-second part the wire form would drop. */
        private static SealedSessionPayload cookieSession() {
            return new SealedSessionPayload("raw-access-token", null, "raw-id-token", "user-sub-1",
                    null, null, null, Instant.ofEpochSecond(Instant.now().getEpochSecond()),
                    "session-nonce-material", Set.of(), Set.of());
        }

        @Test
        @DisplayName("Should abort the build with CONFIG_INVALID for a sealing key file the resolver refuses")
        void shouldAbortTheBuildOnARefusedSealingKeyFile() {
            String notBase64 = "not-base64-~~~";
            String aes128 = Base64.getEncoder().encodeToString(new byte[16]);

            assertAll("a refused sealing key file fails the boot the way a refused signing-key file does",
                    Stream.of(notBase64, aes128).map(content -> (Executable) () -> {
                        OidcConfig oidc = cookieModeOidcWithKey(content);
                        String keyFile = oidc.session().keyFile();
                        BffRuntimeProducer producer = producer(oidc);

                        GatewayException thrown = assertThrows(GatewayException.class, producer::bffRuntime);

                        String message = thrown.getMessage();
                        assertAll("the refusal of a key file holding '" + content + "'",
                                () -> assertEquals(EventType.CONFIG_INVALID, thrown.getEventType()),
                                () -> assertTrue(message.contains("oidc.session.key_file"),
                                        "the refusal must name the configuration field: " + message),
                                () -> assertFalse(message.contains(keyFile),
                                        "the configured path is never echoed: " + message),
                                () -> assertFalse(message.contains(content),
                                        "the file content is never echoed: " + message));
                    }));
        }
    }

    /**
     * The engine {@link CachingDiscoveryResolver} whose state the producer publishes for readiness, as a
     * gateway-owned {@link GatewayReadinessCheck.DiscoveryState} view rather than as a bean of the engine
     * type: an active runtime in either session mode gets the one resolver its engine legs resolve through, which
     * runtime assembly leaves {@code NOT_ATTEMPTED} because boot never resolves the provider metadata;
     * a gateway without an active runtime has none. The cache's fixed time to live and grace period are
     * pinned against the real engine cache. The transitions driven by an engine use against a live
     * provider are exercised against the stub identity provider in {@code StubIdentityProviderRuntime}.
     */
    @Nested
    @DisplayName("Discovery resolver — the cached provider metadata the producer publishes")
    class DiscoveryResolverPublication {

        @Test
        @DisplayName("runtime assembly leaves the resolver not-attempted in server and cookie mode")
        void assemblyLeavesTheResolverNotAttempted() {
            assertAll("boot does not depend on the identity provider",
                    Stream.of(serverModeOidc(), cookieModeOidc()).map(oidc -> (Executable) () -> {
                        BffRuntimeProducer producer = producer(oidc);

                        BffRuntime runtime = producer.bffRuntime();
                        CachingDiscoveryResolver resolver = producer.discoveryResolver();

                        assertAll("the resolver of a freshly assembled runtime for " + oidc.session(),
                                () -> assertTrue(runtime.isActive(), "precondition: the runtime is active"),
                                () -> assertSame(resolver, producer.discoveryResolver(),
                                        "the runtime and readiness share one resolver"),
                                () -> assertEquals(DiscoveryCacheStatus.State.NOT_ATTEMPTED,
                                        producer.discoveryState().state(),
                                        "the published readiness view reads that resolver and resolves nothing"),
                                () -> assertEquals(DiscoveryCacheStatus.State.NOT_ATTEMPTED,
                                        resolver.status().state(), "assembly resolves no provider metadata"));
                    }));
        }

        @Test
        @DisplayName("a bearer-only gateway has no discovery resolver")
        void bearerOnlyHasNoResolver() {
            RecordingProducer producer = new RecordingProducer(GatewayConfig.builder().version(1).build(),
                    TOKEN_VALIDATOR);

            assertAll("no oidc block, no BFF runtime, no discovery datum",
                    () -> assertFalse(producer.bffRuntime().isActive(), "precondition: the runtime is inert"),
                    () -> assertThrows(IllegalStateException.class, producer::discoveryResolver),
                    () -> assertThrows(IllegalStateException.class, producer::discoveryState,
                            "no resolver, so no readiness view to publish"));
        }

        @Test
        @DisplayName("a session mode without a redirect_uri builds no runtime and has no discovery resolver")
        void inactiveModeHasNoResolver() {
            OidcConfig withoutRedirect = OidcConfig.builder()
                    .issuer(ISSUER)
                    .clientId("gateway-client")
                    .clientSecret("secret")
                    .scopes(List.of("openid"))
                    .session(OidcConfig.Session.builder().mode("server").build())
                    .build();
            BffRuntimeProducer producer = producer(withoutRedirect);

            assertAll("the resolver follows the activation predicate, not the mere presence of a mode",
                    () -> assertFalse(producer.bffRuntime().isActive(), "precondition: the runtime is inert"),
                    () -> assertFalse(BffRuntimeProducer.isBffMode(withoutRedirect),
                            "readiness shares the predicate and reports no discovery datum"),
                    () -> assertThrows(IllegalStateException.class, producer::discoveryResolver));
        }

        @Test
        @DisplayName("the discovery cache values are the fixed operator decision: TTL 1 h, grace 24 h, retry 30 s")
        void discoveryCacheValuesArePinned() {
            assertAll("ADR-0084",
                    () -> assertEquals(BffRuntimeProducer.DISCOVERY_TTL, Duration.ofHours(1)),
                    () -> assertEquals(BffRuntimeProducer.DISCOVERY_GRACE_PERIOD, Duration.ofHours(24)),
                    () -> assertEquals(BffRuntimeProducer.DISCOVERY_MIN_REFRESH_INTERVAL, Duration.ofSeconds(30)));
        }

        @Test
        @DisplayName("cached metadata is served within the TTL and re-resolved after it")
        void cachedMetadataIsReResolvedAfterTheTtl() {
            AtomicInteger fetches = new AtomicInteger();
            AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-11-24T10:00:00Z"));
            CachingDiscoveryResolver resolver = StubDiscovery.caching(() -> {
                fetches.incrementAndGet();
                return StubDiscovery.metadata();
            }, BffRuntimeProducer.DISCOVERY_TTL, BffRuntimeProducer.DISCOVERY_GRACE_PERIOD, now::get);
            Instant resolvedAt = now.get();

            resolver.resolve();
            now.set(resolvedAt.plus(BffRuntimeProducer.DISCOVERY_TTL).minusSeconds(1));
            resolver.resolve();
            int withinTtl = fetches.get();
            now.set(resolvedAt.plus(BffRuntimeProducer.DISCOVERY_TTL).plusSeconds(1));
            resolver.resolve();

            assertAll("the TTL governs the refresh",
                    () -> assertEquals(1, withinTtl, "a fresh document is served from the cache"),
                    () -> assertEquals(2, fetches.get(), "a stale document is re-resolved on the next use"));
        }

        @Test
        @DisplayName("a resolution failure inside the grace period serves the last metadata, past it fails closed")
        void failureInsideGraceServesLastMetadata() {
            AtomicBoolean failing = new AtomicBoolean();
            AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-11-24T10:00:00Z"));
            ProviderMetadata first = StubDiscovery.metadata();
            CachingDiscoveryResolver resolver = StubDiscovery.caching(() -> {
                if (failing.get()) {
                    throw new IllegalStateException("discovery refused");
                }
                return first;
            }, BffRuntimeProducer.DISCOVERY_TTL, BffRuntimeProducer.DISCOVERY_GRACE_PERIOD, now::get);
            Instant resolvedAt = now.get();
            resolver.resolve();

            failing.set(true);
            now.set(resolvedAt.plus(BffRuntimeProducer.DISCOVERY_TTL).plusSeconds(1));
            ProviderMetadata servedInGrace = resolver.resolve();
            DiscoveryCacheStatus.State stateInGrace = resolver.status().state();
            now.set(resolvedAt.plus(BffRuntimeProducer.DISCOVERY_TTL).plus(BffRuntimeProducer.DISCOVERY_GRACE_PERIOD)
                    .plusSeconds(1));

            assertAll("the grace period bounds the stale document",
                    () -> assertEquals(first.tokenEndpoint, servedInGrace.tokenEndpoint,
                            "the last document is served while refreshes fail — the failing fetch supplies none"),
                    () -> assertEquals(DiscoveryCacheStatus.State.FAILED, stateInGrace,
                            "readiness reports the failed refresh"),
                    () -> assertThrows(RuntimeException.class, resolver::resolve,
                            "past TTL plus grace the resolution fails closed"));
        }
    }

    /**
     * {@code oidc.step_up.path} is proven to <em>act</em>, not just parse: the reserved-path registry
     * the edge builds from the same {@link OidcConfig} resolves the configured path to
     * {@link ReservedEndpoint#STEP_UP}, and the runtime the producer assembled dispatches that kind to a
     * wired {@link StepUpEndpoint} in both session modes. Deleting the key turns
     * {@link #shouldDispatchConfiguredPathInBothModes()} red at the registry leg; the omitted-key case
     * is the matched control.
     */
    @Nested
    @DisplayName("Step-up path (oidc.step_up.path)")
    class StepUpPath {

        private static final String OIDC_HOST = "gw.example.com";
        private static final String STEP_UP_PATH = "/auth/step-up";
        private static final Instant NOW = Instant.parse("2026-09-25T10:00:00Z");

        private static OidcConfig withStepUpPath(OidcConfig base, @Nullable String path) {
            return new OidcConfig(base.issuer(), base.clientId(), base.clientSecret(), base.scopes(),
                    base.redirectUri(), base.logout(), base.session(), OidcConfig.StepUp.builder().path(path).build(),
                    base.userInfo(), base.login(), base.clientAuthentication(), base.senderConstraint(),
                    base.backChannelOrigin(), base.backChannelAllowInsecureHttp(), base.allowedEgressHosts());
        }

        @Test
        @DisplayName("Should dispatch a configured step-up path to a wired endpoint in server and cookie mode")
        void shouldDispatchConfiguredPathInBothModes() {
            List<OidcConfig> modes = List.of(withStepUpPath(serverModeOidc(), STEP_UP_PATH),
                    withStepUpPath(cookieModeOidc(), STEP_UP_PATH));

            assertAll("every session mode registers and dispatches STEP_UP",
                    modes.stream().map(oidc -> (Executable) () -> {
                        assertEquals(Optional.of(ReservedEndpoint.STEP_UP),
                                ReservedPathRegistry.from(oidc).match(OIDC_HOST, STEP_UP_PATH),
                                "the configured key reserves the step-up path on the OIDC host");
                        BffRuntime runtime = producer(oidc).bffRuntime();
                        BffRuntime.ReservedHttpResponse response = runtime.dispatch(ReservedEndpoint.STEP_UP,
                                new BffRuntime.ReservedHttpRequest("", null, null, null, null, "/orders", null, null,
                                        null, "GET", QUOTA_KEY), NOW);
                        assertEquals(401, response.status(),
                                "a wired step-up endpoint answers a request without a session 401");
                        assertEquals("application/problem+json", response.headers().get("Content-Type"));
                        assertTrue(response.locationOptional().isEmpty(), "never an IdP redirect without a session");
                        assertTrue(response.bodyOptional().isPresent(), "the problem body is rendered");
                        assertEquals(1, reachableInstancesOf(runtime, StepUpEndpoint.class).size(),
                                "exactly one step-up endpoint is wired");
                    }));
        }

        @Test
        @DisplayName("Should reserve no step-up path when the key is omitted (matched control)")
        void shouldReserveNothingWithoutKey() {
            OidcConfig omitted = withStepUpPath(serverModeOidc(), null);

            assertAll("an omitted key registers no STEP_UP endpoint",
                    () -> assertTrue(ReservedPathRegistry.from(omitted).match(OIDC_HOST, STEP_UP_PATH).isEmpty()),
                    () -> assertFalse(ReservedPathRegistry.reservedPaths(omitted).contains(STEP_UP_PATH)));
        }

        /**
         * The step-up endpoint and the callback's interactive re-drive go through the same widening
         * coordinator — one {@link SessionWidening} per runtime. A second instance would carry its own
         * collaborators and let the two legs drift apart.
         */
        @Test
        @DisplayName("Should build the step-up endpoint over the runtime's single SessionWidening")
        void shouldShareTheSingleSessionWidening() {
            BffRuntime runtime = producer(withStepUpPath(serverModeOidc(), STEP_UP_PATH)).bffRuntime();

            List<StepUpEndpoint> endpoints = reachableInstancesOf(runtime, StepUpEndpoint.class);
            assertEquals(1, endpoints.size(), "the walk must see the step-up endpoint, or this test is vacuous");
            List<SessionWidening> fromRuntime = reachableInstancesOf(runtime, SessionWidening.class);
            List<SessionWidening> fromStepUp = reachableInstancesOf(endpoints.getFirst(), SessionWidening.class);

            assertAll("one widening coordinator, shared",
                    () -> assertEquals(1, fromRuntime.size(), "exactly one SessionWidening per runtime"),
                    () -> assertEquals(1, fromStepUp.size()),
                    () -> assertSame(fromRuntime.getFirst(), fromStepUp.getFirst(),
                            "the step-up endpoint holds the runtime's own instance"));
        }
    }

    /**
     * The session stage's scope enforcement is proven to be <em>wired</em> by the producer: the
     * scope-refresh seam drives the very coordinator the near-expiry seam drives (or nothing at all when
     * refresh is switched off), and {@code oidc.step_up.path} reaches the stage's {@code 403} answer.
     * The widening seam needs a resolvable discovery document and is therefore asserted beside the
     * other fixture-backed tests, in {@code OidcBackChannelTls}.
     * <p>
     * The step-up assertions are behavioural: a live session is bound through the binding the assembled
     * runtime actually holds and a request is driven through the assembled stage, so deleting the key
     * — or the producer no longer passing it — turns {@link #shouldNameConfiguredStepUpPathOn403()} red.
     * {@link #shouldNameNoStepUpUrlWithoutKey()} is the matched control.
     */
    @Nested
    @DisplayName("Session-route scope enforcement wiring (scope seams and oidc.step_up.path)")
    class SessionRouteScopeWiring {

        private static final String STEP_UP_PATH = "/auth/step-up";
        private static final String OPENID_SCOPE = "openid";
        private static final String NEEDED_SCOPE = "orders:read";

        @Test
        @DisplayName("Should drive the near-expiry and the scope-refresh seam through one coordinator in server and cookie mode")
        void shouldDriveBothRefreshSeamsThroughOneCoordinator() {
            assertAll("one coordinator per runtime, behind both stage seams",
                    Stream.of(serverModeOidc(), cookieModeOidc()).map(oidc -> (Executable) () -> {
                        SessionAuthenticationStage stage = producer(oidc).bffRuntime().sessionStage();

                        List<TokenRefreshCoordinator> behindScopeSeam = reachableInstancesOf(
                                singleSeam(stage, SessionAuthenticationStage.ScopeRefresh.class),
                                TokenRefreshCoordinator.class);
                        List<TokenRefreshCoordinator> behindNearExpirySeam = reachableInstancesOf(
                                singleSeam(stage, SessionAuthenticationStage.TokenRefresh.class),
                                TokenRefreshCoordinator.class);

                        assertEquals(1, behindNearExpirySeam.size(),
                                "the walk must see the near-expiry coordinator, or this test is vacuous");
                        assertEquals(1, behindScopeSeam.size(), "the scope seam is bound to a coordinator");
                        assertSame(behindNearExpirySeam.getFirst(), behindScopeSeam.getFirst(),
                                "both seams share one coordinator");
                    }));
        }

        @Test
        @DisplayName("Should bind a scope seam that reaches no coordinator and keeps the session when refresh.enabled is false")
        void shouldBindPassThroughScopeSeamWhenRefreshDisabled() {
            SessionAuthenticationStage stage = producer(refreshOidc(Boolean.FALSE)).bffRuntime().sessionStage();
            SessionAuthenticationStage.ScopeRefresh scopeSeam =
                    singleSeam(stage, SessionAuthenticationStage.ScopeRefresh.class);
            SessionRecord live = SessionRecord.builder()
                    .sessionId(SessionRecord.newSessionId())
                    .accessToken(token())
                    .idToken(token())
                    .sub(SUBJECT)
                    .expiresAt(Instant.now().plus(Duration.ofHours(1)))
                    .activeScopes(Set.of(OPENID_SCOPE))
                    .grantedScopes(Set.of(OPENID_SCOPE, NEEDED_SCOPE))
                    .build();

            SessionAuthenticationStage.RefreshResult result =
                    scopeSeam.refreshForScopes(live, null, Set.of(OPENID_SCOPE, NEEDED_SCOPE), Instant.now());

            assertAll("with refresh off the stage goes straight to widening",
                    () -> assertTrue(reachableInstancesOf(scopeSeam, TokenRefreshCoordinator.class).isEmpty(),
                            "no coordinator sits behind the scope seam"),
                    () -> assertSame(live, assertInstanceOf(SessionAuthenticationStage.RefreshResult.Mediate.class,
                                    result, "the seam keeps the session").boundSession().session(),
                            "the still under-scoped session is handed back unchanged"));
        }

        @Test
        @DisplayName("Should name the configured step-up path on a session route's 403 in server and cookie mode")
        void shouldNameConfiguredStepUpPathOn403() {
            assertAll("oidc.step_up.path reaches the stage in every session mode",
                    Stream.of(serverModeOidc(), cookieModeOidc()).map(base -> (Executable) () -> {
                        GatewayException thrown =
                                refuseUnderScopedApiCall(StepUpPath.withStepUpPath(base, STEP_UP_PATH));

                        assertEquals(EventType.SCOPE_MISSING, thrown.getEventType(),
                                "the assembled stage refuses the under-scoped API call 403");
                        assertEquals(List.of(NEEDED_SCOPE),
                                thrown.getProblemExtensions().get(SessionAuthenticationStage.MISSING_SCOPES_MEMBER),
                                "the missing scope is named");
                        assertEquals(STEP_UP_PATH + "?returnUrl=%2Forders%2Flist",
                                thrown.getProblemExtensions().get(SessionAuthenticationStage.STEP_UP_URL_MEMBER),
                                "the configured path is the one the answer names");
                    }));
        }

        @Test
        @DisplayName("Should name no step-up URL when oidc.step_up.path is omitted (matched control)")
        void shouldNameNoStepUpUrlWithoutKey() {
            GatewayException thrown = refuseUnderScopedApiCall(serverModeOidc());

            assertEquals(Map.of(SessionAuthenticationStage.MISSING_SCOPES_MEMBER, List.of(NEEDED_SCOPE)),
                    thrown.getProblemExtensions(),
                    "an omitted key leaves the refusal without a step-up URL");
        }

        /**
         * Drives an API call through the assembled session stage with a live session that carries
         * {@code openid} only, on a route that additionally needs {@link #NEEDED_SCOPE}. The scope was
         * never granted, so no refresh can obtain it and the stage refuses.
         */
        private GatewayException refuseUnderScopedApiCall(OidcConfig oidc) {
            BffRuntime runtime = producer(oidc).bffRuntime();
            String cookieHeader = bindLiveSession(runtime, Set.of(OPENID_SCOPE));
            PipelineRequest request = sessionRouteRequest(cookieHeader, "application/json",
                    Set.of(OPENID_SCOPE, NEEDED_SCOPE));
            SessionAuthenticationStage stage = runtime.sessionStage();

            return assertThrows(GatewayException.class, () -> stage.process(request),
                    "an under-scoped API call must be refused, never relayed");
        }

        /** The one seam of {@code seamType} the assembled stage holds. */
        private static <T> T singleSeam(SessionAuthenticationStage stage, Class<T> seamType) {
            List<T> seams = reachableInstancesOf(stage, seamType);
            assertEquals(1, seams.size(), "exactly one " + seamType.getSimpleName() + " is reachable from the "
                    + "assembled session stage — if the producer's wiring moved, retarget the walk");
            return seams.getFirst();
        }
    }

    /**
     * Binds a live session whose active and granted scope sets are both {@code scopes} through the
     * binding the assembled runtime actually holds, and returns the request {@code Cookie} header that
     * presents it. Mode-neutral: a server-mode binding stores the record and a cookie-mode binding
     * seals it. The session carries no refresh token, so the near-expiry seam hands it back without
     * ever parsing its opaque access token.
     */
    private static String bindLiveSession(BffRuntime runtime, Set<String> scopes) {
        List<SessionBinding> bindings = reachableInstancesOf(runtime.sessionStage(), SessionBinding.class);
        assertEquals(1, bindings.size(), "exactly one session binding is reachable from the assembled session "
                + "stage — if the producer's wiring moved, retarget the walk");
        Instant now = Instant.now();
        SessionBinding.BoundSession bound = bindings.getFirst().bind(SessionRecord.builder()
                .sessionId(SessionRecord.newSessionId())
                .accessToken(token())
                .idToken(token())
                .sub(SUBJECT)
                .expiresAt(now.plus(Duration.ofHours(1)))
                .activeScopes(scopes)
                .grantedScopes(scopes)
                .build(), now);
        return bound.setCookieHeaders().getFirst().split(";", 2)[0];
    }

    /** A request on a {@code require: session} route at {@code /orders/list} needing {@code neededScopes}. */
    private static PipelineRequest sessionRouteRequest(String cookieHeader, String accept, Set<String> neededScopes) {
        PipelineRequest request = PipelineRequest.builder()
                .method(HttpMethod.GET)
                .requestPath("/orders/list")
                .queryParameters(List.of())
                .headers(Map.of("cookie", List.of(cookieHeader), "accept", List.of(accept)))
                .build();
        request.canonicalPath(new CanonicalPath("/orders/list", "/orders/list"));
        request.selectedRoute(sessionRoute(neededScopes));
        return request;
    }

    /** The {@code require: session} proxy route under {@code /orders} needing {@code neededScopes}. */
    private static Route sessionRoute(Set<String> neededScopes) {
        return Route.builder().id("orders")
                .match(MatchConfig.builder().pathPrefix("/orders").build())
                .effectiveAuth(AuthConfig.builder().require(Require.SESSION).build())
                .neededScopes(neededScopes)
                .upstream(new ResolvedUpstream("https", "orders.example", 443, ""))
                .build();
    }

    /**
     * {@code oidc.session.refresh.enabled} is the switch for the whole transparent-refresh path, and
     * this is where it is proven to <em>act</em> rather than merely parse: the key was carried in the
     * config model and in every BFF descriptor while {@link BffRuntimeProducer} read only
     * {@code leewaySeconds()}, so setting it to {@code false} changed nothing at all.
     * <p>
     * The assertion is made against the object graph the producer actually built, because the
     * failure mode is an <em>omission</em> — a producer that silently stopped consulting the key
     * would keep assembling a coordinator and keep every behavioural test green. The three cases
     * below are a matched control set: the disabled case asserts an absence, and the two enabled
     * cases (explicit {@code true}, and the omitted-key default) are what prove the walk can see a
     * coordinator when one is wired, so the absence means "not assembled" and not "not found".
     */
    @Nested
    @DisplayName("Transparent-refresh switch (oidc.session.refresh.enabled)")
    class RefreshSwitch {

        @Test
        @DisplayName("Should assemble the refresh coordinator when refresh.enabled is true")
        void shouldWireCoordinatorWhenEnabled() {
            assertFalse(coordinatorsFor(refreshOidc(Boolean.TRUE)).isEmpty(),
                    "an explicitly enabled refresh must reach the stage's refresh seam");
        }

        @Test
        @DisplayName("Should default to enabled when the key — or the whole refresh block — is omitted")
        void shouldDefaultToEnabled() {
            assertAll("an absent declaration resolves the documented default: refresh on",
                    () -> assertFalse(coordinatorsFor(refreshOidc(null)).isEmpty(),
                            "a refresh block declaring only leeway_seconds keeps refresh on"),
                    () -> assertFalse(coordinatorsFor(serverModeOidc()).isEmpty(),
                            "no refresh block at all resolves the same default"));
        }

        @Test
        @DisplayName("Should assemble no refresh coordinator at all when refresh.enabled is false")
        void shouldOmitCoordinatorWhenDisabled() {
            BffRuntime disabled = producer(refreshOidc(Boolean.FALSE)).bffRuntime();

            assertTrue(disabled.isActive(),
                    "turning refresh off is a policy choice, not a de-activation — the BFF stays wired");
            assertTrue(reachableInstancesOf(disabled, TokenRefreshCoordinator.class).isEmpty(),
                    "refresh.enabled=false must leave no coordinator in the graph; one that is present "
                            + "but unreachable would still hold the engine RefreshFlow and the leeway");
        }

        private List<TokenRefreshCoordinator> coordinatorsFor(OidcConfig oidc) {
            return reachableInstancesOf(producer(oidc).bffRuntime(), TokenRefreshCoordinator.class);
        }
    }

    /**
     * The ended-refresh-token marker is selected by session mode: cookie mode binds the bounded marker
     * that refuses a replayed ended token locally, server mode the inert one. The selection is asserted
     * through what each marker does, and the assembled runtime is walked to prove the selected marker is
     * the one the coordinator actually holds.
     */
    @Nested
    @DisplayName("Ended refresh-token marker by session mode")
    class EndedRefreshTokenMarker {

        private static final Instant NOW = Instant.parse("2026-07-25T10:00:00Z");

        @Test
        @DisplayName("Should bind a marker that remembers an ended token in cookie mode")
        void shouldBindBoundedMarkerInCookieMode() {
            EndedRefreshTokens marker = BffRuntimeProducer.endedRefreshTokens(sessionOf(cookieModeOidc()));
            String refreshToken = token();

            marker.markEnded(refreshToken, NOW.plusSeconds(3600), NOW);

            assertTrue(marker.isEnded(refreshToken, NOW), "cookie mode must refuse a replayed ended token locally");
        }

        @Test
        @DisplayName("Should bind a marker that remembers nothing in server mode")
        void shouldBindInertMarkerInServerMode() {
            EndedRefreshTokens marker = BffRuntimeProducer.endedRefreshTokens(sessionOf(serverModeOidc()));
            String refreshToken = token();

            marker.markEnded(refreshToken, NOW.plusSeconds(3600), NOW);

            assertFalse(marker.isEnded(refreshToken, NOW),
                    "server mode destroys the stored session, so the marker must stay inert");
        }

        @Test
        @DisplayName("Should hand the mode's marker to the assembled refresh coordinator")
        void shouldWireMarkerIntoAssembledCoordinator() {
            List<EndedRefreshTokens> cookieMarkers =
                    reachableInstancesOf(producer(cookieModeOidc()).bffRuntime(), EndedRefreshTokens.class);
            List<EndedRefreshTokens> serverMarkers =
                    reachableInstancesOf(producer(serverModeOidc()).bffRuntime(), EndedRefreshTokens.class);

            assertAll("each mode's coordinator holds exactly its own marker",
                    () -> assertEquals(1, cookieMarkers.size(), "cookie mode assembles one marker"),
                    () -> assertInstanceOf(BoundedEndedRefreshTokens.class, cookieMarkers.getFirst()),
                    () -> assertEquals(List.of(EndedRefreshTokens.inert()), serverMarkers,
                            "server mode assembles the inert marker"));
        }

        private static OidcConfig.Session sessionOf(OidcConfig oidc) {
            return Objects.requireNonNull(oidc.session(), "session");
        }
    }

    /**
     * {@code oidc.session.refresh.on_failure} is proven to <em>act</em>: the key was declared on the
     * config model and in the documentation while no main-code class read it. The assembled runtime is
     * walked for the policy the stage actually holds, so deleting the key from the reject descriptor —
     * or the producer no longer passing it — turns {@link #shouldHandDeclaredRejectToTheStage()} red; the
     * omitted-key case is the matched control proving the walk sees the policy at all.
     */
    @Nested
    @DisplayName("Refresh-failure policy (oidc.session.refresh.on_failure)")
    class OnFailurePolicy {

        @Test
        @DisplayName("Should hand a declared on_failure: reject to the assembled session stage")
        void shouldHandDeclaredRejectToTheStage() {
            List<SessionAuthenticationStage.OnFailure> policies = reachableInstancesOf(
                    producer(onFailureOidc("reject")).bffRuntime(), SessionAuthenticationStage.OnFailure.class);

            assertEquals(List.of(SessionAuthenticationStage.OnFailure.REJECT), policies,
                    "the declared reject must be the one policy the stage holds");
        }

        @Test
        @DisplayName("Should default to reauthenticate when on_failure is omitted (matched control)")
        void shouldDefaultToReauthenticate() {
            List<SessionAuthenticationStage.OnFailure> policies = reachableInstancesOf(
                    producer(onFailureOidc(null)).bffRuntime(), SessionAuthenticationStage.OnFailure.class);

            assertEquals(List.of(SessionAuthenticationStage.OnFailure.REAUTHENTICATE), policies,
                    "an omitted key resolves the documented default, and the walk can see the policy");
        }

        @Test
        @DisplayName("Should resolve both declared spellings and the omitted key")
        void shouldResolveDeclaredSpellings() {
            assertAll("the two schema spellings and the omitted key",
                    () -> assertEquals(SessionAuthenticationStage.OnFailure.REAUTHENTICATE,
                            BffRuntimeProducer.onFailurePolicy("reauthenticate")),
                    () -> assertEquals(SessionAuthenticationStage.OnFailure.REJECT,
                            BffRuntimeProducer.onFailurePolicy("reject")),
                    () -> assertEquals(SessionAuthenticationStage.OnFailure.REAUTHENTICATE,
                            BffRuntimeProducer.onFailurePolicy(null)));
        }

        @Test
        @DisplayName("Should refuse an unrecognised on_failure rather than silently defaulting")
        void shouldRefuseUnrecognisedValue() {
            GatewayException thrown = assertThrows(GatewayException.class,
                    () -> BffRuntimeProducer.onFailurePolicy("ignore"));

            assertEquals(EventType.CONFIG_INVALID, thrown.getEventType());
            assertTrue(thrown.getMessage().contains("oidc.session.refresh.on_failure"),
                    "the refusal must name the key: " + thrown.getMessage());
        }

        /**
         * The schema and the runtime mapping each declare the {@code on_failure} spellings, and nothing
         * but this contract ties the two: a schema-admitted value the mapping refuses would fail boot on a
         * document validation accepted, and a mapped value the schema rejects would be unreachable. The
         * enum is read structurally through {@link #ON_FAILURE_ENUM_POINTER} off the bundled classpath
         * copy, the way {@code DocumentedSetsContractTest} binds the {@code Require} posture set.
         */
        @Test
        @DisplayName("Should resolve every on_failure value the bundled schema admits onto exactly the stage's policies")
        void shouldBindSchemaEnumToRuntimePolicy() {
            JsonNode declared = bundledOnFailureEnum();

            assertOnFailureEnumBound(declared, GATEWAY_SCHEMA_RESOURCE);
        }

        /**
         * The negative control for {@link #shouldBindSchemaEnumToRuntimePolicy()}: a copy of the shipped
         * enum carrying a value the mapping does not know must be refused by the same assertion, so the
         * resolution half cannot pass vacuously; and a copy missing one spelling must be refused by the
         * policy-coverage half.
         */
        @Test
        @DisplayName("Should refuse a schema enum that admits an unmapped value or omits a mapped one (negative control)")
        void shouldRefuseDriftedSchemaEnum() {
            ArrayNode widened = bundledOnFailureEnum().deepCopy();
            widened.add("ignore");
            ArrayNode narrowed = bundledOnFailureEnum().deepCopy();
            narrowed.remove(narrowed.size() - 1);

            assertAll("both directions of drift are detected",
                    () -> assertThrows(AssertionError.class,
                            () -> assertOnFailureEnumBound(widened, "a widened copy of " + GATEWAY_SCHEMA_RESOURCE),
                            "a schema value the runtime mapping refuses must fail the contract"),
                    () -> assertThrows(AssertionError.class,
                            () -> assertOnFailureEnumBound(narrowed, "a narrowed copy of " + GATEWAY_SCHEMA_RESOURCE),
                            "a runtime policy the schema no longer admits must fail the contract"));
        }

        private static ArrayNode bundledOnFailureEnum() {
            JsonNode schema;
            try (InputStream in = BffRuntimeProducerTest.class.getResourceAsStream(GATEWAY_SCHEMA_RESOURCE)) {
                assertNotNull(in, "the bundled schema " + GATEWAY_SCHEMA_RESOURCE + " is not on the test classpath");
                schema = new ObjectMapper().readTree(in);
            } catch (IOException e) {
                throw new UncheckedIOException("cannot read the bundled schema " + GATEWAY_SCHEMA_RESOURCE, e);
            }
            return assertInstanceOf(ArrayNode.class, schema.at(ON_FAILURE_ENUM_POINTER), GATEWAY_SCHEMA_RESOURCE
                    + ": nothing array-valued resolves at " + ON_FAILURE_ENUM_POINTER + ", so the on_failure"
                    + " schema-to-policy contract has nothing to bind. Update ON_FAILURE_ENUM_POINTER to where the"
                    + " schema now declares the enum");
        }

        private static void assertOnFailureEnumBound(JsonNode declared, String label) {
            assertFalse(declared.isEmpty(), label + ": " + ON_FAILURE_ENUM_POINTER + " resolved to an empty array,"
                    + " so the contract would pass vacuously");
            Set<SessionAuthenticationStage.OnFailure> resolved = EnumSet.noneOf(SessionAuthenticationStage.OnFailure.class);
            for (JsonNode value : declared) {
                String spelling = value.asText();
                resolved.add(assertDoesNotThrow(() -> BffRuntimeProducer.onFailurePolicy(spelling),
                        label + " admits on_failure '" + spelling + "' at " + ON_FAILURE_ENUM_POINTER
                                + ", but BffRuntimeProducer.onFailurePolicy refuses it — a document the schema"
                                + " validates would fail boot"));
            }
            assertEquals(EnumSet.allOf(SessionAuthenticationStage.OnFailure.class), resolved,
                    label + " at " + ON_FAILURE_ENUM_POINTER + " does not resolve onto every"
                            + " SessionAuthenticationStage.OnFailure constant through BffRuntimeProducer.onFailurePolicy"
                            + " — a runtime policy the schema does not admit is unreachable configuration");
            assertEquals(SessionAuthenticationStage.OnFailure.values().length, declared.size(),
                    label + " at " + ON_FAILURE_ENUM_POINTER + " declares " + declared.size() + " entries for "
                            + SessionAuthenticationStage.OnFailure.values().length
                            + " SessionAuthenticationStage.OnFailure constants — a duplicate or an extra spelling"
                            + " a set comparison cannot see");
        }

        private OidcConfig onFailureOidc(@Nullable String onFailure) {
            return refreshOidc(Boolean.TRUE, onFailure);
        }
    }

    /**
     * {@code oidc.login.default_return_url} is proven to <em>act</em>: the assembled runtime is walked
     * for the {@link LoginFlow} it actually holds (the login-initiation endpoint and the session stage's
     * login seam both reach it), and the step-up coordinator is read for the fallback it was built with.
     * Deleting the key from the declaring descriptor — or the producer no longer passing it — turns
     * {@link #shouldHandDeclaredDefaultToLoginFlowAndStepUp()} red; the omitted-key case is the matched
     * control proving the walk sees the flow at all and that the fallback is {@code /}.
     */
    @Nested
    @DisplayName("Post-login default return URL (oidc.login.default_return_url)")
    class DefaultReturnUrl {

        private static final String CONFIGURED_DEFAULT = "/home";

        @Test
        @DisplayName("Should hand a declared default_return_url to the login flow and the step-up coordinator")
        void shouldHandDeclaredDefaultToLoginFlowAndStepUp() {
            BffRuntime runtime = producer(loginOidc(OidcConfig.Login.builder()
                    .path("/auth/login").defaultReturnUrl(CONFIGURED_DEFAULT).build())).bffRuntime();

            assertLoginFlowsFallBackTo(runtime, CONFIGURED_DEFAULT);
            assertEquals(CONFIGURED_DEFAULT, stepUpFallback(runtime),
                    "the step-up re-drive falls back to the same configured target");
        }

        @Test
        @DisplayName("Should fall back to '/' when default_return_url is omitted (matched control)")
        void shouldFallBackToRootWhenOmitted() {
            BffRuntime runtime = producer(loginOidc(OidcConfig.Login.builder().path("/auth/login").build()))
                    .bffRuntime();

            assertLoginFlowsFallBackTo(runtime, "/");
            assertEquals("/", stepUpFallback(runtime), "an omitted key resolves to '/' on the step-up leg too");
        }

        @Test
        @DisplayName("Should resolve a declared value, an omitted key and an omitted login block")
        void shouldResolveDeclaredAndOmitted() {
            assertAll("declared, key omitted, block omitted",
                    () -> assertEquals(CONFIGURED_DEFAULT, BffRuntimeProducer.defaultReturnUrl(loginOidc(
                            OidcConfig.Login.builder().defaultReturnUrl(CONFIGURED_DEFAULT).build()))),
                    () -> assertEquals("/", BffRuntimeProducer.defaultReturnUrl(loginOidc(
                            OidcConfig.Login.builder().path("/auth/login").build()))),
                    () -> assertEquals("/", BffRuntimeProducer.defaultReturnUrl(loginOidc(null))));
        }

        private void assertLoginFlowsFallBackTo(BffRuntime runtime, String expected) {
            List<LoginFlow> flows = reachableInstancesOf(runtime, LoginFlow.class);

            assertFalse(flows.isEmpty(), "no LoginFlow was reachable from the assembled runtime — this test "
                    + "must never pass vacuously; if the producer's wiring moved, retarget the walk");
            assertAll("every reachable login flow carries the resolved default",
                    flows.stream().map(flow -> (Executable) () -> assertEquals(expected, flow.defaultReturnUrl())));
        }

        private static String stepUpFallback(BffRuntime runtime) {
            StepUpCoordinator coordinator = runtime.stepUpCoordinator();
            assertNotNull(coordinator, "an active runtime exposes the step-up coordinator");
            try {
                Field field = StepUpCoordinator.class.getDeclaredField("defaultReturnUrl");
                field.setAccessible(true);
                return (String) field.get(coordinator);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError("StepUpCoordinator no longer holds a defaultReturnUrl field — retarget "
                        + "this read to where the step-up fallback now lives", e);
            }
        }

        private static OidcConfig loginOidc(OidcConfig.@Nullable Login login) {
            return OidcConfig.builder()
                    .issuer(ISSUER)
                    .clientId("gateway-client")
                    .clientSecret("secret")
                    .scopes(List.of("openid"))
                    .redirectUri(REDIRECT_URI)
                    .session(OidcConfig.Session.builder().mode("server").ttlSeconds(3600).build())
                    .login(login)
                    .build();
        }
    }

    /**
     * Server-mode configuration whose {@code refresh} block declares {@code leeway_seconds} and the
     * supplied {@code enabled} value — {@code null} standing for the key being omitted, which is the
     * case that must resolve the default.
     */
    private static OidcConfig refreshOidc(@Nullable Boolean enabled) {
        return refreshOidc(enabled, null);
    }

    private static OidcConfig refreshOidc(@Nullable Boolean enabled, @Nullable String onFailure) {
        OidcConfig.Session session = OidcConfig.Session.builder()
                .mode("server")
                .ttlSeconds(3600)
                .refresh(OidcConfig.Refresh.builder().enabled(enabled).leewaySeconds(30).onFailure(onFailure).build())
                .build();
        return OidcConfig.builder()
                .issuer(ISSUER)
                .clientId("gateway-client")
                .clientSecret("secret")
                .scopes(List.of("openid"))
                .redirectUri(REDIRECT_URI)
                .session(session)
                .login(OidcConfig.Login.builder().path("/auth/login").build())
                .build();
    }

    /**
     * The switch's two <em>decisions</em>, as opposed to the wiring {@link RefreshSwitch} asserts.
     * <p>
     * {@code RefreshSwitch} can only see that a coordinator is or is not present in the object graph;
     * it cannot see what the seams built around it actually do, because the producer holds them as
     * lambdas that no assembled-runtime test can invoke without a live IdP. The seams — the exchange
     * policy, and the near-expiry and scope-refresh seams with their disabled alternatives — are
     * therefore extracted to package-private factories and driven here directly — with a real
     * store-backed binding and hand-built engine objects, no live token endpoint and no test-double
     * framework, exactly as {@code TokenRefreshCoordinatorTest} drives the coordinator itself.
     * <p>
     * Two of the decisions below are security-relevant rather than cosmetic: dropping the refresh
     * token at login when refresh is off keeps a credential the gateway will never redeem out of the
     * session store (and out of the sealed browser cookie in cookie mode), and mapping a
     * {@code FAILED} refresh to session-ended — while an {@code UNAVAILABLE} one fails only the
     * request — is what stops the stage mediating the pre-refresh token of a destroyed session without
     * clearing the cookie of one that is still live.
     */
    @Nested
    @DisplayName("Refresh seams — the decisions the assembly's lambdas carry")
    class RefreshSeams {

        private static final Instant NOW = Instant.parse("2026-07-25T10:00:00Z");
        private static final Duration LEEWAY = Duration.ofSeconds(60);
        private static final Duration SESSION_TTL = Duration.ofHours(8);
        /** None of these seam decisions reaches a revocation, so the seam is bound inert. */
        private static final TokenRefreshCoordinator.RefreshTokenRevocation NO_REVOCATION = refreshToken -> {
        };
        private static final String OPENID_SCOPE = "openid";
        /** The granted scope set {@code S} of the scope-seam sessions: one scope more than their active set. */
        private static final Set<String> GRANTED_SCOPES = Set.of(OPENID_SCOPE, "orders:read");

        /** The idle timeout equals the absolute lifetime, so it is not in play in these seam decisions. */
        private final InMemorySessionStore store = new InMemorySessionStore(16, SESSION_TTL, Integer.MAX_VALUE,
                sessionId -> {
                });
        private final SessionBinding binding = new ServerSessionBinding(store,
                new SessionCookieCodec(SessionCookieCodec.DEFAULT_COOKIE_NAME, SESSION_TTL));

        /** The cookie handle a session of these cases is stored under — derived from, never equal to, its id. */
        private static String handleOf(SessionRecord live) {
            return "handle-of-" + live.sessionId();
        }

        /**
         * QR-093: the engine reports a token response without an ID token, and provider metadata
         * without a token endpoint, as a plain {@link IllegalStateException}. The binding of the
         * code-exchange seam hands exactly that over as the failure the callback answers {@code 400}
         * for; every other failure, and the result, pass through.
         */
        @Test
        @DisplayName("Should hand an IllegalStateException of the engine exchange over as a failed exchange (QR-093)")
        void shouldTranslateTheEnginesIllegalState() {
            IllegalStateException engineFailure = new IllegalStateException("Token response did not contain an ID token");
            Supplier<AuthorizationCodeFlow.AuthenticationResult> failing = () -> {
                throw engineFailure;
            };

            CallbackEndpoint.ExchangeFailedException translated = assertThrows(
                    CallbackEndpoint.ExchangeFailedException.class, () -> BffRuntimeProducer.engineExchange(failing));

            assertSame(engineFailure, translated.getCause(), "the engine failure is kept as the cause");
        }

        @Test
        @DisplayName("Should pass the result and every other failure of the engine exchange through (control)")
        void shouldPassTheEngineExchangeThrough() {
            AuthorizationCodeFlow.AuthenticationResult exchanged = authenticationResult(token());
            IllegalArgumentException other = new IllegalArgumentException("not the engine's missing-token report");
            Supplier<AuthorizationCodeFlow.AuthenticationResult> failing = () -> {
                throw other;
            };

            assertAll("everything but an IllegalStateException",
                    () -> assertSame(exchanged, BffRuntimeProducer.engineExchange(() -> exchanged)),
                    () -> assertSame(other, assertThrows(IllegalArgumentException.class,
                            () -> BffRuntimeProducer.engineExchange(failing))));
        }

        @Test
        @DisplayName("Should hand the engine's exchange through untouched when refresh is enabled")
        void shouldRetainRefreshTokenWhenEnabled() {
            String refreshToken = token();
            AuthorizationCodeFlow.AuthenticationResult exchanged = authenticationResult(refreshToken);

            AuthorizationCodeFlow.AuthenticationResult applied =
                    BffRuntimeProducer.applyRefreshPolicy(exchanged, true);

            assertSame(exchanged, applied, "an enabled refresh must not rebuild the engine's result");
            assertEquals(refreshToken, applied.refreshToken(),
                    "the refresh token is what CallbackEndpoint seeds into the session — without it "
                            + "TokenRefreshCoordinator.refresh returns on its first guard");
        }

        @Test
        @DisplayName("Should drop the refresh token at login when refresh is disabled, keeping both other tokens")
        void shouldDropRefreshTokenWhenDisabled() {
            AuthorizationCodeFlow.AuthenticationResult exchanged = authenticationResult(token());

            AuthorizationCodeFlow.AuthenticationResult applied =
                    BffRuntimeProducer.applyRefreshPolicy(exchanged, false);

            assertAll("a credential the gateway will never redeem never reaches the session binding",
                    () -> assertNull(applied.refreshToken(),
                            "the refresh token must be dropped here, not stored and ignored"),
                    () -> assertSame(exchanged.accessToken(), applied.accessToken(),
                            "the validated access token is carried over untouched"),
                    () -> assertSame(exchanged.idToken(), applied.idToken(),
                            "the validated ID token is carried over untouched"));
        }

        @Test
        @DisplayName("Should yield the session unchanged and no cookies on the disabled refresh seam")
        void shouldYieldSessionUnchangedWhenRefreshDisabled() {
            SessionRecord live = session(token());

            SessionAuthenticationStage.RefreshResult result =
                    BffRuntimeProducer.sessionUnchanged().refreshIfNeeded(live, null, NOW);

            SessionBinding.BoundSession bound = assertInstanceOf(SessionAuthenticationStage.RefreshResult.Mediate.class,
                    result, "turning refresh off is a policy choice — it must not make a live session unauthenticated")
                    .boundSession();
            assertAll("a disabled refresh leaves the session exactly as it was resolved",
                    () -> assertSame(live, bound.session(), "the resolved session is handed back verbatim"),
                    () -> assertTrue(bound.setCookieHeaders().isEmpty(),
                            "an unwired seam re-binds nothing, so it emits no Set-Cookie"));
        }

        @Test
        @DisplayName("Should hand back the current session when the mediated token is not near expiry")
        void shouldYieldCurrentSessionWhenNotNearExpiry() {
            SessionRecord live = storedSession(token());
            AtomicInteger engineCalls = new AtomicInteger();

            SessionAuthenticationStage.RefreshResult result = BffRuntimeProducer
                    .nearExpiryRefresh(coordinator(NOW.plusSeconds(600), engineCalls))
                    .refreshIfNeeded(live, cookieHeader(live), NOW);

            assertSame(live, mediated(result).session());
            assertEquals(0, engineCalls.get(), "a token outside the leeway must not reach the engine");
        }

        /**
         * The null-refresh-token short circuit sits in {@code TokenRefreshCoordinator.refresh}
         * <em>before</em> the near-expiry check, so a session seeded without a refresh token never
         * refreshes however close to expiry its token is — and the seam reports that as an ordinary
         * authenticated request, which is precisely why the defect this plan was written for was
         * silent. Pinning it here keeps the two halves of the switch honest: whenever the exchange
         * seam drops the token, this is the behaviour the session is left with.
         */
        @Test
        @DisplayName("Should never reach the engine when the session carries no refresh token")
        void shouldShortCircuitWithoutRefreshToken() {
            SessionRecord live = storedSession(null);
            AtomicInteger engineCalls = new AtomicInteger();

            SessionAuthenticationStage.RefreshResult result = BffRuntimeProducer
                    .nearExpiryRefresh(coordinator(NOW, engineCalls))
                    .refreshIfNeeded(live, cookieHeader(live), NOW);

            assertSame(live, mediated(result).session(), "a session with no refresh token is still authenticated");
            assertEquals(0, engineCalls.get(),
                    "no refresh token means no refresh at all — silently, and regardless of expiry");
        }

        @Test
        @DisplayName("Should carry the rotated session through the seam when the engine refreshes")
        void shouldYieldRotatedSession() {
            SessionRecord live = storedSession(token());
            AtomicInteger engineCalls = new AtomicInteger();
            TokenRefreshCoordinator coordinator = coordinator(NOW, engineCalls);

            SessionAuthenticationStage.RefreshResult result = BffRuntimeProducer.nearExpiryRefresh(coordinator)
                    .refreshIfNeeded(live, cookieHeader(live), NOW);

            assertEquals(1, engineCalls.get(), "a token inside the leeway drives exactly one engine refresh");
            assertEquals(ROTATED_ACCESS_TOKEN, mediated(result).session().accessToken(),
                    "the stage must mediate from the rotated token, never the pre-refresh one");
        }

        @Test
        @DisplayName("Should end the session when the refresh failed and the session was destroyed")
        void shouldEndSessionOnRefreshFailure() {
            SessionRecord live = storedSession(token());
            TokenRefreshCoordinator rejecting = new TokenRefreshCoordinator(LEEWAY, sessionRecord -> NOW,
                    (refreshToken, _) -> {
                        throw new CredentialRejectedException("Token endpoint rejected the credential with HTTP 400");
                    },
                    ID_TOKEN_VALIDATION, binding, NO_REVOCATION, Runnable::run, EndedRefreshTokens.inert());

            SessionAuthenticationStage.RefreshResult result = BffRuntimeProducer.nearExpiryRefresh(rejecting)
                    .refreshIfNeeded(live, cookieHeader(live), NOW);

            assertInstanceOf(SessionAuthenticationStage.RefreshResult.SessionEnded.class, result,
                    "a FAILED outcome must reach the stage as session-ended so it clears the cookie, rather "
                            + "than mediating the token of a session just destroyed");
        }

        @Test
        @DisplayName("Should mediate the still-valid token when a pre-redemption failure defers the refresh")
        void shouldMediateOnDeferredRefresh() {
            SessionRecord live = storedSession(token());
            TokenRefreshCoordinator unreachable = new TokenRefreshCoordinator(LEEWAY,
                    sessionRecord -> NOW.plusSeconds(30), (refreshToken, _) -> {
                        throw new TransportException("Token endpoint unreachable");
                    },
                    ID_TOKEN_VALIDATION, binding, NO_REVOCATION, Runnable::run, EndedRefreshTokens.inert());

            SessionAuthenticationStage.RefreshResult result = BffRuntimeProducer.nearExpiryRefresh(unreachable)
                    .refreshIfNeeded(live, cookieHeader(live), NOW);

            assertEquals(live.accessToken(), mediated(result).session().accessToken(),
                    "a DEFERRED outcome keeps mediating the access token that has not expired yet");
        }

        @Test
        @DisplayName("Should fail only the request when a pre-redemption failure meets an expired access token")
        void shouldFailRequestOnUnavailableRefresh() {
            SessionRecord live = storedSession(token());
            TokenRefreshCoordinator unreachable = new TokenRefreshCoordinator(LEEWAY, sessionRecord -> NOW,
                    (refreshToken, _) -> {
                        throw new TransportException("Token endpoint unreachable");
                    },
                    ID_TOKEN_VALIDATION, binding, NO_REVOCATION, Runnable::run, EndedRefreshTokens.inert());

            SessionAuthenticationStage.RefreshResult result = BffRuntimeProducer.nearExpiryRefresh(unreachable)
                    .refreshIfNeeded(live, cookieHeader(live), NOW);

            assertAll("UNAVAILABLE keeps the session and fails only this request",
                    () -> assertInstanceOf(SessionAuthenticationStage.RefreshResult.RequestFailed.class, result,
                            "an UNAVAILABLE outcome must not reach the stage as session-ended, which would clear "
                                    + "the cookie of a session that is still live"),
                    () -> assertTrue(binding.resolve(cookieHeader(live), NOW).isPresent(),
                            "the session is still resolvable, so the next request can retry the refresh"));
        }

        @Test
        @DisplayName("Should yield the session unchanged and no cookies on the disabled scope-refresh seam")
        void shouldYieldSessionUnchangedOnDisabledScopeSeam() {
            SessionRecord live = storedScopedSession(token());

            SessionAuthenticationStage.RefreshResult result = BffRuntimeProducer.scopesUnobtainable()
                    .refreshForScopes(live, cookieHeader(live), GRANTED_SCOPES, NOW);

            SessionBinding.BoundSession bound = mediated(result);
            assertAll("with refresh off no grant can restore a scope, so the stage is left to widen",
                    () -> assertSame(live, bound.session(), "the still under-scoped session is handed back verbatim"),
                    () -> assertTrue(bound.setCookieHeaders().isEmpty(), "an unwired seam re-binds nothing"));
        }

        @Test
        @DisplayName("Should carry the scope-refreshed session through the scope seam, requesting exactly the set it is given")
        void shouldYieldScopeRefreshedSession() {
            SessionRecord live = storedScopedSession(token());
            List<Set<String>> requestedOfEngine = new CopyOnWriteArrayList<>();
            // The access token is ten minutes from expiry — far outside the leeway — so only the scope
            // leg, which ignores the remaining lifetime, can be what reaches the engine.
            TokenRefreshCoordinator coordinator = new TokenRefreshCoordinator(LEEWAY,
                    sessionRecord -> NOW.plusSeconds(600), (refreshToken, scopes) -> {
                        requestedOfEngine.add(Set.copyOf(scopes));
                        return rotation();
                    },
                    ID_TOKEN_VALIDATION, binding, NO_REVOCATION, Runnable::run, EndedRefreshTokens.inert());

            SessionAuthenticationStage.RefreshResult result = BffRuntimeProducer.scopeRefresh(coordinator)
                    .refreshForScopes(live, cookieHeader(live), GRANTED_SCOPES, NOW);

            SessionRecord refreshed = mediated(result).session();
            assertAll("the scope seam drives the coordinator's scope-driven leg",
                    () -> assertEquals(List.of(GRANTED_SCOPES), requestedOfEngine,
                            "exactly one grant, requesting exactly the set the stage handed in"),
                    () -> assertEquals(GRANTED_SCOPES, refreshed.activeScopes(),
                            "the mediated session carries the requested set"),
                    () -> assertEquals(ROTATED_ACCESS_TOKEN, refreshed.accessToken(),
                            "the stage relays the rotated token, never the under-scoped one"));
        }

        @Test
        @DisplayName("Should mediate the kept session when no refresh token can obtain the scope")
        void shouldMediateKeptSessionWithoutRefreshToken() {
            SessionRecord live = storedScopedSession(null);
            AtomicInteger engineCalls = new AtomicInteger();

            SessionAuthenticationStage.RefreshResult result = BffRuntimeProducer
                    .scopeRefresh(coordinator(NOW.plusSeconds(600), engineCalls))
                    .refreshForScopes(live, cookieHeader(live), GRANTED_SCOPES, NOW);

            assertAll("a SCOPE_REFUSED outcome hands the still-short session back for the stage to widen",
                    () -> assertSame(live, mediated(result).session(), "the session is kept as it was"),
                    () -> assertEquals(0, engineCalls.get(), "nothing can be presented, so the engine is not reached"));
        }

        @Test
        @DisplayName("Should end the session when the identity provider rejects the scope refresh")
        void shouldEndSessionOnRejectedScopeRefresh() {
            SessionRecord live = storedScopedSession(token());
            TokenRefreshCoordinator rejecting = new TokenRefreshCoordinator(LEEWAY,
                    sessionRecord -> NOW.plusSeconds(600), (refreshToken, _) -> {
                        throw new CredentialRejectedException("Token endpoint rejected the credential with HTTP 400");
                    },
                    ID_TOKEN_VALIDATION, binding, NO_REVOCATION, Runnable::run, EndedRefreshTokens.inert());

            SessionAuthenticationStage.RefreshResult result = BffRuntimeProducer.scopeRefresh(rejecting)
                    .refreshForScopes(live, cookieHeader(live), GRANTED_SCOPES, NOW);

            assertInstanceOf(SessionAuthenticationStage.RefreshResult.SessionEnded.class, result,
                    "a FAILED scope refresh must reach the stage as session-ended, exactly as on the near-expiry leg");
        }

        @Test
        @DisplayName("Should fail only the request when the scope refresh is unavailable and the access token has expired")
        void shouldFailRequestOnUnavailableScopeRefresh() {
            SessionRecord live = storedScopedSession(token());
            TokenRefreshCoordinator unreachable = new TokenRefreshCoordinator(LEEWAY, sessionRecord -> NOW,
                    (refreshToken, _) -> {
                        throw new TransportException("Token endpoint unreachable");
                    },
                    ID_TOKEN_VALIDATION, binding, NO_REVOCATION, Runnable::run, EndedRefreshTokens.inert());

            SessionAuthenticationStage.RefreshResult result = BffRuntimeProducer.scopeRefresh(unreachable)
                    .refreshForScopes(live, cookieHeader(live), GRANTED_SCOPES, NOW);

            assertAll("UNAVAILABLE keeps the session and fails only this request on the scope leg too",
                    () -> assertInstanceOf(SessionAuthenticationStage.RefreshResult.RequestFailed.class, result,
                            "an UNAVAILABLE scope refresh must not clear a live session's cookie"),
                    () -> assertTrue(binding.resolve(cookieHeader(live), NOW).isPresent(),
                            "the session is still resolvable"));
        }

        /** A stored session whose active scope set lacks a scope its granted set holds — the scope-refresh case. */
        private SessionRecord storedScopedSession(@Nullable String refreshToken) {
            SessionRecord live = SessionRecord.builder()
                    .sessionId(SessionRecord.newSessionId())
                    .accessToken(token())
                    .refreshToken(refreshToken)
                    .idToken(token())
                    .sub(SUBJECT)
                    .expiresAt(NOW.plus(SESSION_TTL))
                    .activeScopes(Set.of(OPENID_SCOPE))
                    .grantedScopes(GRANTED_SCOPES)
                    .build();
            store.create(live, handleOf(live), NOW);
            return live;
        }

        private SessionBinding.BoundSession mediated(SessionAuthenticationStage.RefreshResult result) {
            return assertInstanceOf(SessionAuthenticationStage.RefreshResult.Mediate.class, result,
                    "the seam must mediate this outcome").boundSession();
        }

        private TokenRefreshCoordinator coordinator(Instant accessTokenExpiry, AtomicInteger engineCalls) {
            return new TokenRefreshCoordinator(LEEWAY, sessionRecord -> accessTokenExpiry,
                    (refreshToken, _) -> {
                        engineCalls.incrementAndGet();
                        return rotation();
                    },
                    ID_TOKEN_VALIDATION, binding, NO_REVOCATION, Runnable::run, EndedRefreshTokens.inert());
        }

        private SessionRecord storedSession(@Nullable String refreshToken) {
            SessionRecord live = session(refreshToken);
            store.create(live, handleOf(live), NOW);
            return live;
        }

        private static String cookieHeader(SessionRecord live) {
            return SessionCookieCodec.DEFAULT_COOKIE_NAME + "=" + handleOf(live);
        }

        private static SessionRecord session(@Nullable String refreshToken) {
            return SessionRecord.builder()
                    .sessionId(SessionRecord.newSessionId())
                    .accessToken(token())
                    .refreshToken(refreshToken)
                    .idToken(token())
                    .sub(SUBJECT)
                    .expiresAt(NOW.plus(SESSION_TTL))
                    .build();
        }

        private static AuthorizationCodeFlow.AuthenticationResult authenticationResult(String refreshToken) {
            Map<String, ClaimValue> accessClaims = new HashMap<>();
            accessClaims.put(ClaimName.SUBJECT.getName(), ClaimValue.forPlainString(SUBJECT));
            Map<String, ClaimValue> idClaims = new HashMap<>();
            idClaims.put(ClaimName.SUBJECT.getName(), ClaimValue.forPlainString(SUBJECT));
            return new AuthorizationCodeFlow.AuthenticationResult(new AccessTokenContent(accessClaims, token()),
                    new IdTokenContent(idClaims, token()), refreshToken);
        }

        /**
         * The rotation the engine seam returns. {@code grantedScope} is {@code null} and
         * {@code scopeDelta} {@code UNDECLARED} — the "the IdP declared no scope on the refresh
         * response" pair — because nothing on the path under test reads either component; picking
         * {@code EQUAL} would assert a scope comparison this fixture never performs. The response carries
         * no ID token, so the session keeps the one it has; the refreshed-ID-token verification is
         * {@code TokenRefreshCoordinatorTest}'s, which drives it with really signed tokens. The access
         * token names the session's subject, which the verification requires of every rotation.
         */
        private static RotationResult rotation() {
            Map<String, ClaimValue> claims = new HashMap<>();
            claims.put(ClaimName.SUBJECT.getName(), ClaimValue.forPlainString(SUBJECT));
            return new RotationResult(new AccessTokenContent(claims, ROTATED_ACCESS_TOKEN), token(), null,
                    300L, true, null, RotationResult.ScopeDelta.UNDECLARED);
        }
    }

    /** Opaque token material — no production code under test parses it, so any non-blank value serves. */
    private static String token() {
        return Generators.letterStrings(16, 32).next();
    }

    @Nested
    @DisplayName("Inert bearer-only runtime")
    class Inert {

        @Test
        @DisplayName("Should stay inert when no oidc block is configured")
        void shouldBeInertWithoutOidc() {
            BffRuntime runtime = producer(null).bffRuntime();
            assertFalse(runtime.isActive());
        }

        @Test
        @DisplayName("Should stay inert for an unrecognised session mode")
        void shouldBeInertForUnrecognisedMode() {
            OidcConfig oidc = OidcConfig.builder()
                    .issuer(ISSUER)
                    .redirectUri(REDIRECT_URI)
                    .session(OidcConfig.Session.builder().mode("stateless").build())
                    .build();
            assertFalse(producer(oidc).bffRuntime().isActive());
        }

        @Test
        @DisplayName("Should stay inert when a mode is set but no redirect_uri is configured")
        void shouldBeInertWithoutRedirectUri() {
            OidcConfig serverNoRedirect = OidcConfig.builder()
                    .issuer(ISSUER)
                    .session(OidcConfig.Session.builder().mode("server").build())
                    .build();
            OidcConfig cookieNoRedirect = OidcConfig.builder()
                    .issuer(ISSUER)
                    .session(OidcConfig.Session.builder().mode("cookie").build())
                    .build();
            assertFalse(producer(serverNoRedirect).bffRuntime().isActive());
            assertFalse(producer(cookieNoRedirect).bffRuntime().isActive());
        }

        @Test
        @DisplayName("Should reject reserved dispatch and session-stage access on the inert runtime")
        void shouldRejectUseOfInert() {
            BffRuntime runtime = BffRuntime.inert();
            BffRuntime.ReservedHttpRequest request =
                    new BffRuntime.ReservedHttpRequest("", null, null, null, null, null, null, null, null, "GET", QUOTA_KEY);
            Instant now = Instant.now();
            assertThrows(IllegalStateException.class, runtime::sessionStage);
            assertThrows(IllegalStateException.class,
                    () -> runtime.dispatch(ReservedEndpoint.USER_INFO, request, now));
        }
    }

    /**
     * The {@code egress_tls.oidc_verify_hostname} / {@code egress_tls.oidc_tls_profile} reader on the BFF
     * OIDC back-channel, asserted <em>behaviourally</em> against a real TLS dial — the sibling of
     * {@code TokenValidatorProducerTest.JwksVerifyHostname}.
     * <p>
     * <strong>Why a real server rather than a getter assertion.</strong> {@code isVerifyHostname()} on the
     * built configuration would prove the value was <em>carried</em>, never that it <em>acts</em>. So
     * discovery is dialled against {@link SanMismatchedJwksServer}, whose certificate chains to an
     * installed anchor but names the wrong host. The configuration is always the one the producer
     * builds through its {@code backChannelConfiguration} seam — the same call {@code build} makes — and
     * never one constructed here.
     * <p>
     * <strong>The falsification check.</strong> Deleting the {@code .verifyHostname(...)} call from
     * {@link BffRuntimeProducer#backChannelConfiguration} turns the relaxed leg of
     * {@link #hostnameVerificationGatesDiscovery()} red: token-sheriff's own default verifies, so without
     * the call the relaxed dial fails exactly like the strict one. Deleting the pre-builder collision
     * refusal turns {@link #relaxedHostnameWithTlsProfileIsRefusedAtBoot()} red, because the failure then
     * surfaces as the library's {@link IllegalArgumentException} rather than {@code CONFIG_INVALID}.
     */
    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @EnableTestLogger
    @DisplayName("egress_tls.oidc_verify_hostname / oidc_tls_profile — the BFF OIDC back-channel posture")
    class OidcBackChannelTls {

        private static final String PROFILE = "corporate-idp";
        private static final String EMPTY_JWKS = "{\"keys\":[]}";

        private Path fixtureDir;
        private SanMismatchedJwksServer server;

        @BeforeAll
        void startFixtureServer() throws Exception {
            fixtureDir = Files.createTempDirectory("san-mismatched-oidc");
            server = SanMismatchedJwksServer.start(fixtureDir, EMPTY_JWKS);
        }

        @AfterAll
        void stopFixtureServer() throws IOException {
            if (server != null) {
                server.close();
            }
            if (fixtureDir != null) {
                try (Stream<Path> entries = Files.walk(fixtureDir)) {
                    entries.sorted(Comparator.reverseOrder()).forEach(BffRuntimeProducerTest::deleteQuietly);
                }
            }
        }

        @Test
        @DisplayName("the flag decides a real dial: verifying refuses the SAN-mismatched IdP, relaxed completes discovery")
        void hostnameVerificationGatesDiscovery() {
            DiscoveryResolver verifying = new DiscoveryResolver(backChannelFor(server, EgressTlsConfig.defaults()));
            DiscoveryResolver relaxed = new DiscoveryResolver(backChannelFor(server, oidcHostname(false)));

            assertThrows(TransportException.class, verifying::resolve,
                    "with oidc_verify_hostname true discovery must fail against a certificate that does "
                            + "not name the dialled host — chain trust succeeds, so nothing else is left to fail on");
            ProviderMetadata metadata = assertDoesNotThrow(relaxed::resolve,
                    "with oidc_verify_hostname false the same dial must complete — every other input is identical");
            assertEquals(Optional.of(server.issuer()), metadata.getIssuer(),
                    "the discovery document was fetched over the relaxed dial");
            LogAsserts.assertLogMessagePresentContaining(TestLogLevel.WARN,
                    ConfigLogMessages.WARN.OIDC_HOSTNAME_VERIFICATION_DISABLED.resolveIdentifierString());
        }

        @Test
        @DisplayName("an omitted egress_tls block resolves to verification ON on the BFF back-channel")
        void omittedBlockVerifiesHostname() {
            DiscoveryResolver omitted = new DiscoveryResolver(backChannelFor(server, null));
            DiscoveryResolver relaxed = new DiscoveryResolver(backChannelFor(server, oidcHostname(false)));

            assertThrows(TransportException.class, omitted::resolve,
                    "an absent egress_tls block must verify the hostname, not silently relax it");
            assertDoesNotThrow(relaxed::resolve,
                    "the control must reach the same server, or the refusal above proves nothing about the omitted block");
        }

        @Test
        @DisplayName("with the flag false an UNTRUSTED IdP chain is still refused — the relaxation is not a TLS disable")
        void relaxedHostnameStillRefusesAnUntrustedChain() throws Exception {
            try (SanMismatchedJwksServer untrusted = SanMismatchedJwksServer.startUntrusted(EMPTY_JWKS)) {
                DiscoveryResolver relaxed = new DiscoveryResolver(backChannelFor(untrusted, oidcHostname(false)));

                assertThrows(TransportException.class, relaxed::resolve,
                        "oidc_verify_hostname false must relax hostname matching ONLY — an identity provider "
                                + "whose certificate names the dialled host but does not chain to a trusted "
                                + "anchor must still be refused");
            }
        }

        @Test
        @DisplayName("oidc_verify_hostname false collides with a named oidc_tls_profile and is refused at boot")
        void relaxedHostnameWithTlsProfileIsRefusedAtBoot() {
            BffRuntimeProducer producer = producer(serverModeOidc(),
                    new EgressTlsConfig(true, true, null, false, PROFILE), TestTlsConfigurationRegistry.with(PROFILE));

            GatewayException thrown = assertThrows(GatewayException.class, producer::bffRuntime);

            assertEquals(EventType.CONFIG_INVALID, thrown.getEventType());
            String message = thrown.getMessage();
            assertAll("the refusal names both gateway keys and the profile, in the gateway's own vocabulary",
                    () -> assertTrue(message.contains("egress_tls.oidc_tls_profile") && message.contains(PROFILE),
                            "the refusal must name the profile key and the profile: " + message),
                    () -> assertTrue(message.contains("egress_tls.oidc_verify_hostname"),
                            "the refusal must name the hostname key that collided: " + message));
        }

        @Test
        @DisplayName("the same false flag without a profile assembles cleanly (matched control)")
        void relaxedHostnameWithoutTlsProfileAssembles() {
            BffRuntimeProducer producer = producer(serverModeOidc(), oidcHostname(false),
                    TestTlsConfigurationRegistry.with(PROFILE));

            assertTrue(assertDoesNotThrow(producer::bffRuntime).isActive(),
                    "oidc_verify_hostname false is a legitimate posture on its own; only the collision is refused");
        }

        @Test
        @DisplayName("a named oidc_tls_profile supplies its anchors to the back-channel and is reported at boot")
        void namedProfileIsAppliedAndReported() {
            TestTlsConfigurationRegistry registry = TestTlsConfigurationRegistry.with(PROFILE);
            OidcConfig oidc = serverModeOidc();

            ClientConfiguration configuration = assembledBackChannel(producer(oidc,
                    new EgressTlsConfig(true, true, null, true, PROFILE), registry), oidc);

            assertSame(registry.profileContext(), configuration.getSslContext(),
                    "a named oidc_tls_profile must put exactly its own trust anchors on the back-channel");
            LogAsserts.assertLogMessagePresentContaining(TestLogLevel.WARN,
                    ConfigLogMessages.WARN.OIDC_TRUST_PROFILE_IN_EFFECT.resolveIdentifierString());
        }

        @Test
        @DisplayName("an omitted oidc_tls_profile leaves the back-channel on the JVM default trust store (matched control)")
        void omittedProfileKeepsDefaultTrust() {
            OidcConfig oidc = serverModeOidc();

            ClientConfiguration configuration = assembledBackChannel(producer(oidc, EgressTlsConfig.defaults(),
                    TestTlsConfigurationRegistry.empty()), oidc);

            assertNull(configuration.getSslContext(),
                    "without a profile no caller context is set, so the resolver — which would refuse the "
                            + "empty registry — is never consulted");
        }

        @Test
        @DisplayName("an unbound oidc_tls_profile fails the producer rather than falling back to default trust")
        void unboundProfileFailsTheProducer() {
            BffRuntimeProducer producer = producer(serverModeOidc(),
                    new EgressTlsConfig(true, true, null, true, PROFILE), TestTlsConfigurationRegistry.empty());

            GatewayException thrown = assertThrows(GatewayException.class, producer::bffRuntime);

            assertEquals(EventType.CONFIG_INVALID, thrown.getEventType());
            assertTrue(thrown.getMessage().contains("egress_tls.oidc_tls_profile"),
                    "the refusal must name the gateway key that declared the profile: " + thrown.getMessage());
        }

        @Test
        @DisplayName("the one back-channel configuration carries no scope of its own and the pinned hostname and trust posture")
        void theOneConfigurationCarriesNoScopeAndThePinnedPosture() {
            TestTlsConfigurationRegistry registry = TestTlsConfigurationRegistry.with(PROFILE);
            OidcConfig oidc = serverModeOidc();
            BffRuntimeProducer profiled = producer(oidc, new EgressTlsConfig(true, true, null, true, PROFILE), registry);
            BffRuntimeProducer relaxed = producer(oidc, oidcHostname(false), TestTlsConfigurationRegistry.empty());

            ClientConfiguration profiledConfiguration = profiled.backChannelConfiguration(oidc);
            ClientConfiguration relaxedConfiguration = relaxed.backChannelConfiguration(oidc);

            assertAll("every leg names its scope set per call, so the configuration carries none",
                    () -> assertFalse(oidc.scopes().isEmpty(), "control: oidc.scopes is declared"),
                    () -> assertEquals(List.of(), profiledConfiguration.getScopes(),
                            "the declared oidc.scopes are not the configuration's — a leg that named no set "
                                    + "would otherwise send them"),
                    () -> assertSame(registry.profileContext(), profiledConfiguration.getSslContext(),
                            "the configuration dials with the profile's own trust anchors"),
                    () -> assertTrue(profiledConfiguration.isVerifyHostname()),
                    () -> assertFalse(relaxedConfiguration.isVerifyHostname(),
                            "a relaxed hostname posture reaches the one configuration"),
                    () -> assertNull(relaxedConfiguration.getSslContext(), "no profile, no caller context"));
        }

        /**
         * The fixture's discovery document names no {@code pushed_authorization_request_endpoint}, and
         * the runtime has no mode without the push (ADR-0058). The login is therefore refused before a
         * redirect is built — and before the pending authorization is stored, which the walk to the
         * runtime's own pending store shows.
         */
        @Test
        @DisplayName("a login against a provider that advertises no pushed-authorization-request endpoint is refused with the 502 event")
        void loginAgainstAProviderWithoutPushedRequestEndpointIsRefused() {
            OidcConfig oidc = OidcConfig.builder()
                    .issuer(server.issuer())
                    .allowedEgressHosts(List.of(LoopbackHost.ADDRESS))
                    .clientId("gateway-client")
                    .clientSecret("secret")
                    .scopes(List.of("openid"))
                    .redirectUri(REDIRECT_URI)
                    .session(OidcConfig.Session.builder().mode("server").ttlSeconds(3600).build())
                    .login(OidcConfig.Login.builder().path("/auth/login").build())
                    .build();
            BffRuntime runtime = producer(oidc, oidcHostname(false), TestTlsConfigurationRegistry.empty()).bffRuntime();
            BffRuntime.ReservedHttpRequest login =
                    new BffRuntime.ReservedHttpRequest("", null, null, null, null, "/", null, null, null, "GET", QUOTA_KEY);
            Instant now = Instant.parse("2026-07-25T10:00:00Z");

            GatewayException refused = assertThrows(GatewayException.class,
                    () -> runtime.dispatch(ReservedEndpoint.LOGIN, login, now));

            InMemoryPendingAuthorizationStore pendingStore = single(
                    reachableInstancesOf(runtime, InMemoryPendingAuthorizationStore.class), "pending store");
            assertAll("a login against a provider without a pushed-authorization-request endpoint",
                    () -> assertEquals(EventType.UPSTREAM_ERROR, refused.getEventType()),
                    () -> assertEquals(502, refused.getEventType().httpStatus(), "the edge answers 502"),
                    () -> assertTrue(String.valueOf(refused.getMessage()).contains("no-par-endpoint"),
                            "the refusal names its reason: " + refused.getMessage()),
                    () -> assertEquals(0, pendingStore.size(), "nothing is stored for a login that was never started"));
            LogAsserts.assertLogMessagePresentContaining(TestLogLevel.WARN,
                    BffLogMessages.WARN.AUTHORIZATION_PUSH_REFUSED.resolveIdentifierString());
        }

        @Test
        @DisplayName("both pushed-authorization-request clients dial with the one configuration when oidc_verify_hostname is false")
        void pushedRequestClientsRideTheOneConfigurationWithARelaxedHostname() {
            assertPushedRequestClientsRideTheOneConfiguration(oidcHostname(false), false);
        }

        @Test
        @DisplayName("both pushed-authorization-request clients dial with the one configuration at the default hostname posture")
        void pushedRequestClientsRideTheOneConfigurationAtTheDefaultPosture() {
            assertPushedRequestClientsRideTheOneConfiguration(null, true);
        }

        /**
         * The topology of the push: the runtime dials the pushed-authorization-request endpoint through
         * exactly two {@link ParClient} instances, and each has its own leg. The one the engine's
         * {@link AuthorizationCodeFlow} owns is the live client of every login and widening — the engine
         * pushes those requests itself ({@code authorizePushed}). The other is owned by
         * {@link ScopedEngineFlows} alone and serves the RFC 9470 step-up re-drive, which the engine
         * offers no pushed entry point for. The flow the seam drives is the runtime's one flow, so the
         * seam reaches both clients; the flow reaches only its own.
         */
        @Test
        @DisplayName("the engine flow's pushed-request client serves login and widening, the seam's serves the step-up re-drive")
        void pushedRequestClientsAreTheEngineFlowsAndTheStepUpSeams() {
            BffRuntime runtime = producer(serverModeOidc()).bffRuntime();

            AuthorizationCodeFlow engineFlow = single(reachableInstancesOf(runtime, AuthorizationCodeFlow.class),
                    "engine authorization-code flow");
            ScopedEngineFlows scopedFlows = single(reachableInstancesOf(runtime, ScopedEngineFlows.class),
                    "per-call scope seam");
            ParClient loginAndWidening = single(reachableInstancesOf(engineFlow, ParClient.class),
                    "pushed-authorization-request client the engine flow owns");
            List<ParClient> all = gatewayParClients(runtime);
            List<ParClient> stepUpOnly = all.stream().filter(client -> client != loginAndWidening).toList();

            assertAll("two distinct clients, one per push leg",
                    () -> assertEquals(2, all.size(), "exactly two pushed-authorization-request clients: " + all),
                    () -> assertEquals(1, stepUpOnly.size(), "one of them is not the engine flow's"),
                    () -> assertSame(engineFlow, single(reachableInstancesOf(scopedFlows, AuthorizationCodeFlow.class),
                            "flow behind the seam"), "the seam pushes login and widening through the runtime's one flow"),
                    () -> assertEquals(2, reachableInstancesOf(scopedFlows, ParClient.class).size(),
                            "the seam reaches the flow's client and its own step-up client"),
                    () -> assertFalse(reachableInstancesOf(engineFlow, ParClient.class).contains(stepUpOnly.getFirst()),
                            "the step-up client is the seam's own, not the flow's"));
        }

        /**
         * The pushed authorization requests have to carry the hostname and trust posture of every other
         * back-channel leg (ADR-0045), which they do by riding the one back-channel configuration. The
         * assertion is type-directed: it collects every {@link ParClient} reachable from the assembled
         * runtime, then the one {@link ClientConfiguration} reachable from each, and requires it to be the
         * very instance the producer built. No engine field is named, so an engine field rename does not
         * break it; a client built over any other configuration does.
         *
         * @param egressTls        the {@code egress_tls} block, {@code null} for an omitted block
         * @param verifiesHostname the hostname posture the configuration must then carry
         */
        private void assertPushedRequestClientsRideTheOneConfiguration(@Nullable EgressTlsConfig egressTls,
                boolean verifiesHostname) {
            OidcConfig oidc = serverModeOidc();
            RecordingProducer recording = new RecordingProducer(
                    GatewayConfig.builder().version(1).oidc(oidc).egressTls(egressTls).build(), TOKEN_VALIDATOR);

            BffRuntime runtime = recording.bffRuntime();

            List<ParClient> parClients = gatewayParClients(runtime);
            assertEquals(2, parClients.size(), "the login/widening client and the step-up client");
            assertEquals(1, recording.built.size(), "assembly builds exactly one back-channel configuration");
            List<Executable> checks = new ArrayList<>();
            for (ParClient parClient : parClients) {
                ClientConfiguration dialled = single(reachableInstancesOf(parClient, ClientConfiguration.class),
                        "client configuration a pushed-authorization-request client holds");
                checks.add(() -> assertSame(recording.built.getFirst(), dialled,
                        "a push rides the one back-channel configuration itself, not a copy or a variant"));
                checks.add(() -> assertEquals(verifiesHostname, dialled.isVerifyHostname(),
                        "and so carries the hostname posture of every other back-channel leg"));
            }
            assertAll("the configuration each push dials the identity provider with", checks);
        }

        /**
         * The widening counterpart of
         * {@link #loginAgainstAProviderWithoutPushedRequestEndpointIsRefused()}: a session widening has
         * no mode without the push either (ADR-0058). The fixture's discovery document names no
         * {@code pushed_authorization_request_endpoint}, so the navigation of a live session that lacks a
         * needed scope is refused before a redirect is built and before the widening's pending
         * authorization is stored — it is not sent to the identity provider with its parameters in the
         * URL. What a widening pushes when the provider does offer the endpoint is asserted against the
         * stub identity provider, in {@code StubIdentityProviderRuntime}.
         */
        @Test
        @DisplayName("a session widening against a provider that advertises no pushed-authorization-request endpoint is refused with the 502 event")
        void wideningAgainstAProviderWithoutPushedRequestEndpointIsRefused() {
            OidcConfig oidc = OidcConfig.builder()
                    .issuer(server.issuer())
                    .allowedEgressHosts(List.of(LoopbackHost.ADDRESS))
                    .clientId("gateway-client")
                    .clientSecret("secret")
                    .scopes(List.of("openid"))
                    .redirectUri(REDIRECT_URI)
                    .session(OidcConfig.Session.builder().mode("server").ttlSeconds(3600).build())
                    .build();
            BffRuntime runtime = producer(oidc, oidcHostname(false), TestTlsConfigurationRegistry.empty()).bffRuntime();
            String cookieHeader = bindLiveSession(runtime, Set.of("openid", "profile"));
            PipelineRequest request = sessionRouteRequest(cookieHeader, "text/html",
                    Set.of("openid", SCOPED_ENDPOINT_SCOPE));
            SessionAuthenticationStage stage = runtime.sessionStage();

            GatewayException refused = assertThrows(GatewayException.class, () -> stage.process(request));

            InMemoryPendingAuthorizationStore pendingStore = single(
                    reachableInstancesOf(runtime, InMemoryPendingAuthorizationStore.class), "pending store");
            assertAll("a widening against a provider without a pushed-authorization-request endpoint",
                    () -> assertEquals(EventType.UPSTREAM_ERROR, refused.getEventType()),
                    () -> assertEquals(502, refused.getEventType().httpStatus(), "the edge answers 502"),
                    () -> assertTrue(String.valueOf(refused.getMessage()).contains("no-par-endpoint"),
                            "the refusal names its reason: " + refused.getMessage()),
                    () -> assertEquals(0, pendingStore.size(), "nothing is stored for a widening that was never started"),
                    () -> assertNull(request.responseHeaders().get("Location"),
                            "and the browser is not redirected — there is no front-channel fall-back"),
                    () -> assertTrue(request.mediatedBearer().isEmpty(),
                            "the under-scoped session's token is never recorded for the upstream"));
            LogAsserts.assertLogMessagePresentContaining(TestLogLevel.WARN,
                    BffLogMessages.WARN.AUTHORIZATION_PUSH_REFUSED.resolveIdentifierString());
        }

        /**
         * The refresh binding the producer hands the coordinator is driven directly, against the
         * fixture's discovery document, and the back-channel configuration builds are recorded. The
         * scope set rides the call, not a configuration: a refresh builds no configuration of its own
         * and goes through the runtime's one {@link ScopedEngineFlows}, which names the canonical set on
         * the grant ({@code ScopedEngineFlowsTest} proves the grant's {@code scope} on the wire, and
         * {@code StubIdentityProviderRuntime} on a produced runtime). The fixture serves no token
         * endpoint, so the grant itself is refused.
         */
        @Test
        @DisplayName("the assembled refresh binding builds no configuration per refresh and goes through the one seam")
        void refreshBindingGoesThroughTheOneSeam() {
            RecordingProducer recording = recordingProducer();
            BffRuntime runtime = recording.bffRuntime();
            TokenRefreshCoordinator coordinator = single(
                    reachableInstancesOf(runtime, TokenRefreshCoordinator.class), "refresh coordinator");
            TokenRefreshCoordinator.RefreshExchange exchange = single(
                    reachableInstancesOf(coordinator, TokenRefreshCoordinator.RefreshExchange.class),
                    "refresh exchange the coordinator holds");
            Set<String> activeScopes = Set.of("openid", "profile", "email", SCOPED_ENDPOINT_SCOPE);
            String refreshToken = token();
            int builtAtAssembly = recording.built.size();

            assertThrows(RuntimeException.class, () -> exchange.exchange(refreshToken, activeScopes),
                    "the fixture serves no token endpoint, so the grant is refused");

            assertAll("the refresh rides the one configuration through the one seam",
                    () -> assertEquals(1, builtAtAssembly, "assembly builds exactly one configuration"),
                    () -> assertEquals(builtAtAssembly, recording.built.size(),
                            "a refresh builds no configuration of its own — the set is named per call"),
                    () -> assertSame(single(reachableInstancesOf(runtime, ScopedEngineFlows.class), "per-call scope seam"),
                            single(reachableInstancesOf(exchange, ScopedEngineFlows.class), "seam behind the exchange"),
                            "the exchange refreshes through the runtime's one seam"),
                    () -> assertEquals(1, reachableInstancesOf(runtime, RefreshFlow.class).size(),
                            "one refresh flow serves every scope set"));
        }

        private RecordingProducer recordingProducer() {
            OidcConfig oidc = OidcConfig.builder()
                    .issuer(server.issuer())
                    .allowedEgressHosts(List.of(LoopbackHost.ADDRESS))
                    .clientId("gateway-client")
                    .clientSecret("secret")
                    .scopes(List.of("openid"))
                    .redirectUri(REDIRECT_URI)
                    .session(OidcConfig.Session.builder().mode("server").ttlSeconds(3600).build())
                    .build();
            GatewayConfig gatewayConfig = GatewayConfig.builder().version(1).oidc(oidc)
                    .egressTls(oidcHostname(false)).build();
            return new RecordingProducer(gatewayConfig, TOKEN_VALIDATOR);
        }

        private ClientConfiguration backChannelFor(SanMismatchedJwksServer target, @Nullable EgressTlsConfig egressTls) {
            OidcConfig oidc = OidcConfig.builder()
                    .issuer(target.issuer())
                    .allowedEgressHosts(List.of(LoopbackHost.ADDRESS))
                    .clientId("gateway-client")
                    .clientSecret("secret")
                    .scopes(List.of("openid"))
                    .redirectUri(REDIRECT_URI)
                    .session(OidcConfig.Session.builder().mode("server").ttlSeconds(3600).build())
                    .build();
            return assembledBackChannel(producer(oidc, egressTls, TestTlsConfigurationRegistry.empty()), oidc);
        }

        private static EgressTlsConfig oidcHostname(boolean verify) {
            return new EgressTlsConfig(true, true, null, verify, null);
        }
    }

    /**
     * A producer that records every back-channel configuration it builds, building each exactly as the
     * production method does. Only the recording is added.
     * {@link Vetoed} because {@code @ApplicationScoped} is inherited: without it the test-class index a
     * {@code @QuarkusTest} run builds would see a second producer bean.
     */
    @Vetoed
    private static final class RecordingProducer extends BffRuntimeProducer {

        /** The configurations the producer built, in call order. */
        private final List<ClientConfiguration> built = new CopyOnWriteArrayList<>();

        RecordingProducer(GatewayConfig gatewayConfig, TokenValidator tokenValidator) {
            super(gatewayConfig, new RouteTable(List.of()), new SingletonInstance<>(tokenValidator),
                    new JwksTrustProfileResolver(TestTlsConfigurationRegistry.empty()), REVOCATION_EXECUTOR,
                    new GatewayJson(new ObjectMapper()), new RecordingTimers().vertx(), unreadMetrics());
        }

        @Override
        ClientConfiguration backChannelConfiguration(OidcConfig oidc) {
            ClientConfiguration configuration = super.backChannelConfiguration(oidc);
            built.add(configuration);
            return configuration;
        }
    }

    /**
     * Deletes one entry of the SAN-mismatch fixture's temp tree, surfacing a failed cleanup rather than
     * swallowing it.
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

    /**
     * Tests that drive a runtime the producer built against {@link StubIdentityProvider}, so that what
     * is asserted is the request an identity provider actually receives rather than a value carried on
     * a configuration object.
     * <p>
     * <strong>The runtime reaches the stub through configuration alone</strong> — the route a deployment
     * with a private-CA identity provider takes. {@code oidc.issuer} is the stub's issuer,
     * {@code egress_tls.oidc_tls_profile} names a profile the test registry binds to the stub's root
     * certificate, and {@code egress_tls.oidc_verify_hostname} stays at its default. Nothing is relaxed
     * to get there, and {@link #discoveryReachesTheStubThroughTheNamedProfile()} with its two matched
     * controls is what shows it: the same dial is refused without the profile, and a plain-HTTP issuer
     * is refused before anything is sent.
     * <p>
     * <strong>The four back-channel legs that present the client credential.</strong> The pushed
     * authorization request is driven through the runtime's own reserved login dispatch, and the code
     * exchange through that login followed by the callback dispatch; the refresh grant and the
     * revocation through the two seams the assembled refresh coordinator holds. Unless a test scripts
     * an answer, the stub accepts every push and its token endpoint refuses every grant, so each token
     * leg ends in a refusal and the assertion is made on the request the stub recorded.
     * <p>
     * <strong>The pushed authorization request.</strong> A login redirect carries {@code client_id} and
     * {@code request_uri} and nothing else, so nothing else about the authorization request can be read
     * from it. Whatever a test asserts about that request — its scope set, its {@code state} — is read
     * from the form body the stub's pushed-authorization-request endpoint recorded.
     * <p>
     * <strong>The sender constraint.</strong> Every token request carries a DPoP proof, and the tests of
     * the binding check script the token endpoint's answer: a success answer that is not bound to the
     * proof key is refused by the runtime, and one that is bound is accepted.
     * <p>
     * <strong>What the captured records cover.</strong> The assertion that no record carries the client
     * secret reads every captured record down to {@code DEBUG}. The root level alone does not open the
     * loggers of the gateway and of the token library for that — see {@link SheriffDebugCapture} — so
     * the extension is registered here, and the assertion first proves that a {@code DEBUG} record of
     * the loggers on the back-channel legs is captured.
     */
    @Nested
    @EnableTestLogger(rootLevel = TestLogLevel.DEBUG)
    @ExtendWith(SheriffDebugCapture.class)
    @DisplayName("Produced runtime against the stub identity provider")
    class StubIdentityProviderRuntime {

        private static final String PROFILE = "stub-idp";
        private static final String CLIENT_ID = "gateway-client";
        private static final Instant NOW = Instant.parse("2026-07-25T10:00:00Z");
        private static final String CLIENT_ASSERTION = "client_assertion";
        private static final String CLIENT_ASSERTION_TYPE = "client_assertion_type";
        private static final String JWT_BEARER_ASSERTION = "urn:ietf:params:oauth:client-assertion-type:jwt-bearer";
        private static final String CLIENT_SECRET_PARAMETER = "client_secret";
        private static final String AUTHORIZATION = "Authorization";
        private static final String BASIC_SCHEME = "Basic ";
        private static final String KEY_FILE_FIELD = "oidc.client_authentication.key_file";
        private static final String SENDER_CONSTRAINT_KEY_FILE_FIELD = "oidc.sender_constraint.key_file";
        private static final String GENERATED_CLIENT_AUTHENTICATION_KEY =
                "Signing key for client-authentication generated at startup";
        private static final String DPOP_HEADER = "DPoP";
        private static final String DPOP_NONCE_HEADER = "DPoP-Nonce";
        private static final String TYPE_DPOP = "DPoP";
        private static final String TYPE_BEARER = "Bearer";
        private static final String WITHOUT_CNF = "without cnf";
        private static final String OTHER_KEY = "cnf.jkt of another key";
        /** An RFC 7638 SHA-256 thumbprint: 32 bytes, base64url without padding. */
        private static final String THUMBPRINT_SHAPE = "[A-Za-z0-9_-]{43}";
        private static final String EC_KEY_TYPE = "EC";
        /** The private members of an RSA or EC JWK — none of which the client JWKS path may publish. */
        private static final List<String> PRIVATE_JWK_MEMBERS = List.of("d", "p", "q", "dp", "dq", "qi", "oth");
        private static final ObjectMapper JSON = new ObjectMapper();
        private static final String SCOPED_ROUTE_PREFIX = "/orders";
        /** {@code oidc.scopes ∪ endpoint.scopes} for the scoped session route. */
        private static final Set<String> SCOPED_NEEDED_SCOPES = Set.of("openid", SCOPED_ENDPOINT_SCOPE);
        private static final String OTHER_SCOPED_ROUTE_PREFIX = "/invoices";
        /** The needed scopes of a second scoped session route, differing from the first in one scope. */
        private static final Set<String> OTHER_SCOPED_NEEDED_SCOPES = Set.of("openid", "invoices:read");
        private static final String PARAM_CLIENT_ID = "client_id";
        private static final String PARAM_REQUEST_URI = "request_uri";
        private static final String PARAM_STATE = "state";
        /** The parameter names of a pushed-request redirect, in the order the runtime renders them. */
        private static final List<String> PUSHED_REDIRECT_PARAMETERS = List.of(PARAM_CLIENT_ID, PARAM_REQUEST_URI);
        private static final String REQUEST_URI_PREFIX = "urn:ietf:params:oauth:request_uri:";
        private static final String STEP_UP_ACR = "urn:example:gold";
        private static final int STEP_UP_MAX_AGE = 300;

        @TempDir
        Path keyDirectory;

        private StubIdentityProvider stub;

        @BeforeEach
        void startStub() throws IOException {
            stub = StubIdentityProvider.start();
        }

        @AfterEach
        void stopStub() {
            stub.close();
        }

        /** The three ways a signing key of the client is resolved, each with the algorithm it signs. */
        enum KeyMode {

            PROVIDED_EC("ES256", TestSigningKeys::ecKeyPair),

            PROVIDED_RSA("PS256", TestSigningKeys::rsaKeyPair),

            GENERATED("ES256", null);

            private final String algorithm;
            private final @Nullable Supplier<KeyPair> providedKey;

            KeyMode(String algorithm, @Nullable Supplier<KeyPair> providedKey) {
                this.algorithm = algorithm;
                this.providedKey = providedKey;
            }
        }

        /** The four back-channel legs that present the client credential. */
        enum Leg {
            PUSHED_REQUEST, CODE_EXCHANGE, REFRESH_GRANT, REVOCATION
        }

        /** Three key files the producer must refuse, each written the way an operator gets it wrong. */
        enum RefusedKeyFile {

            MISMATCHED_HALVES {
            @Override
            Path write(Path directory) {
                return TestSigningKeys.writeHalves(directory, TestSigningKeys.ecKeyPair().getPrivate(),
                        TestSigningKeys.ecKeyPair().getPublic());
            }
        },

            ENCRYPTED_BLOCK {
                @Override
                Path write(Path directory) {
                    return TestSigningKeys.writeRelabelledPrivateBlock(directory, TestSigningKeys.sharedRsaKeyPair(),
                            "ENCRYPTED PRIVATE KEY");
                }
            },

            UNDERSIZED_RSA {
                @Override
                Path write(Path directory) {
                    return TestSigningKeys.writeKeyFile(directory, TestSigningKeys.undersizedRsaKeyPair());
                }
            };

            abstract Path write(Path directory);
        }

        /**
         * A key-mode configuration together with the key id its client assertion must carry — known for
         * a provided key, whose thumbprint the test computes itself, and unknown for a generated one.
         */
        private record KeyFixture(OidcConfig oidc, Optional<String> expectedKeyId) {
        }

        /** A client-secret-mode configuration together with the two values its credential is built from. */
        private record SecretFixture(OidcConfig oidc, String clientId, String secret) {

            /** The credential as RFC 6749 section 2.3.1 renders it: both halves form-encoded, then joined. */
            String formEncodedCredential() {
                return URLEncoder.encode(clientId, StandardCharsets.UTF_8) + ":"
                        + URLEncoder.encode(secret, StandardCharsets.UTF_8);
            }

            String basicCredential() {
                return Base64.getEncoder().encodeToString(formEncodedCredential().getBytes(StandardCharsets.UTF_8));
            }
        }

        /**
         * A client-secret-mode configuration whose {@code sender_constraint} block follows a
         * {@link KeyMode}, together with the proof-key thumbprint every proof must then carry — known for
         * a provided key and unknown for a generated one.
         */
        private record SecretKeyFixture(SecretFixture credential, Optional<String> expectedProofKey) {
        }

        /**
         * A widening brought to its callback: the request the widening pushed, the authorization code
         * the callback presented, the code exchange the token endpoint recorded for it and the
         * callback's answer.
         */
        private record WideningCallback(StubIdentityProvider.ReceivedRequest pushed, String code,
        StubIdentityProvider.ReceivedRequest exchange, BffRuntime.ReservedHttpResponse answered) {
        }

        static Stream<Arguments> keyModesOnEveryLeg() {
            return Stream.of(KeyMode.values())
                    .flatMap(mode -> Stream.of(Leg.values()).map(leg -> Arguments.of(mode, leg)));
        }

        @Test
        @DisplayName("Should complete discovery against the stub when the trust profile is named")
        void discoveryReachesTheStubThroughTheNamedProfile() {
            OidcConfig oidc = stubOidc().build();
            ClientConfiguration configuration = assembledBackChannel(stubProducer(oidc), oidc);

            ProviderMetadata metadata = assertDoesNotThrow(() -> new DiscoveryResolver(configuration).resolve(),
                    "the profile holds the stub's root, and the served certificate names the dialled address");

            assertAll("the discovery document was fetched from the stub, over a posture nothing relaxed",
                    () -> assertEquals(Optional.of(stub.issuer()), metadata.getIssuer()),
                    () -> assertEquals(Optional.of(stub.url(StubIdentityProvider.Endpoint.TOKEN)),
                            metadata.getTokenEndpoint()),
                    () -> assertEquals(Optional.of(stub.url(StubIdentityProvider.Endpoint.REVOCATION)),
                            metadata.getRevocationEndpoint()),
                    () -> assertTrue(configuration.isVerifyHostname(), "hostname verification stays on"),
                    () -> assertEquals(1, stub.received(StubIdentityProvider.Endpoint.DISCOVERY).size(),
                            "the stub served exactly the one discovery request"));
        }

        @Test
        @DisplayName("Should refuse the same dial when no trust profile is named (matched control)")
        void discoveryIsRefusedWithoutTheProfile() {
            OidcConfig oidc = stubOidc().build();
            DiscoveryResolver withoutProfile = new DiscoveryResolver(assembledBackChannel(
                    producer(oidc, EgressTlsConfig.defaults(), TestTlsConfigurationRegistry.empty()), oidc));

            assertThrows(TransportException.class, withoutProfile::resolve,
                    "the JVM default trust store does not hold the stub's root, so the handshake is refused");

            assertEquals(List.of(), stub.received(StubIdentityProvider.Endpoint.DISCOVERY),
                    "a refused handshake sends no request — the profile is what reaches the stub");
        }

        @Test
        @DisplayName("Should refuse a loopback identity provider the allowance does not name, before anything is sent (matched control)")
        void discoveryIsRefusedWithoutTheEgressAllowance() {
            OidcConfig oidc = stubOidc().allowedEgressHosts(List.of()).build();
            DiscoveryResolver withoutAllowance = new DiscoveryResolver(
                    assembledBackChannel(stubProducer(oidc), oidc));

            TransportException refused = assertThrows(TransportException.class, withoutAllowance::resolve);

            assertAll("the engine's SSRF egress guard stays in force when oidc.allowed_egress_hosts names nothing",
                    () -> assertTrue(refused.getMessage().contains("SSRF egress blocked"),
                            () -> "refused by the egress guard, not by TLS or the scheme: " + refused.getMessage()),
                    () -> assertEquals(List.of(), stub.received(StubIdentityProvider.Endpoint.DISCOVERY),
                            "a refused dial sends no request — the allowance is what reaches the stub"));
        }

        @Test
        @DisplayName("Should hand exactly the declared hosts to the engine and derive none from the issuer or the origin")
        void shouldHandTheDeclaredEgressHostsToTheEngine() {
            OidcConfig declared = stubOidc().allowedEgressHosts(List.of("keycloak", "idp.internal")).build();
            OidcConfig omitted = stubOidc().allowedEgressHosts(null).backChannelOrigin("https://keycloak:8443").build();

            ClientConfiguration withHosts = assembledBackChannel(stubProducer(declared), declared);
            ClientConfiguration withoutHosts = assembledBackChannel(stubProducer(omitted), omitted);

            assertAll("the allowance is the declared list alone",
                    () -> assertEquals(List.of("keycloak", "idp.internal"), withHosts.getAllowedEgressHosts()),
                    () -> assertEquals(List.of(), withoutHosts.getAllowedEgressHosts(),
                            "an omitted list exempts nothing, whatever issuer and back_channel_origin name"),
                    () -> assertFalse(withHosts.isAllowLoopbackEgress(),
                            "the gateway never opens the blanket loopback relaxation"));
        }

        @Test
        @DisplayName("Should refuse a plain-HTTP issuer before anything is sent (matched control)")
        void plainHttpIssuerIsRefusedBeforeAnythingIsSent() {
            OidcConfig oidc = stubOidc().issuer(stub.issuer().replaceFirst("^https", "http")).build();
            DiscoveryResolver plainHttp = new DiscoveryResolver(
                    assembledBackChannel(stubProducer(oidc), oidc));

            TransportException refused = assertThrows(TransportException.class, plainHttp::resolve);

            assertAll("the configuration the producer builds cannot dial plain HTTP",
                    () -> assertNull(refused.getCause(),
                            "the refusal is decided on the scheme: a dial that was attempted and failed would "
                                    + "chain its I/O failure as the cause"),
                    () -> assertEquals(List.of(), stub.received(StubIdentityProvider.Endpoint.DISCOVERY),
                            "the stub records no request"));
        }

        @Test
        @DisplayName("Should record resolved in the published discovery view once a login resolves the metadata")
        void discoveryStatusRecordsResolvedOnFirstEngineUse() {
            BffRuntimeProducer producer = stubProducer(stubOidc().build());
            BffRuntime runtime = producer.bffRuntime();
            DiscoveryCacheStatus.State afterAssembly = producer.discoveryResolver().status().state();

            BffRuntime.ReservedHttpResponse answer = login(runtime, "/");

            assertAll("the first engine use resolves the metadata and records it",
                    () -> assertEquals(DiscoveryCacheStatus.State.NOT_ATTEMPTED, afterAssembly,
                            "precondition: assembly asked the stub for nothing"),
                    () -> assertEquals(302, answer.status(), "precondition: the login went through"),
                    () -> assertEquals(1, stub.received(StubIdentityProvider.Endpoint.DISCOVERY).size(),
                            "the login is what fetched the discovery document"),
                    () -> assertEquals(DiscoveryCacheStatus.State.RESOLVED,
                            producer.discoveryResolver().status().state()));
        }

        /**
         * The readiness probe may obtain the view before anything builds the runtime, so the instance read
         * first has to be the one a later login records into. Read through that first instance, the case
         * fails when the runtime's discovery supplier stops recording, and when the two producer methods
         * stop sharing one view.
         */
        @Test
        @DisplayName("producing the view first builds no runtime and resolves nothing; the runtime then records into it")
        void theViewIsTheOneTheRuntimeRecordsInto() {
            BffRuntimeProducer producer = stubProducer(stubOidc().build());
            GatewayReadinessCheck.DiscoveryState view = producer.discoveryState();
            DiscoveryCacheStatus.State beforeTheRuntime = view.state();
            int discoveriesBeforeTheRuntime = stub.received(StubIdentityProvider.Endpoint.DISCOVERY).size();
            BffRuntime runtime = producer.bffRuntime();

            BffRuntime.ReservedHttpResponse answer = login(runtime, "/");

            assertAll("one view per producer, whichever producer method runs first",
                    () -> assertEquals(DiscoveryCacheStatus.State.NOT_ATTEMPTED, beforeTheRuntime,
                            "producing the view resolves nothing"),
                    () -> assertEquals(0, discoveriesBeforeTheRuntime, "producing the view asks the stub for nothing"),
                    () -> assertEquals(302, answer.status(), "precondition: the login went through"),
                    () -> assertEquals(DiscoveryCacheStatus.State.RESOLVED, view.state(),
                            "the view read before the runtime existed shows what the runtime's login recorded"));
        }

        @Test
        @DisplayName("Should record failed in the published discovery view when the issuer is unreachable")
        void discoveryStatusRecordsFailedForAnUnreachableIssuer() throws Exception {
            String unreachableIssuer = "https://" + LoopbackHost.ADDRESS + ":" + UnreachablePort.pick();
            BffRuntimeProducer producer = stubProducer(stubOidc().issuer(unreachableIssuer).build());
            BffRuntime runtime = producer.bffRuntime();
            DiscoveryCacheStatus.State afterAssembly = producer.discoveryResolver().status().state();

            GatewayException refused = assertThrows(GatewayException.class, () -> login(runtime, "/"),
                    "a login cannot start without the provider metadata");

            assertAll("the failed resolution is recorded, not swallowed",
                    () -> assertEquals(DiscoveryCacheStatus.State.NOT_ATTEMPTED, afterAssembly,
                            "precondition: an unreachable issuer still assembles, because discovery is deferred"),
                    () -> assertEquals(DiscoveryCacheStatus.State.FAILED,
                            producer.discoveryResolver().status().state()),
                    () -> assertEquals(EventType.UPSTREAM_ERROR, refused.getEventType(),
                            "a failed discovery is the 502 of the login contract"));
        }

        /**
         * QR-049: the provider metadata is resolved inside the push seam, so a discovery that fails is
         * the documented {@code 502} of the login and not the engine's own exception, which the edge
         * answers as an unexpected failure.
         */
        @Test
        @DisplayName("Should refuse a login with the 502 event and the discovery-failed reason when discovery fails")
        void loginWithFailedDiscoveryIsRefusedWithThe502Event() {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();
            stub.script(StubIdentityProvider.Endpoint.DISCOVERY,
                    StubIdentityProvider.Answer.json(503, "{\"error\":\"temporarily_unavailable\"}"));

            GatewayException refused = assertThrows(GatewayException.class, () -> login(runtime, "/"));

            assertAll("a login whose discovery fails",
                    () -> assertEquals(EventType.UPSTREAM_ERROR, refused.getEventType()),
                    () -> assertEquals(502, refused.getEventType().httpStatus(), "the edge answers 502"),
                    () -> assertEquals("Pushed authorization request refused (discovery-failed)",
                            refused.getMessage(), "the refusal names its reason and nothing else"),
                    () -> assertInstanceOf(TransportException.class, refused.getCause(),
                            "the engine failure is kept as the cause"),
                    () -> assertEquals(List.of(),
                            stub.received(StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST),
                            "nothing was pushed"));
            LogAsserts.assertLogMessagePresentContaining(TestLogLevel.WARN,
                    BffLogMessages.WARN.AUTHORIZATION_PUSH_REFUSED.resolveIdentifierString());
        }

        @Test
        @DisplayName("Should redirect a login and record no refusal when discovery answers (matched control)")
        void loginWithAnsweringDiscoveryIsRedirected() {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();
            stub.script(StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST, pushAccepted(scriptedRequestUri()));

            BffRuntime.ReservedHttpResponse answer = login(runtime, "/");

            assertEquals(302, answer.status(), "the same login against an answering discovery endpoint goes through");
            LogAsserts.assertNoLogMessagePresent(TestLogLevel.WARN,
                    BffLogMessages.WARN.AUTHORIZATION_PUSH_REFUSED.resolveIdentifierString());
        }

        @Test
        @DisplayName("Should not hammer a refusing discovery endpoint: a failed resolution waits out the minimum refresh interval")
        void discoveryStatusRecordsTheRetryAfterAFailure() {
            BffRuntimeProducer producer = stubProducer(stubOidc().build());
            BffRuntime runtime = producer.bffRuntime();
            stub.script(StubIdentityProvider.Endpoint.DISCOVERY,
                    StubIdentityProvider.Answer.json(503, "{\"error\":\"temporarily_unavailable\"}"));

            assertThrows(GatewayException.class, () -> login(runtime, "/"),
                    "the first login meets a discovery endpoint that refuses");
            DiscoveryCacheStatus.State afterRefusal = producer.discoveryResolver().status().state();
            assertThrows(Exception.class, () -> login(runtime, "/"),
                    "a login inside the minimum refresh interval does not start without the provider metadata");

            assertAll("a failed resolution is retried no sooner than DISCOVERY_MIN_REFRESH_INTERVAL (ADR-0084)",
                    () -> assertEquals(DiscoveryCacheStatus.State.FAILED, afterRefusal),
                    () -> assertEquals(1, stub.received(StubIdentityProvider.Endpoint.DISCOVERY).size(),
                            "the second login inside the interval asked the stub nothing"),
                    () -> assertEquals(DiscoveryCacheStatus.State.FAILED,
                            producer.discoveryResolver().status().state(), "the failure stays reported"));
        }

        @Test
        @DisplayName("Should push the request of a login and redirect with client_id and request_uri only")
        void shouldRedirectALoginThroughThePushedRequestEndpoint() {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();
            String requestUri = scriptedRequestUri();
            stub.script(StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST, pushAccepted(requestUri));
            AtomicReference<BffRuntime.ReservedHttpResponse> redirected = new AtomicReference<>();

            StubIdentityProvider.ReceivedRequest pushed = receivedBy(
                    StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    () -> redirected.set(login(runtime, "/")));

            BffRuntime.ReservedHttpResponse answer = redirected.get();
            String location = answer.locationOptional().orElseThrow();
            Map<String, String> form = pushed.form();
            assertEquals(requestUri, assertPushedRedirect(location, CLIENT_ID),
                    "the redirect carries the request_uri the identity provider answered");
            assertAll("a login of the produced runtime",
                    () -> assertEquals(302, answer.status()),
                    () -> assertEquals(1, answer.setCookieHeaders().size(), "the browser-binding cookie is set"),
                    () -> assertEquals(1, pendingStoreOf(runtime).size(), "the pending authorization is stored"),
                    () -> assertEquals(Set.of("openid"), scopeOf(pushed), "an unrouted login asks for oidc.scopes"),
                    () -> assertEquals("query", form.get("response_mode")),
                    () -> assertEquals(REDIRECT_URI, form.get("redirect_uri")),
                    () -> assertEquals(CLIENT_ID, form.get(PARAM_CLIENT_ID)),
                    () -> assertNotNull(form.get(PARAM_STATE), "the state travels in the pushed request"),
                    () -> assertNotNull(form.get("nonce"), "and the nonce"),
                    () -> assertNotNull(form.get("code_challenge"), "and the PKCE challenge"),
                    () -> assertFalse(location.contains(String.valueOf(form.get(PARAM_STATE))),
                            "none of which the redirect shows the browser"),
                    () -> assertFalse(form.containsKey("dpop_jkt"), "the gateway adds no dpop_jkt"),
                    () -> assertEquals(Optional.empty(), pushed.header(DPOP_HEADER), "and the push carries no proof"));
        }

        @Test
        @DisplayName("Should push the request of a step-up re-drive and redirect with client_id and request_uri only")
        void shouldReDriveAStepUpThroughThePushedRequestEndpoint() {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();
            String requestUri = scriptedRequestUri();
            stub.script(StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST, pushAccepted(requestUri));
            StepUpChallenge challenge = new StepUpChallenge(STEP_UP_ACR, STEP_UP_MAX_AGE);
            SessionRecord session = sessionToElevate();
            AtomicReference<StepUpCoordinator.StepUpOutcome> coordinated = new AtomicReference<>();

            StubIdentityProvider.ReceivedRequest pushed = receivedBy(
                    StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    () -> coordinated.set(runtime.stepUpCoordinator().coordinate(session, challenge, null, QUOTA_KEY, NOW)));

            StepUpCoordinator.StepUpOutcome outcome = coordinated.get();
            Map<String, String> form = pushed.form();
            assertEquals(StepUpCoordinator.StepUpOutcome.Kind.RE_DRIVE, outcome.kind(),
                    "the produced runtime satisfies no challenge silently, so the browser is re-driven");
            assertEquals(requestUri,
                    assertPushedRedirect(Objects.requireNonNull(outcome.location(), "location"), CLIENT_ID),
                    "the re-drive location carries the request_uri the identity provider answered");
            assertAll("a step-up re-drive of the produced runtime",
                    () -> assertEquals(1, outcome.setCookieHeaders().size(), "the browser-binding cookie is set"),
                    () -> assertEquals(1, pendingStoreOf(runtime).size(), "the pending authorization is stored"),
                    () -> assertEquals(STEP_UP_ACR, form.get("acr_values"),
                            "the elevated authentication context travels in the pushed request"),
                    () -> assertEquals(Integer.toString(STEP_UP_MAX_AGE), form.get("max_age"),
                            "and so does the authentication age"),
                    () -> assertEquals(Set.of("openid"), scopeOf(pushed),
                            "the step-up request is built from the static oidc.scopes"),
                    () -> assertEquals("query", form.get("response_mode")),
                    () -> assertNotNull(form.get(PARAM_STATE), "the state travels in the pushed request"));
        }

        @Test
        @DisplayName("Should refuse a login with the 502 event when the identity provider refuses the push, storing nothing")
        void shouldRefuseALoginWhosePushIsRefused() {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();
            stub.script(StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    StubIdentityProvider.Answer.json(400, "{\"error\":\"invalid_request\"}"));

            GatewayException refused = assertThrows(GatewayException.class, () -> login(runtime, "/"));

            assertAll("a login whose authorization request the identity provider refuses",
                    () -> assertEquals(EventType.UPSTREAM_ERROR, refused.getEventType()),
                    () -> assertEquals(502, refused.getEventType().httpStatus(), "the edge answers 502"),
                    () -> assertTrue(String.valueOf(refused.getMessage()).contains("push-failed"),
                            "the refusal names its reason: " + refused.getMessage()),
                    () -> assertEquals(1,
                            stub.received(StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST).size(),
                            "the push did reach the identity provider — the refusal is of its answer"),
                    () -> assertEquals(0, pendingStoreOf(runtime).size(),
                            "nothing is stored for a login that was never started"),
                    () -> assertEquals(1, recordsContaining(TestLogLevel.WARN, pushRefused()),
                            "the refusal is recorded once"));
        }

        @Test
        @DisplayName("Should push a different scope set for two routes whose needed scope sets differ")
        void shouldPushTheScopeSetOfTheRouteALoginLandsOn() {
            BffRuntime runtime = scopedRuntime();

            StubIdentityProvider.ReceivedRequest orders = receivedBy(
                    StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    () -> login(runtime, SCOPED_ROUTE_PREFIX + "/list"));
            StubIdentityProvider.ReceivedRequest invoices = receivedBy(
                    StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    () -> login(runtime, OTHER_SCOPED_ROUTE_PREFIX + "/list"));

            assertAll("two logins of one runtime, landing on two routes",
                    () -> assertEquals(SCOPED_NEEDED_SCOPES, scopeOf(orders)),
                    () -> assertEquals(OTHER_SCOPED_NEEDED_SCOPES, scopeOf(invoices)),
                    () -> assertNotEquals(scopeOf(orders), scopeOf(invoices),
                            "the pushed scope follows the route, it is not one static set"),
                    () -> assertNotEquals(orders.form().get(PARAM_STATE), invoices.form().get(PARAM_STATE),
                            "each login pushes a transaction of its own"));
        }

        @Test
        @DisplayName("a navigation login on a scoped session route requests exactly oidc.scopes united with the endpoint's scopes")
        void sessionRouteLoginRequestsNeededScopes() {
            BffRuntime runtime = scopedRuntime();
            PipelineRequest request = PipelineRequest.builder()
                    .method(HttpMethod.GET)
                    .requestPath(SCOPED_ROUTE_PREFIX + "/list")
                    .queryParameters(List.of())
                    .headers(Map.of("accept", List.of("text/html")))
                    .build();
            request.canonicalPath(new CanonicalPath(SCOPED_ROUTE_PREFIX + "/list", SCOPED_ROUTE_PREFIX + "/list"));
            request.selectedRoute(sessionRoute(SCOPED_NEEDED_SCOPES));

            StubIdentityProvider.ReceivedRequest pushed = receivedBy(
                    StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    () -> runtime.sessionStage().process(request));

            assertEquals(Optional.of(302), request.shortCircuitStatus(), "the navigation is redirected into login");
            assertPushedRedirect(request.responseHeaders().get("Location"), CLIENT_ID);
            assertEquals(SCOPED_NEEDED_SCOPES, scopeOf(pushed),
                    "the pushed request asks for the route's neededScopes — nothing missing, nothing extra, and "
                            + "never the static oidc.scopes alone");
        }

        @Test
        @DisplayName("/auth/login requests the landing route's needed scopes, and oidc.scopes alone for an unrouted target")
        void loginInitiationRequestsReturnTargetScopes() {
            BffRuntime runtime = scopedRuntime();
            AtomicReference<BffRuntime.ReservedHttpResponse> routedRedirect = new AtomicReference<>();
            AtomicReference<BffRuntime.ReservedHttpResponse> unroutedRedirect = new AtomicReference<>();

            StubIdentityProvider.ReceivedRequest routed = receivedBy(
                    StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    () -> routedRedirect.set(login(runtime, SCOPED_ROUTE_PREFIX + "/list")));
            StubIdentityProvider.ReceivedRequest unrouted = receivedBy(
                    StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    () -> unroutedRedirect.set(login(runtime, "/unrouted")));

            assertPushedRedirect(routedRedirect.get().locationOptional().orElseThrow(), CLIENT_ID);
            assertPushedRedirect(unroutedRedirect.get().locationOptional().orElseThrow(), CLIENT_ID);
            assertAll("the producer wires ReturnTargetScopes over the injected route table",
                    () -> assertEquals(SCOPED_NEEDED_SCOPES, scopeOf(routed),
                            "the routed target asks for oidc.scopes united with the endpoint's scopes"),
                    () -> assertEquals(Set.of("openid"), scopeOf(unrouted),
                            "the unrouted target asks for oidc.scopes alone"));
            assertFalse(reachableInstancesOf(runtime, ReturnTargetScopes.class).isEmpty(),
                    "the login-initiation endpoint holds the producer-built resolver");
        }

        // Session widening (ADR-0057) under the pushed request, the sender constraint and the one client
        // authentication (ADR-0058). A widening is an authorization request and a code exchange like a
        // login, and the scope-driven refresh is a refresh grant like the near-expiry one, so each of the
        // tests below drives one of those legs through the produced runtime and asserts on the request the
        // stub recorded. The stub mints no token, so no widening is completed here: what is shown is what
        // the identity provider is sent, and that an answer not bound to the proof key is refused.

        /**
         * The live session's granted set holds a scope the route does not need ({@code profile}) and
         * lacks one it does, so the pushed scope set tells the two candidate bindings apart: a widening
         * for the needed scopes alone would drop {@code profile}.
         */
        @Test
        @DisplayName("Should push the request of a silent session widening and redirect the navigation with client_id and request_uri only")
        void shouldPushASilentWideningOfASessionRouteNavigation() {
            BffRuntime runtime = scopedRuntime();
            String requestUri = scriptedRequestUri();
            stub.script(StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST, pushAccepted(requestUri));
            String sessionCookie = bindLiveSession(runtime, Set.of("openid", "profile"));
            PipelineRequest request = sessionRouteRequest(sessionCookie, "text/html", SCOPED_NEEDED_SCOPES);

            StubIdentityProvider.ReceivedRequest pushed = receivedBy(
                    StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    () -> runtime.sessionStage().process(request));

            String location = request.responseHeaders().get("Location");
            Map<String, String> form = pushed.form();
            assertEquals(Optional.of(302), request.shortCircuitStatus(),
                    "the navigation is redirected rather than relayed");
            assertEquals(requestUri, assertPushedRedirect(location, CLIENT_ID),
                    "the redirect carries the request_uri the identity provider answered, and no prompt, "
                            + "scope or state of its own");
            assertAll("the silent widening of a session route navigation",
                    () -> assertEquals(Set.of("openid", "profile", SCOPED_ENDPOINT_SCOPE), scopeOf(pushed),
                            "the pushed request asks for the granted set united with the route's needed scopes"),
                    () -> assertEquals("none", form.get("prompt"),
                            "the first attempt is silent, and prompt=none travels in the pushed request"),
                    () -> assertEquals("query", form.get("response_mode")),
                    () -> assertEquals(REDIRECT_URI, form.get("redirect_uri")),
                    () -> assertNotNull(form.get(PARAM_STATE), "the state travels in the pushed request"),
                    () -> assertNotNull(form.get("nonce"), "and the nonce"),
                    () -> assertNotNull(form.get("code_challenge"), "and the PKCE challenge"),
                    () -> assertFalse(location.contains(String.valueOf(form.get(PARAM_STATE))),
                            "none of which the redirect shows the browser"),
                    () -> assertNotNull(form.get(CLIENT_ASSERTION),
                            "the push presents the client credential, as the push of a login does"),
                    () -> assertEquals(Optional.empty(), pushed.header(DPOP_HEADER), "and carries no proof"),
                    () -> assertEquals(1, pendingStoreOf(runtime).size(), "the widening's pending record is stored"),
                    () -> assertTrue(request.mediatedBearer().isEmpty(),
                            "the under-scoped session's token is never recorded for the upstream"));
        }

        /**
         * The two attempts of one widening, started at the step-up path: the silent attempt, and the one
         * interactive attempt the callback re-drives when the identity provider answers that interaction
         * is needed. Both go through the runtime's one {@code SessionWidening}, so both are pushed.
         */
        @Test
        @DisplayName("Should push the silent attempt of a step-up widening and its one interactive re-drive, each redirecting with client_id and request_uri only")
        void shouldPushBothAttemptsOfAStepUpWidening() {
            BffRuntime runtime = scopedRuntime();
            String sessionCookie = bind(runtime, sessionGranted(Set.of("openid", "profile")));
            AtomicReference<BffRuntime.ReservedHttpResponse> silent = new AtomicReference<>();
            AtomicReference<BffRuntime.ReservedHttpResponse> interactive = new AtomicReference<>();

            StubIdentityProvider.ReceivedRequest silentPush = receivedBy(
                    StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    () -> silent.set(stepUp(runtime, sessionCookie, SCOPED_ROUTE_PREFIX + "/list")));
            StubIdentityProvider.ReceivedRequest interactivePush = receivedBy(
                    StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    () -> interactive.set(callback(runtime,
                            "error=login_required&state=" + encoded(silentPush.form().get(PARAM_STATE)),
                            bindingCookieOf(silent.get()))));

            assertPushedRedirect(silent.get().locationOptional().orElseThrow(), CLIENT_ID);
            assertPushedRedirect(interactive.get().locationOptional().orElseThrow(), CLIENT_ID);
            Set<String> widened = Set.of("openid", "profile", SCOPED_ENDPOINT_SCOPE);
            assertAll("the two attempts of one step-up widening",
                    () -> assertEquals(302, silent.get().status()),
                    () -> assertEquals(302, interactive.get().status(),
                            "login_required on the silent attempt owes exactly one interactive attempt"),
                    () -> assertEquals("none", silentPush.form().get("prompt"), "the silent attempt pushes prompt=none"),
                    () -> assertFalse(interactivePush.form().containsKey("prompt"),
                            "the interactive attempt pushes no prompt, so the identity provider may interact"),
                    () -> assertEquals(widened, scopeOf(silentPush)),
                    () -> assertEquals(widened, scopeOf(interactivePush), "the re-drive asks for the same scope set"),
                    () -> assertNotEquals(silentPush.form().get(PARAM_STATE), interactivePush.form().get(PARAM_STATE),
                            "each attempt pushes a transaction of its own"),
                    () -> assertEquals(1, interactive.get().setCookieHeaders().size(),
                            "the re-drive sets a new browser-binding cookie"),
                    () -> assertNotEquals(bindingCookieOf(silent.get()), bindingCookieOf(interactive.get())),
                    () -> assertEquals(1, pendingStoreOf(runtime).size(),
                            "the silent record was consumed and the interactive one stored"));
        }

        @Test
        @DisplayName("Should refuse a session widening with the 502 event when the identity provider refuses the push, storing nothing and keeping the session")
        void shouldRefuseAWideningWhosePushIsRefused() {
            BffRuntime runtime = scopedRuntime();
            Set<String> granted = Set.of("openid", "profile");
            String sessionCookie = bind(runtime, sessionGranted(granted));
            stub.script(StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    StubIdentityProvider.Answer.json(400, "{\"error\":\"invalid_request\"}"));

            GatewayException refused = assertThrows(GatewayException.class,
                    () -> stepUp(runtime, sessionCookie, SCOPED_ROUTE_PREFIX + "/list"));

            assertAll("a widening whose authorization request the identity provider refuses",
                    () -> assertEquals(EventType.UPSTREAM_ERROR, refused.getEventType()),
                    () -> assertEquals(502, refused.getEventType().httpStatus(), "the edge answers 502"),
                    () -> assertTrue(String.valueOf(refused.getMessage()).contains("push-failed"),
                            "the refusal names its reason: " + refused.getMessage()),
                    () -> assertEquals(1,
                            stub.received(StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST).size(),
                            "the push did reach the identity provider — the refusal is of its answer"),
                    () -> assertEquals(0, pendingStoreOf(runtime).size(),
                            "nothing is stored for a widening that was never started"),
                    () -> assertEquals(granted, liveSessionOf(runtime, sessionCookie).grantedScopes(),
                            "the live session is left as it was"),
                    () -> assertEquals(1, recordsContaining(TestLogLevel.WARN, pushRefused()),
                            "the refusal is recorded once"));
        }

        /**
         * The interactive re-drive has no weaker form either. The silent record is consumed by the
         * callback that asks for the re-drive, so a refused push leaves no pending record at all: the
         * browser holds no binding the identity provider's answer could be bound to.
         */
        @Test
        @DisplayName("Should refuse the interactive re-drive of a widening with the 502 event when its push is refused, storing nothing")
        void shouldRefuseTheInteractiveReDriveWhosePushIsRefused() {
            BffRuntime runtime = scopedRuntime();
            Set<String> granted = Set.of("openid", "profile");
            String sessionCookie = bind(runtime, sessionGranted(granted));
            AtomicReference<BffRuntime.ReservedHttpResponse> silent = new AtomicReference<>();
            StubIdentityProvider.ReceivedRequest silentPush = receivedBy(
                    StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    () -> silent.set(stepUp(runtime, sessionCookie, SCOPED_ROUTE_PREFIX + "/list")));
            String interactionNeeded = "error=interaction_required&state=" + encoded(silentPush.form().get(PARAM_STATE));
            String bindingCookie = bindingCookieOf(silent.get());
            stub.script(StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    StubIdentityProvider.Answer.json(400, "{\"error\":\"invalid_request\"}"));

            GatewayException refused = assertThrows(GatewayException.class,
                    () -> callback(runtime, interactionNeeded, bindingCookie));

            assertAll("an interactive re-drive whose authorization request the identity provider refuses",
                    () -> assertEquals(EventType.UPSTREAM_ERROR, refused.getEventType()),
                    () -> assertEquals(502, refused.getEventType().httpStatus(), "the edge answers 502"),
                    () -> assertEquals(2,
                            stub.received(StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST).size(),
                            "the re-drive was pushed, and refused — it was not sent through the browser instead"),
                    () -> assertEquals(0, pendingStoreOf(runtime).size(),
                            "the silent record is consumed and no interactive record is stored"),
                    () -> assertEquals(granted, liveSessionOf(runtime, sessionCookie).grantedScopes(),
                            "the live session is left as it was"));
        }

        /**
         * QR-235: the runtime holds an identity-provider error response to the engine's RFC 9207
         * {@code iss} check before it honours it. On the silent attempt of a widening the
         * {@code error} decides whether an interactive request is pushed, so an error response that
         * names another issuer pushes nothing. The matched control is the same response naming the
         * configured issuer.
         */
        @Test
        @DisplayName("Should not re-drive a widening on an error response that names another issuer (QR-235)")
        void shouldNotReDriveOnAnErrorResponseOfAnotherIssuer() {
            BffRuntime runtime = scopedRuntime();
            String sessionCookie = bind(runtime, sessionGranted(Set.of("openid", "profile")));
            AtomicReference<BffRuntime.ReservedHttpResponse> silent = new AtomicReference<>();
            StubIdentityProvider.ReceivedRequest silentPush = receivedBy(
                    StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    () -> silent.set(stepUp(runtime, sessionCookie, SCOPED_ROUTE_PREFIX + "/list")));
            String foreign = "error=interaction_required&iss=" + encoded("https://other-idp.example.com")
                    + "&state=" + encoded(silentPush.form().get(PARAM_STATE));
            String bindingCookie = bindingCookieOf(silent.get());

            BffRuntime.ReservedHttpResponse answer = callback(runtime, foreign, bindingCookie);

            assertAll("an error response naming another issuer",
                    () -> assertNotEquals(302, answer.status(), "the browser is not sent back to the identity provider"),
                    () -> assertEquals(1,
                            stub.received(StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST).size(),
                            "no interactive request was pushed"),
                    () -> assertEquals(0, pendingStoreOf(runtime).size(),
                            "the silent record is consumed and nothing replaces it"));
        }

        @Test
        @DisplayName("Should re-drive a widening on the same error response naming the configured issuer (control)")
        void shouldReDriveOnAnErrorResponseOfTheConfiguredIssuer() {
            BffRuntime runtime = scopedRuntime();
            String sessionCookie = bind(runtime, sessionGranted(Set.of("openid", "profile")));
            AtomicReference<BffRuntime.ReservedHttpResponse> silent = new AtomicReference<>();
            StubIdentityProvider.ReceivedRequest silentPush = receivedBy(
                    StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    () -> silent.set(stepUp(runtime, sessionCookie, SCOPED_ROUTE_PREFIX + "/list")));
            String own = "error=interaction_required&iss=" + encoded(stub.issuer())
                    + "&state=" + encoded(silentPush.form().get(PARAM_STATE));
            String bindingCookie = bindingCookieOf(silent.get());

            BffRuntime.ReservedHttpResponse answer = callback(runtime, own, bindingCookie);

            assertAll("an error response naming the configured issuer",
                    () -> assertEquals(302, answer.status(), "the interactive attempt is started"),
                    () -> assertEquals(2,
                            stub.received(StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST).size(),
                            "the interactive request was pushed"));
        }

        /**
         * The code exchange of a widening callback runs on the runtime's one flow, through its one
         * token-endpoint client, exactly as the exchange of a login does. So it carries the client
         * credential of the widening's own push and a proof of the key a login's exchange proves.
         */
        @Test
        @DisplayName("Should present the client credential and a DPoP proof on the code exchange of a widening callback")
        void shouldPresentTheClientCredentialAndAProofOnTheCodeExchangeOfAWidening() throws Exception {
            BffRuntime runtime = scopedRuntime();
            String sessionCookie = bind(runtime, sessionGranted(Set.of("openid", "profile")));
            String loginProofKey = proofKeyThumbprint(proofOf(drive(Leg.CODE_EXCHANGE, runtime)));

            WideningCallback widening = wideningAnsweredWithABearerToken(runtime, sessionCookie);

            StubIdentityProvider.ReceivedRequest exchange = widening.exchange();
            String proof = proofOf(exchange);
            JsonNode proofClaims = jwtPart(proof, 1);
            String proofKey = proofKeyThumbprint(proof);
            assertAll("the code exchange of a widening callback",
                    () -> assertEquals("authorization_code", exchange.form().get("grant_type")),
                    () -> assertEquals(widening.code(), exchange.form().get("code")),
                    () -> assertEquals(keyIdOf(widening.pushed()), keyIdOf(exchange),
                            "the exchange presents the client credential the widening's push presented"),
                    () -> assertEquals("dpop+jwt", jwtPart(proof, 0).path("typ").asText(),
                            "the exchange carries a DPoP proof"),
                    () -> assertEquals(stub.url(StubIdentityProvider.Endpoint.TOKEN), proofClaims.path("htu").asText(),
                            "bound to the token endpoint"),
                    () -> assertEquals(loginProofKey, proofKey,
                            "of the one proof key the exchange of a login proves"));
        }

        /**
         * The exchange of the test above is judged as the exchange of a login is: a token response of
         * type {@code Bearer} is refused, and nothing is merged into the live session.
         */
        @Test
        @DisplayName("Should refuse a token response of type Bearer on the code exchange of a widening callback without touching the session")
        void shouldRefuseAWideningWhoseTokenResponseIsNotBound() {
            BffRuntime runtime = scopedRuntime();
            Set<String> granted = Set.of("openid", "profile");
            String sessionCookie = bind(runtime, sessionGranted(granted));
            String accessTokenBefore = liveSessionOf(runtime, sessionCookie).accessToken();

            BffRuntime.ReservedHttpResponse answered =
                    wideningAnsweredWithABearerToken(runtime, sessionCookie).answered();
            SessionRecord after = liveSessionOf(runtime, sessionCookie);
            assertAll("a widening whose tokens are not bound to the proof key",
                    () -> assertEquals(400, answered.status(), "the widening is refused"),
                    () -> assertEquals(List.of(), answered.setCookieHeaders(), "no cookie is set"),
                    () -> assertEquals(Optional.empty(), answered.locationOptional(), "and no redirect issued"),
                    () -> assertEquals(0, recordsContaining(TestLogLevel.INFO,
                            BffLogMessages.INFO.SESSION_WIDENED.resolveIdentifierString()),
                            "nothing was merged into the session"),
                    () -> assertEquals(granted, after.grantedScopes(), "the live session keeps its granted set"),
                    () -> assertEquals(accessTokenBefore, after.accessToken(), "and the token it held"));
        }

        /**
         * The scope-driven refresh a session route makes for a scope inside the granted set goes through
         * the exchange seam the near-expiry refresh uses, so it is sender-constrained and judged like it:
         * the grant carries a proof of the runtime's proof key, and a token response of type
         * {@code Bearer} ends the session as a redeemed grant.
         */
        @Test
        @DisplayName("Should present a DPoP proof on a scope-driven refresh, request exactly the set it is given, and end the session when the token response is of type Bearer")
        void shouldRefuseAScopeDrivenRefreshWhoseTokenResponseIsNotBound() throws Exception {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();
            String nearExpiryProofKey = proofKeyThumbprint(proofOf(drive(Leg.REFRESH_GRANT, runtime)));
            Set<String> requested = Set.of("openid", SCOPED_ENDPOINT_SCOPE);
            String refreshToken = token();
            SessionRecord live = refreshableSession(Set.of("openid"), requested, refreshToken);
            String sessionCookie = bind(runtime, live);
            SessionAuthenticationStage.ScopeRefresh scopeSeam = scopeRefreshSeamOf(runtime);
            stub.script(StubIdentityProvider.Endpoint.TOKEN, tokenAnswer(TYPE_BEARER, token()));
            AtomicReference<SessionAuthenticationStage.RefreshResult> result = new AtomicReference<>();

            StubIdentityProvider.ReceivedRequest grant = receivedBy(StubIdentityProvider.Endpoint.TOKEN,
                    () -> result.set(scopeSeam.refreshForScopes(live, sessionCookie, requested, NOW)));

            String proof = proofOf(grant);
            assertAll("the grant of a scope-driven refresh",
                    () -> assertEquals("refresh_token", grant.form().get("grant_type")),
                    () -> assertEquals(refreshToken, grant.form().get("refresh_token")),
                    () -> assertEquals(requested, scopeOf(grant),
                            "the grant asks for the active set united with the missing scope"),
                    () -> assertNotNull(grant.form().get(CLIENT_ASSERTION), "it presents the client credential"),
                    () -> assertEquals("dpop+jwt", jwtPart(proof, 0).path("typ").asText(), "and a DPoP proof"),
                    () -> assertEquals(nearExpiryProofKey, proofKeyThumbprint(proof),
                            "of the one proof key the near-expiry refresh proves"));
            assertAll("a scope-driven refresh whose tokens are not bound to the proof key",
                    () -> assertInstanceOf(SessionAuthenticationStage.RefreshResult.SessionEnded.class, result.get(),
                            "the identity provider consumed the grant, so the session is not kept"),
                    () -> assertEquals(1, recordsContaining(TestLogLevel.WARN, "redeemed-response-refused"),
                            "the session end is recorded as a redeemed refusal"),
                    () -> assertEquals(Optional.empty(), sessionBindingOf(runtime).resolve(sessionCookie, NOW),
                            "and the session is gone"));
        }

        /**
         * The positive control of the refusal above: the same scope-driven refresh accepts a response of
         * type {@code DPoP} whose access token names the proof key, so the refusal is of the unbound
         * response and not of the scope-driven leg. The stub mints no token; the test supplies the body.
         */
        @Test
        @DisplayName("Should accept, on a scope-driven refresh, a DPoP token response bound to the proof key (control)")
        void shouldAcceptABoundTokenResponseOnAScopeDrivenRefresh() throws Exception {
            KeyFixture fixture = senderConstraintFixture(KeyMode.PROVIDED_EC);
            BffRuntime runtime = stubProducer(fixture.oidc()).bffRuntime();
            Set<String> requested = Set.of("openid", SCOPED_ENDPOINT_SCOPE);
            SessionRecord live = refreshableSession(Set.of("openid"), requested, token());
            String sessionCookie = bind(runtime, live);
            String accessToken = accessTokenBoundTo(fixture.expectedKeyId().orElseThrow(), SUBJECT);
            stub.script(StubIdentityProvider.Endpoint.TOKEN, tokenAnswer(TYPE_DPOP, accessToken));

            SessionAuthenticationStage.RefreshResult result =
                    scopeRefreshSeamOf(runtime).refreshForScopes(live, sessionCookie, requested, NOW);

            SessionRecord mediated = assertInstanceOf(SessionAuthenticationStage.RefreshResult.Mediate.class, result,
                    "a bound response keeps the session").boundSession().session();
            assertAll("a bound token response passes the check on the scope-driven leg",
                    () -> assertEquals(accessToken, mediated.accessToken(), "the session holds the rotated token"),
                    () -> assertEquals(accessToken, liveSessionOf(runtime, sessionCookie).accessToken(),
                            "and it was persisted"));
        }

        /**
         * The widening and the step-up path add no further client of the identity provider. Whatever
         * reaches the pushed-authorization-request endpoint for a login or a widening is the engine
         * flow's own {@link ParClient}, which the runtime's one {@link ScopedEngineFlows} drives; the
         * step-up re-drive pushes through the seam's own client, which makes two in all. Whatever reaches
         * the token endpoint is the runtime's one refusing client, and every authenticated leg holds the
         * one {@link ClientAuthentication}. The walk is type-directed and made on a runtime with
         * {@code oidc.step_up.path} declared, in both client-authentication modes.
         */
        @ParameterizedTest(name = "client secret configured: {0}")
        @ValueSource(booleans = {false, true})
        @DisplayName("Should give the login, the widening and the step-up path one engine flow, one token-endpoint client and one client authentication")
        void shouldShareTheEngineFlowAndOneTokenEndpointClientWithTheWidening(boolean clientSecret) {
            OidcConfig.OidcConfigBuilder oidc = clientSecret
                    ? stubOidc().clientSecret(Generators.letterStrings(16, 32).next())
                    : stubOidc();
            BffRuntime runtime = stubProducer(
                    oidc.stepUp(OidcConfig.StepUp.builder().path("/auth/step-up").build()).build()).bffRuntime();

            ScopedEngineFlows scopedFlows = single(reachableInstancesOf(runtime, ScopedEngineFlows.class),
                    "per-call scope seam");
            AuthorizationCodeFlow engineFlow = single(reachableInstancesOf(runtime, AuthorizationCodeFlow.class),
                    "engine authorization-code flow");
            SessionWidening widening = single(reachableInstancesOf(runtime, SessionWidening.class), "session widening");
            LoginFlow loginFlow = single(reachableInstancesOf(runtime, LoginFlow.class), "login flow");
            StepUpEndpoint stepUpEndpoint = single(reachableInstancesOf(runtime, StepUpEndpoint.class),
                    "step-up endpoint");
            List<TokenEndpointClient> tokenEndpointClients = reachableInstancesOf(runtime, TokenEndpointClient.class);

            assertAll("one identity-provider client of each kind for the whole runtime",
                    () -> assertEquals(2, gatewayParClients(runtime).size(),
                            "exactly two pushed-authorization-request clients: the engine flow's and the step-up one"),
                    () -> assertSame(engineFlow, single(reachableInstancesOf(scopedFlows, AuthorizationCodeFlow.class),
                            "flow behind the seam"), "login and widening push through the runtime's one flow"),
                    () -> assertSame(scopedFlows, single(reachableInstancesOf(widening, ScopedEngineFlows.class),
                            "seam behind the widening"),
                            "a widening pushes through the seam a login pushes through"),
                    () -> assertSame(scopedFlows, single(reachableInstancesOf(loginFlow, ScopedEngineFlows.class),
                            "seam behind the login flow")),
                    () -> assertSame(widening, single(reachableInstancesOf(stepUpEndpoint, SessionWidening.class),
                            "session widening behind the step-up endpoint"),
                            "the step-up path starts its widening through the runtime's one SessionWidening"),
                    () -> assertEquals(1, tokenEndpointClients.size(),
                            "exactly one token-endpoint client is constructed — a second one would be a path "
                                    + "to a token the engine's issuance binding check does not sit on"),
                    () -> assertEquals(TokenEndpointClient.class, tokenEndpointClients.getFirst().getClass(),
                            "and it is the engine's own, which refuses an unbound response"),
                    () -> assertEquals(1, reachableInstancesOf(runtime, ClientAuthentication.class).size(),
                            "every authenticated leg presents the one client authentication"));
        }

        @Test
        @DisplayName("Should name one audience in the client assertion of the pushed request and of the token legs")
        void shouldNameOneAudienceOnThePushedRequestAndTheTokenLegs() throws Exception {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();

            JsonNode pushed = jwtPart(clientAssertionOf(drive(Leg.PUSHED_REQUEST, runtime)), 1);
            JsonNode exchanged = jwtPart(clientAssertionOf(drive(Leg.CODE_EXCHANGE, runtime)), 1);
            JsonNode refreshed = jwtPart(clientAssertionOf(drive(Leg.REFRESH_GRANT, runtime)), 1);

            assertAll("the audience of the client assertion, leg by leg",
                    () -> assertTrue(pushed.path("aud").isTextual(),
                            "the audience of the pushed request is one JSON string: " + pushed.path("aud")),
                    () -> assertEquals(stub.issuer(), pushed.path("aud").asText(),
                            "and it is the configured issuer, not the pushed-authorization-request endpoint"),
                    () -> assertEquals(exchanged.path("aud"), pushed.path("aud"),
                            "the pushed request names the audience the code exchange names"),
                    () -> assertEquals(refreshed.path("aud"), pushed.path("aud"),
                            "and the audience the refresh grant names"),
                    () -> assertNotEquals(exchanged.path("jti").asText(), pushed.path("jti").asText(),
                            "each leg presents an assertion of its own"));
        }

        @ParameterizedTest(name = "{0} key on the {1} leg")
        @MethodSource("keyModesOnEveryLeg")
        @DisplayName("Should present a client assertion signed with the resolved key, and no secret, in key mode")
        void shouldPresentAClientAssertionInKeyMode(KeyMode mode, Leg leg) throws Exception {
            KeyFixture fixture = keyFixture(mode);
            BffRuntime runtime = stubProducer(fixture.oidc()).bffRuntime();

            StubIdentityProvider.ReceivedRequest request = drive(leg, runtime);

            Map<String, String> form = request.form();
            String assertion = form.get(CLIENT_ASSERTION);
            assertNotNull(assertion, "the request body carries no client_assertion: " + form.keySet());
            JsonNode header = jwtPart(assertion, 0);
            JsonNode claims = jwtPart(assertion, 1);
            String keyId = header.path("kid").asText();
            assertAll("private_key_jwt on the " + leg + " leg with a " + mode + " key",
                    () -> assertEquals(JWT_BEARER_ASSERTION, form.get(CLIENT_ASSERTION_TYPE)),
                    () -> assertEquals(mode.algorithm, header.path("alg").asText(),
                            "the algorithm follows the key type"),
                    () -> assertTrue(keyId.matches(THUMBPRINT_SHAPE),
                            "the key id is an RFC 7638 thumbprint: " + keyId),
                    () -> fixture.expectedKeyId().ifPresent(expected -> assertEquals(expected, keyId,
                            "the key id is the thumbprint of the configured key")),
                    () -> assertTrue(claims.path("aud").isTextual(),
                            "the audience is one JSON string, not an array: " + claims.path("aud")),
                    () -> assertEquals(stub.issuer(), claims.path("aud").asText(),
                            "the audience is the configured issuer"),
                    () -> assertEquals(CLIENT_ID, claims.path("iss").asText()),
                    () -> assertEquals(Optional.empty(), request.header(AUTHORIZATION),
                            "key mode sends no Authorization header, so no Basic credential"),
                    () -> assertFalse(form.containsKey(CLIENT_SECRET_PARAMETER),
                            "key mode sends no client_secret parameter"));
        }

        @Test
        @DisplayName("Should sign every leg with the one generated key, and generate a fresh key per runtime")
        void shouldUseOneGeneratedKeyPerRuntime() throws Exception {
            OidcConfig oidc = stubOidc().build();
            BffRuntime runtime = stubProducer(oidc).bffRuntime();
            BffRuntime secondBoot = stubProducer(oidc).bffRuntime();

            String pushedKeyId = keyIdOf(drive(Leg.PUSHED_REQUEST, runtime));
            String exchangeKeyId = keyIdOf(drive(Leg.CODE_EXCHANGE, runtime));
            String refreshKeyId = keyIdOf(drive(Leg.REFRESH_GRANT, runtime));
            String revocationKeyId = keyIdOf(drive(Leg.REVOCATION, runtime));
            String secondBootKeyId = keyIdOf(drive(Leg.REFRESH_GRANT, secondBoot));

            assertAll("one key per assembled runtime",
                    () -> assertEquals(exchangeKeyId, pushedKeyId, "the pushed request signs with the exchange's key"),
                    () -> assertEquals(exchangeKeyId, refreshKeyId, "the refresh grant signs with the exchange's key"),
                    () -> assertEquals(exchangeKeyId, revocationKeyId, "revocation signs with the exchange's key"),
                    () -> assertNotEquals(exchangeKeyId, secondBootKeyId,
                            "the key is generated per startup: a second runtime authenticates with another key"));
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(RefusedKeyFile.class)
        @DisplayName("Should abort the build with CONFIG_INVALID for a key file the resolver refuses")
        void shouldAbortTheBuildOnARefusedKeyFile(RefusedKeyFile refused) throws Exception {
            Path keyFile = refused.write(keyDirectory);
            List<String> keyMembers = Files.readAllLines(keyFile, StandardCharsets.US_ASCII).stream()
                    .filter(line -> !line.isBlank() && !line.startsWith("-----"))
                    .toList();
            BffRuntimeProducer producer = stubProducer(stubOidc().clientAuthentication(keyFileSettings(keyFile)).build());

            GatewayException thrown = assertThrows(GatewayException.class, producer::bffRuntime);

            String message = thrown.getMessage();
            assertAll("the refusal of a " + refused + " key file",
                    () -> assertEquals(EventType.CONFIG_INVALID, thrown.getEventType()),
                    () -> assertTrue(message.contains(KEY_FILE_FIELD),
                            "the refusal must name the configuration field: " + message),
                    () -> assertFalse(keyMembers.isEmpty(), "the fixture must hold content that could leak"),
                    () -> assertTrue(keyMembers.stream().noneMatch(message::contains),
                            "no line of the key file may be echoed: " + message),
                    () -> assertFalse(message.contains(keyFile.toString()),
                            "the configured path is not echoed either: " + message));
        }

        @ParameterizedTest(name = "on the {0} leg")
        @EnumSource(Leg.class)
        @DisplayName("Should present the Basic credential, and no client assertion, in client-secret mode")
        void shouldPresentTheBasicCredentialInClientSecretMode(Leg leg) {
            SecretFixture fixture = secretFixture();
            BffRuntime runtime = stubProducer(fixture.oidc()).bffRuntime();

            StubIdentityProvider.ReceivedRequest request = drive(leg, runtime);

            Map<String, String> form = request.form();
            String authorization = request.header(AUTHORIZATION).orElse("");
            assertTrue(authorization.startsWith(BASIC_SCHEME),
                    "client-secret mode authenticates with an Authorization: Basic header, got: "
                            + request.headers().keySet());
            String[] credential = new String(Base64.getDecoder().decode(authorization.substring(BASIC_SCHEME.length())),
                    StandardCharsets.UTF_8).split(":", -1);
            assertAll("client_secret_basic on the " + leg + " leg",
                    () -> assertEquals(2, credential.length,
                            "the form-encoded halves carry no colon of their own, so exactly one separates them"),
                    () -> assertEquals(fixture.formEncodedCredential(), String.join(":", credential),
                            "the credential is the form-encoded client id and secret"),
                    () -> assertEquals(fixture.clientId(), URLDecoder.decode(credential[0], StandardCharsets.UTF_8)),
                    () -> assertEquals(fixture.secret(), URLDecoder.decode(credential[1], StandardCharsets.UTF_8)),
                    () -> assertFalse(form.containsKey(CLIENT_ASSERTION_TYPE), "no client_assertion_type is sent"),
                    () -> assertFalse(form.containsKey(CLIENT_ASSERTION), "no client_assertion is sent"),
                    () -> assertFalse(form.containsKey(CLIENT_SECRET_PARAMETER),
                            "the secret travels in the header only, never as a form parameter"));
            assertNoRecordCarriesTheSecret(fixture);
        }

        @Test
        @DisplayName("Should report client-secret authentication exactly once per runtime and resolve no client-authentication key")
        void shouldWarnOncePerRuntimeInClientSecretMode() {
            SecretFixture fixture = secretFixture();

            BffRuntime runtime = stubProducer(fixture.oidc()).bffRuntime();
            for (Leg leg : Leg.values()) {
                drive(leg, runtime);
            }

            assertAll("client-secret mode is reported once, at the build, and resolves no key",
                    () -> assertEquals(1, recordsContaining(TestLogLevel.WARN, clientSecretWarning()),
                            "one record per assembled runtime — not one per leg or per scoped configuration"),
                    () -> assertEquals(0, recordsContaining(TestLogLevel.INFO, GENERATED_CLIENT_AUTHENTICATION_KEY),
                            "no client-authentication key is generated when a secret authenticates"));
            assertNoRecordCarriesTheSecret(fixture);
        }

        @Test
        @DisplayName("Should not report client-secret authentication for a runtime built without a secret (matched control)")
        void shouldNotWarnInKeyMode() {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();

            assertAll("key mode: the generated key is recorded and the client-secret warning is absent",
                    () -> assertTrue(runtime.isActive()),
                    () -> assertEquals(0, recordsContaining(TestLogLevel.WARN, clientSecretWarning()),
                            "without oidc.client_secret the warning must not appear"),
                    () -> assertEquals(1, recordsContaining(TestLogLevel.INFO, GENERATED_CLIENT_AUTHENTICATION_KEY),
                            "the handler does see this build: the generated client-authentication key is recorded"));
        }

        /**
         * The published key and the signing key are one key. The key id alone would not show that — an
         * endpoint publishing some other key under the assertion's key id would pass a key-id
         * comparison — so the assertion the stub's token endpoint recorded is verified against the key
         * the client JWKS path published, the way an identity provider verifies it.
         */
        @ParameterizedTest(name = "{0} key")
        @EnumSource(KeyMode.class)
        @DisplayName("Should publish, on the client JWKS path, the key the client assertion is signed with")
        void shouldPublishTheKeyTheClientAssertionIsSignedWith(KeyMode mode)
                throws Exception {
            KeyFixture fixture = keyFixture(mode);
            BffRuntime runtime = stubProducer(fixture.oidc()).bffRuntime();

            JsonNode published = publishedKeyOf(runtime);
            String assertion = clientAssertionOf(drive(Leg.CODE_EXCHANGE, runtime));

            JsonNode header = jwtPart(assertion, 0);
            String publishedKeyId = published.path("kid").asText();
            assertAll("the published " + mode + " key and the client assertion",
                    () -> assertTrue(publishedKeyId.matches(THUMBPRINT_SHAPE),
                            "the published key id is an RFC 7638 thumbprint: " + publishedKeyId),
                    () -> assertEquals(publishedKeyId, header.path("kid").asText(),
                            "the assertion names the published key"),
                    () -> fixture.expectedKeyId().ifPresent(expected -> assertEquals(expected, publishedKeyId,
                            "the published key id is the thumbprint of the configured key")),
                    () -> assertEquals(mode.algorithm, published.path("alg").asText()),
                    () -> assertEquals(header.path("alg").asText(), published.path("alg").asText(),
                            "the published algorithm is the one the assertion is signed with"),
                    () -> assertEquals("sig", published.path("use").asText()),
                    () -> assertTrue(PRIVATE_JWK_MEMBERS.stream().noneMatch(published::has),
                            "no private key member is published: " + memberNamesOf(published)),
                    () -> assertTrue(verifies(published, assertion),
                            "the assertion's signature verifies against the published key"));
        }

        /**
         * The negative control for the signature verification above, and the per-startup property of a
         * generated key seen from the endpoint: a second runtime publishes another key, under which the
         * first runtime's assertion does not verify.
         */
        @Test
        @DisplayName("Should publish a fresh generated key per runtime, under which another runtime's assertion fails (control)")
        void shouldPublishAFreshGeneratedKeyPerRuntime() throws Exception {
            OidcConfig oidc = stubOidc().build();
            BffRuntime runtime = stubProducer(oidc).bffRuntime();
            BffRuntime secondBoot = stubProducer(oidc).bffRuntime();

            JsonNode published = publishedKeyOf(runtime);
            JsonNode secondBootPublished = publishedKeyOf(secondBoot);
            String assertion = clientAssertionOf(drive(Leg.REFRESH_GRANT, runtime));

            assertAll("each runtime publishes its own generated key",
                    () -> assertNotEquals(published.path("kid").asText(), secondBootPublished.path("kid").asText(),
                            "a second runtime publishes another key"),
                    () -> assertEquals(published, publishedKeyOf(runtime),
                            "one runtime publishes the same key on every request"),
                    () -> assertTrue(verifies(published, assertion), "the assertion verifies under its own runtime's key"),
                    () -> assertFalse(verifies(secondBootPublished, assertion),
                            "and not under the other runtime's key — the verification is of this key, not of any key"));
        }

        @Test
        @DisplayName("Should publish the key set without contacting the identity provider")
        void shouldPublishWithoutContactingTheIdentityProvider() throws Exception {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();

            publishedKeyOf(runtime);

            assertAll("the key set is served from the runtime alone",
                    () -> assertEquals(List.of(), stub.received(StubIdentityProvider.Endpoint.DISCOVERY)),
                    () -> assertEquals(List.of(), stub.received(StubIdentityProvider.Endpoint.TOKEN)));
        }

        @Test
        @DisplayName("Should answer a method other than GET with 405 and Allow: GET in key mode")
        void shouldRefuseAnotherMethodOnTheClientJwksPathInKeyMode() {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();

            BffRuntime.ReservedHttpResponse response = clientJwks(runtime, "POST");

            assertAll("POST on the client JWKS path in key mode",
                    () -> assertEquals(405, response.status()),
                    () -> assertEquals(Map.of("Allow", "GET"), response.headers()),
                    () -> assertEquals(Optional.empty(), response.bodyOptional()));
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {"GET", "HEAD", "POST"})
        @DisplayName("Should answer the client JWKS path 404 with no body in client-secret mode")
        void shouldWithholdTheKeySetInClientSecretMode(String method) {
            BffRuntime runtime = stubProducer(secretFixture().oidc()).bffRuntime();

            BffRuntime.ReservedHttpResponse response = clientJwks(runtime, method);

            assertAll(method + " on the client JWKS path with a client secret configured",
                    () -> assertTrue(runtime.isActive(), "the path is dispatched by an active runtime"),
                    () -> assertEquals(404, response.status(),
                            "there is no client-authentication key, so there is nothing to publish"),
                    () -> assertEquals(Map.of(), response.headers(),
                            "no header of the endpoint's own — neither no-store nor Allow: the edge answers "
                                    + "this outcome with the response of an unrouted path"),
                    () -> assertEquals(Optional.empty(), response.bodyOptional(), "no body, not an empty key set"),
                    () -> assertEquals(0, recordsContaining(TestLogLevel.INFO, GENERATED_CLIENT_AUTHENTICATION_KEY),
                            "no client-authentication key was generated to answer it"));
        }

        @ParameterizedTest(name = "{0} sender-constraint key")
        @EnumSource(KeyMode.class)
        @DisplayName("Should present a DPoP proof for the token endpoint on the code exchange")
        void shouldPresentADpopProofOnTheCodeExchange(KeyMode mode) throws Exception {
            KeyFixture fixture = senderConstraintFixture(mode);
            BffRuntime runtime = stubProducer(fixture.oidc()).bffRuntime();

            String proof = proofOf(drive(Leg.CODE_EXCHANGE, runtime));

            JsonNode header = jwtPart(proof, 0);
            JsonNode claims = jwtPart(proof, 1);
            JsonNode proofKey = header.path("jwk");
            String thumbprint = proofKeyThumbprint(proof);
            assertAll("the DPoP proof of the code exchange with a " + mode + " key",
                    () -> assertEquals("dpop+jwt", header.path("typ").asText()),
                    () -> assertEquals(mode.algorithm, header.path("alg").asText(),
                            "the algorithm follows the key type"),
                    () -> assertTrue(proofKey.isObject(), "the proof embeds its public key: " + header),
                    () -> assertTrue(PRIVATE_JWK_MEMBERS.stream().noneMatch(proofKey::has),
                            "no private key member travels in the proof: " + memberNamesOf(proofKey)),
                    () -> assertEquals("POST", claims.path("htm").asText()),
                    () -> assertEquals(stub.url(StubIdentityProvider.Endpoint.TOKEN), claims.path("htu").asText(),
                            "the proof is bound to the token endpoint"),
                    () -> assertTrue(thumbprint.matches(THUMBPRINT_SHAPE),
                            "the proof key has an RFC 7638 thumbprint: " + thumbprint),
                    () -> fixture.expectedKeyId().ifPresent(expected -> assertEquals(expected, thumbprint,
                            "the proof is signed with the configured sender-constraint key")));
        }

        /**
         * One sender constraint binds every flow. The runtime holds one authorization-code flow, which
         * pushes every login and widening and redeems every callback code, and one refresh flow; both are
         * driven through the runtime's own seams.
         */
        @ParameterizedTest(name = "{0} sender-constraint key")
        @EnumSource(KeyMode.class)
        @DisplayName("Should prove possession of one key on the code exchange and on a refresh")
        void shouldProveOneKeyOnEveryFlow(KeyMode mode) throws Exception {
            KeyFixture fixture = senderConstraintFixture(mode);
            BffRuntime runtime = stubProducer(fixture.oidc()).bffRuntime();

            String codeExchangeKey = proofKeyThumbprint(proofOf(drive(Leg.CODE_EXCHANGE, runtime)));
            String refreshKey = proofKeyThumbprint(proofOf(drive(Leg.REFRESH_GRANT, runtime)));

            assertAll("one proof key for the whole runtime, with a " + mode + " key",
                    () -> assertEquals(1, reachableInstancesOf(runtime, AuthorizationCodeFlow.class).size(),
                            "one flow serves the login, the widening and every callback exchange"),
                    () -> assertEquals(codeExchangeKey, refreshKey,
                            "the refresh grant proves possession of the code exchange's key"),
                    () -> fixture.expectedKeyId().ifPresent(expected -> assertEquals(expected, codeExchangeKey,
                            "and that key is the configured sender-constraint key")));
        }

        @Test
        @DisplayName("Should answer a DPoP-Nonce challenge with exactly one retry whose proof carries the nonce")
        void shouldRetryOnceWithTheChallengedNonce() throws Exception {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();
            String nonce = token();
            stub.script(StubIdentityProvider.Endpoint.TOKEN, new StubIdentityProvider.Answer(400,
                    Map.of(DPOP_NONCE_HEADER, nonce, "Content-Type", "application/json"),
                    "{\"error\":\"use_dpop_nonce\"}"));

            BffRuntime.ReservedHttpResponse callback = loginAndCallback(runtime, token());

            List<StubIdentityProvider.ReceivedRequest> received =
                    stub.received(StubIdentityProvider.Endpoint.TOKEN);
            assertEquals(2, received.size(), "the challenge is answered by exactly one retry");
            String challenged = proofOf(received.getFirst());
            String retried = proofOf(received.getLast());
            JsonNode challengedClaims = jwtPart(challenged, 1);
            JsonNode retriedClaims = jwtPart(retried, 1);
            assertAll("the retry of a DPoP-Nonce challenge",
                    () -> assertTrue(challengedClaims.path("nonce").isMissingNode(),
                            "the first proof carries no nonce"),
                    () -> assertEquals(nonce, retriedClaims.path("nonce").asText(),
                            "the retry's proof echoes the challenged nonce"),
                    () -> assertNotEquals(challengedClaims.path("jti").asText(), retriedClaims.path("jti").asText(),
                            "the retry carries a fresh single-use proof"),
                    () -> assertEquals(proofKeyThumbprint(challenged), proofKeyThumbprint(retried),
                            "signed with the same key"),
                    () -> assertEquals(400, callback.status(),
                            "the stub refuses the retried grant, so the login is not completed"));
        }

        /**
         * The positive control of the binding check on an assembled runtime: a token response of type
         * {@code DPoP}, whose access token validates against the runtime's own validator and names the
         * proof key, is accepted. The stub mints no token, so the test supplies the response body.
         */
        @Test
        @DisplayName("Should accept, on the refresh seam, a DPoP token response bound to the proof key")
        void shouldAcceptABoundTokenResponseOnTheRefreshSeam() throws Exception {
            KeyFixture fixture = senderConstraintFixture(KeyMode.PROVIDED_EC);
            BffRuntime runtime = stubProducer(fixture.oidc()).bffRuntime();
            String accessToken = accessTokenBoundTo(fixture.expectedKeyId().orElseThrow());
            stub.script(StubIdentityProvider.Endpoint.TOKEN, tokenAnswer(TYPE_DPOP, accessToken));
            String refreshToken = token();

            RotationResult rotated = refreshExchangeOf(runtime).exchange(refreshToken, Set.of("openid"));

            assertAll("a bound token response passes the check and the engine's validation",
                    () -> assertEquals(accessToken, rotated.accessToken().getRawToken()),
                    () -> assertEquals(refreshToken, rotated.refreshToken(),
                            "the response rotated nothing, so the presented refresh token stays in use"));
        }

        @Test
        @DisplayName("Should keep the published client key apart from the proof key when both keys are generated")
        void shouldKeepThePublishedKeyApartFromTheProofKey() throws Exception {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();

            String publishedKeyId = publishedKeyOf(runtime).path("kid").asText();
            String proofKey = proofKeyThumbprint(proofOf(drive(Leg.CODE_EXCHANGE, runtime)));

            assertNotEquals(publishedKeyId, proofKey,
                    "the client JWKS path publishes the client-authentication key, not the DPoP proof key");
        }

        /**
         * FAPI 2.0 section 6.8: a key serves one purpose. One PEM written to two paths is the same key
         * in two files — the copy the pre-boot file comparison cannot see, because it reads no key
         * material — and the very same path names it twice. The runtime does not rely on the pre-boot
         * rule for either: both are refused while the runtime is assembled, once both keys are read, with
         * a message that names both fields and neither path nor key id.
         */
        @Test
        @DisplayName("Should abort the build with CONFIG_INVALID when one key is provided for client authentication and DPoP")
        void shouldRefuseOneKeyForBothPurposes() {
            KeyPair keyPair = TestSigningKeys.ecKeyPair();
            Path clientKeyFile = TestSigningKeys.writeKeyFile(keyDirectory, keyPair);
            Path copiedKeyFile = TestSigningKeys.writeKeyFile(keyDirectory, keyPair);
            String keyId = new DpopProofGenerator(keyPair, KeyMode.PROVIDED_EC.algorithm).jkt();
            Map<String, Path> dpopKeyFiles = Map.of(
                    "the same key under a second path", copiedKeyFile,
                    "the very same path", clientKeyFile);

            assertAll("one key for both purposes is refused, however it is named",
                    dpopKeyFiles.entrySet().stream().map(dpopKeyFile -> (Executable) () -> {
                        BffRuntimeProducer producer = stubProducer(stubOidc()
                                .clientAuthentication(keyFileSettings(clientKeyFile))
                                .senderConstraint(senderConstraintSettings(dpopKeyFile.getValue()))
                                .build());

                        GatewayException thrown = assertThrows(GatewayException.class, producer::bffRuntime,
                                dpopKeyFile.getKey());

                        String message = thrown.getMessage();
                        assertAll(dpopKeyFile.getKey(),
                                () -> assertEquals(EventType.CONFIG_INVALID, thrown.getEventType()),
                                () -> assertTrue(message.contains(KEY_FILE_FIELD),
                                        "the refusal names the client-authentication field: " + message),
                                () -> assertTrue(message.contains(SENDER_CONSTRAINT_KEY_FILE_FIELD),
                                        "the refusal names the sender-constraint field: " + message),
                                () -> assertTrue(message.contains("FAPI 2.0 section 6.8"),
                                        "the refusal names the requirement it enforces: " + message),
                                () -> assertFalse(message.contains(keyId), "no key id is echoed: " + message),
                                () -> assertFalse(message.contains(clientKeyFile.getFileName().toString())
                                        || message.contains(copiedKeyFile.getFileName().toString()),
                                        "no configured path is echoed: " + message));
                    }));
        }

        /** The matched control of {@link #shouldRefuseOneKeyForBothPurposes()}: two keys, two files. */
        @Test
        @DisplayName("Should build an active runtime that publishes one provided key and proves the other")
        void shouldUseTwoProvidedKeysForTheTwoPurposes() throws Exception {
            KeyPair clientKey = TestSigningKeys.ecKeyPair();
            KeyPair dpopKey = TestSigningKeys.ecKeyPair();
            OidcConfig oidc = stubOidc()
                    .clientAuthentication(keyFileSettings(TestSigningKeys.writeKeyFile(keyDirectory, clientKey)))
                    .senderConstraint(senderConstraintSettings(TestSigningKeys.writeKeyFile(keyDirectory, dpopKey)))
                    .build();
            BffRuntime runtime = stubProducer(oidc).bffRuntime();

            String publishedKeyId = publishedKeyOf(runtime).path("kid").asText();
            String proofKey = proofKeyThumbprint(proofOf(drive(Leg.CODE_EXCHANGE, runtime)));

            assertAll("two provided keys, each serving its own purpose",
                    () -> assertTrue(runtime.isActive()),
                    () -> assertEquals(new DpopProofGenerator(clientKey, KeyMode.PROVIDED_EC.algorithm).jkt(),
                            publishedKeyId, "the client JWKS path publishes the client-authentication key"),
                    () -> assertEquals(new DpopProofGenerator(dpopKey, KeyMode.PROVIDED_EC.algorithm).jkt(),
                            proofKey, "the proofs are signed with the sender-constraint key"));
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(RefusedKeyFile.class)
        @DisplayName("Should abort the build with CONFIG_INVALID for a sender-constraint key file the resolver refuses")
        void shouldAbortTheBuildOnARefusedSenderConstraintKeyFile(RefusedKeyFile refused) throws Exception {
            Path keyFile = refused.write(keyDirectory);
            List<String> keyMembers = Files.readAllLines(keyFile, StandardCharsets.US_ASCII).stream()
                    .filter(line -> !line.isBlank() && !line.startsWith("-----"))
                    .toList();
            BffRuntimeProducer producer =
                    stubProducer(stubOidc().senderConstraint(senderConstraintSettings(keyFile)).build());

            GatewayException thrown = assertThrows(GatewayException.class, producer::bffRuntime);

            String message = thrown.getMessage();
            assertAll("the refusal of a " + refused + " sender-constraint key file",
                    () -> assertEquals(EventType.CONFIG_INVALID, thrown.getEventType()),
                    () -> assertTrue(message.contains(SENDER_CONSTRAINT_KEY_FILE_FIELD),
                            "the refusal must name the configuration field: " + message),
                    () -> assertFalse(message.contains(KEY_FILE_FIELD),
                            "and not the client-authentication one, which is not at fault: " + message),
                    () -> assertFalse(keyMembers.isEmpty(), "the fixture must hold content that could leak"),
                    () -> assertTrue(keyMembers.stream().noneMatch(message::contains),
                            "no line of the key file may be echoed: " + message),
                    () -> assertFalse(message.contains(keyFile.toString()),
                            "the configured path is not echoed either: " + message));
        }

        /**
         * The binding check is tied to the assembled runtime by type: whichever token-endpoint client
         * the flows post through, it must be the refusing one, and there must be exactly one — a second
         * client would be a second path to a token, and one the check does not sit on. The walk is
         * type-directed, in the style of the query-mode builder assertion: a field rename does not
         * break it, a flow built over the engine's own client does.
         */
        @Test
        @DisplayName("Should hand every flow the engine's one token-endpoint client, which refuses an unbound response")
        void shouldWireTheEngineTokenEndpointClientIntoEveryFlow() {
            List<TokenEndpointClient> keyMode = reachableInstancesOf(
                    stubProducer(stubOidc().build()).bffRuntime(), TokenEndpointClient.class);
            List<TokenEndpointClient> secretMode = reachableInstancesOf(
                    stubProducer(secretFixture().oidc()).bffRuntime(), TokenEndpointClient.class);

            assertAll("the token-endpoint client of the runtime, in both client-authentication modes",
                    () -> assertFalse(keyMode.isEmpty(),
                            "no TokenEndpointClient was reachable from the assembled runtime — this test must "
                                    + "never pass vacuously; if the producer's wiring moved, retarget the walk"),
                    () -> assertEquals(1, keyMode.size(), "key mode shares exactly one client between its flows"),
                    () -> assertEquals(TokenEndpointClient.class, keyMode.getFirst().getClass(),
                            "the engine's own client, not a subclass that could bypass its binding check"),
                    () -> assertEquals(1, secretMode.size(),
                            "client-secret mode shares exactly one client between its flows"),
                    () -> assertEquals(TokenEndpointClient.class, secretMode.getFirst().getClass(),
                            "the check does not depend on how the client authenticates"));
        }

        @Test
        @DisplayName("Should answer a callback 400 without a session cookie when the token response is of type Bearer")
        void shouldRefuseALoginWhoseTokenResponseIsNotBound() {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();
            stub.script(StubIdentityProvider.Endpoint.TOKEN, tokenAnswer(TYPE_BEARER, token()));

            BffRuntime.ReservedHttpResponse callback = loginAndCallback(runtime, token());
            assertAll("a login whose tokens are not bound to the proof key",
                    () -> assertEquals(400, callback.status(), "the login is refused"),
                    () -> assertEquals(List.of(), callback.setCookieHeaders(), "and no session cookie is set"),
                    () -> assertEquals(Optional.empty(), callback.locationOptional(), "nor a redirect issued"),
                    () -> assertEquals(1, stub.received(StubIdentityProvider.Endpoint.TOKEN).size(),
                            "the token endpoint did answer — the refusal is the gateway's"));
        }

        /**
         * What follows from a redeemed refusal — the session destroyed, {@code ApiSheriff-111}, the
         * {@code on_failure} answer — is pinned by {@code TokenRefreshCoordinatorTest} and by the tests
         * of the session stage. This test stops at the seam: the failure the coordinator is handed is
         * one the engine classifies as redeemed.
         */
        @Test
        @DisplayName("Should fail a refresh whose token response is of type Bearer as a redeemed grant")
        void shouldFailARefreshWhoseTokenResponseIsNotBoundAsRedeemed() {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();
            TokenRefreshCoordinator.RefreshExchange exchange = refreshExchangeOf(runtime);
            stub.script(StubIdentityProvider.Endpoint.TOKEN, tokenAnswer(TYPE_BEARER, token()));
            String refreshToken = token();
            Set<String> scopes = Set.of("openid");

            RuntimeException failure = assertThrows(RuntimeException.class,
                    () -> exchange.exchange(refreshToken, scopes));
            assertAll("a refresh whose tokens are not bound to the proof key",
                    () -> assertEquals(RefreshFailureClassification.Kind.REDEEMED,
                            RefreshFlow.classify(failure).kind(),
                            "the identity provider consumed the grant, so the session must not be kept"));
        }

        /**
         * The shapes of an access token a {@code DPoP}-typed answer can carry without naming the proof
         * key: a token with no {@code cnf} claim, and one whose {@code cnf.jkt} names another key. The
         * engine refuses both at its token-endpoint seam, whatever the leg.
         */
        private String accessTokenNotBoundToTheProofKey(String shape) throws Exception {
            return WITHOUT_CNF.equals(shape)
                    ? TestTokenGenerators.accessTokens().next().getRawToken()
                    : accessTokenBoundTo(Generators.letterStrings(43, 43).next());
        }

        @ParameterizedTest(name = "access token: {0}")
        @ValueSource(strings = {WITHOUT_CNF, OTHER_KEY})
        @DisplayName("Should answer a callback 400 without a session cookie when a DPoP token response carries an access token not bound to the proof key")
        void shouldRefuseALoginWhoseAccessTokenIsNotBoundToTheProofKey(String shape) throws Exception {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();
            stub.script(StubIdentityProvider.Endpoint.TOKEN,
                    tokenAnswer(TYPE_DPOP, accessTokenNotBoundToTheProofKey(shape)));

            BffRuntime.ReservedHttpResponse callback = loginAndCallback(runtime, token());

            assertAll("a login whose access token is not bound to the proof key",
                    () -> assertEquals(400, callback.status(), "the login is refused"),
                    () -> assertEquals(List.of(), callback.setCookieHeaders(), "and no session cookie is set"),
                    () -> assertEquals(Optional.empty(), callback.locationOptional(), "nor a redirect issued"),
                    () -> assertEquals(1, stub.received(StubIdentityProvider.Endpoint.TOKEN).size(),
                            "the token endpoint did answer — the refusal is the engine's"));
        }

        @ParameterizedTest(name = "access token: {0}")
        @ValueSource(strings = {WITHOUT_CNF, OTHER_KEY})
        @DisplayName("Should fail a refresh whose DPoP access token is not bound to the proof key as a redeemed grant")
        void shouldFailARefreshWhoseAccessTokenIsNotBoundToTheProofKeyAsRedeemed(String shape) throws Exception {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();
            TokenRefreshCoordinator.RefreshExchange exchange = refreshExchangeOf(runtime);
            stub.script(StubIdentityProvider.Endpoint.TOKEN,
                    tokenAnswer(TYPE_DPOP, accessTokenNotBoundToTheProofKey(shape)));
            String refreshToken = token();
            Set<String> scopes = Set.of("openid");

            RuntimeException failure = assertThrows(RuntimeException.class,
                    () -> exchange.exchange(refreshToken, scopes));

            assertEquals(RefreshFailureClassification.Kind.REDEEMED, RefreshFlow.classify(failure).kind(),
                    "the identity provider consumed the grant, so the session must not be kept");
        }

        // Client-secret authentication together with pushed requests and DPoP. Only the client
        // authentication differs in that mode, so each test below drives a runtime built with
        // oidc.client_secret over the legs the key-mode tests above drive, and asserts on the request
        // the stub recorded: the Basic credential in place of the client assertion, and everything else
        // — the pushed request, the proof, the nonce retry, the binding check — unchanged.

        @ParameterizedTest(name = "{0} sender-constraint key")
        @EnumSource(KeyMode.class)
        @DisplayName("Should push the request of a login and of a step-up with the Basic credential in client-secret mode")
        void shouldPushWithTheBasicCredentialInClientSecretMode(KeyMode mode) {
            SecretFixture fixture = secretFixture(mode).credential();
            BffRuntime runtime = stubProducer(fixture.oidc()).bffRuntime();
            StepUpChallenge challenge = new StepUpChallenge(STEP_UP_ACR, STEP_UP_MAX_AGE);
            SessionRecord session = sessionToElevate();
            AtomicReference<BffRuntime.ReservedHttpResponse> redirected = new AtomicReference<>();
            AtomicReference<StepUpCoordinator.StepUpOutcome> coordinated = new AtomicReference<>();

            StubIdentityProvider.ReceivedRequest loginPush = receivedBy(
                    StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    () -> redirected.set(login(runtime, "/")));
            StubIdentityProvider.ReceivedRequest stepUpPush = receivedBy(
                    StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    () -> coordinated.set(runtime.stepUpCoordinator().coordinate(session, challenge, null, QUOTA_KEY, NOW)));

            assertPresentsTheBasicCredentialOnly(fixture, loginPush, "the pushed request of the login");
            assertPresentsTheBasicCredentialOnly(fixture, stepUpPush, "the pushed request of the step-up");
            assertPushedRedirect(redirected.get().locationOptional().orElseThrow(), fixture.clientId());
            assertPushedRedirect(Objects.requireNonNull(coordinated.get().location(), "location"),
                    fixture.clientId());
            assertAll("the two pushed requests of a client-secret runtime",
                    () -> assertEquals(fixture.clientId(), loginPush.form().get(PARAM_CLIENT_ID)),
                    () -> assertEquals(STEP_UP_ACR, stepUpPush.form().get("acr_values"),
                            "the step-up request is the elevated one"),
                    () -> assertEquals(Optional.empty(), loginPush.header(DPOP_HEADER), "the login push carries no proof"),
                    () -> assertEquals(Optional.empty(), stepUpPush.header(DPOP_HEADER),
                            "the step-up push carries no proof"));
            assertNoRecordCarriesTheSecret(fixture);
        }

        @ParameterizedTest(name = "{0} sender-constraint key")
        @EnumSource(KeyMode.class)
        @DisplayName("Should present the Basic credential and a DPoP proof of one key on every token leg in client-secret mode")
        void shouldBindEveryTokenLegInClientSecretMode(KeyMode mode) throws Exception {
            SecretKeyFixture keyed = secretFixture(mode);
            SecretFixture fixture = keyed.credential();
            BffRuntime runtime = stubProducer(fixture.oidc()).bffRuntime();

            StubIdentityProvider.ReceivedRequest codeExchange = drive(Leg.CODE_EXCHANGE, runtime);
            StubIdentityProvider.ReceivedRequest refresh = drive(Leg.REFRESH_GRANT, runtime);

            assertPresentsTheBasicCredentialOnly(fixture, codeExchange, "the code exchange");
            assertPresentsTheBasicCredentialOnly(fixture, refresh, "the refresh grant");
            String codeExchangeKey = assertCarriesAProof(codeExchange, mode);
            String refreshKey = assertCarriesAProof(refresh, mode);
            assertAll("one proof key on every token leg of a client-secret runtime, with a " + mode + " key",
                    () -> assertEquals(codeExchangeKey, refreshKey,
                            "the refresh grant proves possession of the code exchange's key"),
                    () -> keyed.expectedProofKey().ifPresent(expected -> assertEquals(expected, codeExchangeKey,
                            "and that key is the configured sender-constraint key")));
            assertNoRecordCarriesTheSecret(fixture);
        }

        @ParameterizedTest(name = "{0} sender-constraint key")
        @EnumSource(KeyMode.class)
        @DisplayName("Should retry a DPoP-Nonce challenge once, with the nonce and the same Basic credential, in client-secret mode")
        void shouldRetryANonceChallengeWithTheSameCredentialInClientSecretMode(KeyMode mode) throws Exception {
            SecretFixture fixture = secretFixture(mode).credential();
            BffRuntime runtime = stubProducer(fixture.oidc()).bffRuntime();
            String nonce = token();
            stub.script(StubIdentityProvider.Endpoint.TOKEN, new StubIdentityProvider.Answer(400,
                    Map.of(DPOP_NONCE_HEADER, nonce, "Content-Type", "application/json"),
                    "{\"error\":\"use_dpop_nonce\"}"));

            BffRuntime.ReservedHttpResponse callback = loginAndCallback(runtime, token());

            List<StubIdentityProvider.ReceivedRequest> received =
                    stub.received(StubIdentityProvider.Endpoint.TOKEN);
            assertEquals(2, received.size(), "the challenge is answered by exactly one retry");
            StubIdentityProvider.ReceivedRequest challenged = received.getFirst();
            StubIdentityProvider.ReceivedRequest retried = received.getLast();
            assertPresentsTheBasicCredentialOnly(fixture, challenged, "the challenged code exchange");
            assertPresentsTheBasicCredentialOnly(fixture, retried, "the retried code exchange");
            JsonNode challengedClaims = jwtPart(proofOf(challenged), 1);
            JsonNode retriedClaims = jwtPart(proofOf(retried), 1);
            assertAll("the retry of a DPoP-Nonce challenge in client-secret mode",
                    () -> assertTrue(challengedClaims.path("nonce").isMissingNode(),
                            "the first proof carries no nonce"),
                    () -> assertEquals(nonce, retriedClaims.path("nonce").asText(),
                            "the retry's proof echoes the challenged nonce"),
                    () -> assertNotEquals(challengedClaims.path("jti").asText(), retriedClaims.path("jti").asText(),
                            "the retry carries a fresh single-use proof"),
                    () -> assertEquals(assertCarriesAProof(challenged, mode), assertCarriesAProof(retried, mode),
                            "signed with the same key"),
                    () -> assertEquals(challenged.header(AUTHORIZATION), retried.header(AUTHORIZATION),
                            "and authenticated with the same Basic credential"),
                    () -> assertEquals(400, callback.status(),
                            "the stub refuses the retried grant, so the login is not completed"));
            assertNoRecordCarriesTheSecret(fixture);
        }

        @Test
        @DisplayName("Should revoke with the Basic credential and no DPoP proof in client-secret mode, as in key mode")
        void shouldRevokeWithoutAProofInClientSecretMode() {
            SecretFixture fixture = secretFixture();
            BffRuntime secretRuntime = stubProducer(fixture.oidc()).bffRuntime();
            BffRuntime keyRuntime = stubProducer(stubOidc().build()).bffRuntime();

            StubIdentityProvider.ReceivedRequest secretMode = drive(Leg.REVOCATION, secretRuntime);
            StubIdentityProvider.ReceivedRequest keyMode = drive(Leg.REVOCATION, keyRuntime);

            assertPresentsTheBasicCredentialOnly(fixture, secretMode, "the revocation");
            assertAll("revocation is authenticated, never sender-constrained, in both modes",
                    () -> assertEquals(Optional.empty(), secretMode.header(DPOP_HEADER),
                            "client-secret mode sends no proof with a revocation"),
                    () -> assertEquals(Optional.empty(), keyMode.header(DPOP_HEADER),
                            "and neither does key mode"),
                    () -> assertNotNull(keyMode.form().get(CLIENT_ASSERTION),
                            "the control runtime did authenticate with a client assertion"));
            assertNoRecordCarriesTheSecret(fixture);
        }

        // RP-initiated logout revokes the logged-out session's refresh token (RFC 7009) through
        // BffRuntimeProducer.revokeOnLogout, the binding of RpInitiatedLogout.TokenRevocation. The
        // binding is driven directly against the stub's revocation endpoint, and once through the
        // produced runtime's own reserved logout dispatch, which is what shows the runtime binds it.

        /**
         * The revocation client comes from a key-mode runtime and the client authentication from a
         * client-secret one, so a request that carries the Basic credential was authenticated with the
         * authentication the binding was passed, and with no other.
         */
        @Test
        @DisplayName("Should revoke the logged-out session's refresh token in one RFC 7009 request authenticated with the passed client authentication")
        void shouldRevokeTheRefreshTokenOnLogout() {
            SecretFixture fixture = secretFixture();
            ClientAuthentication passed = clientAuthenticationOf(stubProducer(fixture.oidc()).bffRuntime());
            RevocationClient revocationClient = revocationClientOf(stubProducer(stubOidc().build()).bffRuntime());
            String refreshToken = token();
            SessionRecord session = loggedOutSession(refreshToken);

            StubIdentityProvider.ReceivedRequest request = receivedBy(StubIdentityProvider.Endpoint.REVOCATION,
                    () -> BffRuntimeProducer.revokeOnLogout(revocationClient, this::revocationMetadata, passed,
                            session));

            Map<String, String> form = request.form();
            assertPresentsTheBasicCredentialOnly(fixture, request, "the revocation of a logout");
            assertAll("the RFC 7009 request a logout sends",
                    () -> assertEquals("POST", request.method()),
                    () -> assertEquals(refreshToken, form.get("token"), "the session's refresh token is revoked"),
                    () -> assertEquals("refresh_token", form.get("token_type_hint")),
                    () -> assertNotEquals(session.accessToken(), form.get("token"), "never the access token"),
                    () -> assertEquals(Optional.empty(), request.header(DPOP_HEADER),
                            "a revocation is authenticated, never sender-constrained"));
            assertNoRecordCarriesTheSecret(fixture);
            assertNoRecordCarries(refreshToken, "refresh token");
        }

        @Test
        @DisplayName("Should send no revocation request, read no provider metadata and not throw for a session without a refresh token")
        void shouldSendNothingOnLogoutWithoutARefreshToken() {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();
            AtomicInteger metadataReads = new AtomicInteger();
            Supplier<ProviderMetadata> countingMetadata = () -> {
                metadataReads.incrementAndGet();
                return revocationMetadata();
            };

            assertDoesNotThrow(() -> BffRuntimeProducer.revokeOnLogout(revocationClientOf(runtime),
                    countingMetadata, clientAuthenticationOf(runtime), loggedOutSession(null)));

            assertAll("a logout of a session that holds no refresh token",
                    () -> assertEquals(List.of(), stub.received(StubIdentityProvider.Endpoint.REVOCATION),
                            "nothing is sent to the identity provider"),
                    () -> assertEquals(0, metadataReads.get(), "and the provider metadata is not even read"),
                    () -> assertEquals(1, recordsContaining(TestLogLevel.DEBUG,
                            "nothing to revoke at the identity provider"),
                            "the absence is recorded at DEBUG"));
        }

        /**
         * A provider that declares no {@code revocation_endpoint} leaves nothing to call. That is a
         * property of the provider, not a failure, so it stays at {@code DEBUG} and writes no
         * {@code WARN} line at all.
         */
        @Test
        @DisplayName("Should send no revocation request and not throw when the provider declares no revocation_endpoint")
        void shouldSendNothingOnLogoutWithoutARevocationEndpoint() {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();
            ProviderMetadata withoutRevocation = stubMetadata();
            int warningsBefore = warningCount();

            assertDoesNotThrow(() -> BffRuntimeProducer.revokeOnLogout(revocationClientOf(runtime),
                    () -> withoutRevocation, clientAuthenticationOf(runtime), loggedOutSession(token())));

            assertAll("a logout against a provider without a revocation_endpoint",
                    () -> assertEquals(Optional.empty(), withoutRevocation.getRevocationEndpoint(),
                            "precondition: the metadata names no revocation endpoint"),
                    () -> assertEquals(List.of(), stub.received(StubIdentityProvider.Endpoint.REVOCATION),
                            "nothing is sent to the identity provider"),
                    () -> assertEquals(1, recordsContaining(TestLogLevel.DEBUG, "declares no revocation_endpoint"),
                            "the gap is recorded at DEBUG"),
                    () -> assertEquals(warningsBefore, warningCount(), "and at no level above it"));
        }

        /**
         * The second caller of {@link BffRuntimeProducer#revokeRefreshToken}: the refresh coordinator's
         * best-effort revocation of a refresh token still live after its session ended. Against a
         * provider without a {@code revocation_endpoint} it sends nothing, raises nothing and records
         * the gap at {@code DEBUG} only, exactly as the logout caller does.
         */
        @Test
        @DisplayName("Should send no revocation request on the refresh path when the provider declares no revocation_endpoint")
        void shouldSendNothingOnTheRefreshPathWithoutARevocationEndpoint() {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();
            ProviderMetadata withoutRevocation = stubMetadata();
            int warningsBefore = warningCount();

            assertDoesNotThrow(() -> BffRuntimeProducer.revokeRefreshToken(revocationClientOf(runtime),
                    withoutRevocation, token(), clientAuthenticationOf(runtime)));

            assertAll("a refresh-path revocation against a provider without a revocation_endpoint",
                    () -> assertEquals(Optional.empty(), withoutRevocation.getRevocationEndpoint(),
                            "precondition: the metadata names no revocation endpoint"),
                    () -> assertEquals(List.of(), stub.received(StubIdentityProvider.Endpoint.REVOCATION),
                            "nothing is sent to the identity provider"),
                    () -> assertEquals(1, recordsContaining(TestLogLevel.DEBUG, "declares no revocation_endpoint"),
                            "the gap is recorded at DEBUG"),
                    () -> assertEquals(warningsBefore, warningCount(), "and at no level above it"));
        }

        /** The matched control of the refresh-path case above: a declared endpoint receives one request. */
        @Test
        @DisplayName("Should send one revocation request on the refresh path when the provider declares a revocation_endpoint")
        void shouldRevokeOnTheRefreshPathWithARevocationEndpoint() {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();
            String refreshToken = token();

            StubIdentityProvider.ReceivedRequest request = receivedBy(StubIdentityProvider.Endpoint.REVOCATION,
                    () -> BffRuntimeProducer.revokeRefreshToken(revocationClientOf(runtime), revocationMetadata(),
                            refreshToken, clientAuthenticationOf(runtime)));

            assertAll("the RFC 7009 request the refresh path sends",
                    () -> assertEquals(refreshToken, request.form().get("token"), "the live refresh token is revoked"),
                    () -> assertEquals("refresh_token", request.form().get("token_type_hint")));
            assertNoRecordCarries(refreshToken, "refresh token");
        }

        /**
         * The caller, {@code RpInitiatedLogout}, logs only the exception types of the throwable this
         * binding raises, never the throwable or a message. The binding does not lean on that: neither
         * the message of the throwable it raises nor the message of any cause it chains holds the
         * refresh token it failed to revoke, nor the access token, so the chain is safe wherever it ends up.
         */
        @Test
        @DisplayName("Should throw when the revocation endpoint answers a logout's revocation with a server error")
        void shouldThrowOnLogoutWhenTheRevocationEndpointFails() {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();
            RevocationClient revocationClient = revocationClientOf(runtime);
            ClientAuthentication authentication = clientAuthenticationOf(runtime);
            SessionRecord session = loggedOutSession(token());
            stub.script(StubIdentityProvider.Endpoint.REVOCATION, StubIdentityProvider.Answer.of(503));
            AtomicReference<RuntimeException> raised = new AtomicReference<>();

            StubIdentityProvider.ReceivedRequest request = receivedBy(StubIdentityProvider.Endpoint.REVOCATION,
                    () -> raised.set(assertThrows(RuntimeException.class,
                            () -> BffRuntimeProducer.revokeOnLogout(revocationClient, this::revocationMetadata,
                                    authentication, session),
                            "a non-success answer reaches the caller, which reports it")));

            assertEquals(session.refreshToken(), request.form().get("token"),
                    "the refused request was the revocation of the session's refresh token");
            List<String> carried = messagesOfTheChain(raised.get());
            assertAll("what the raised throwable carries to the caller: " + carried.size() + " message(s)",
                    () -> assertFalse(carried.isEmpty(), "precondition: a throwable was raised"),
                    () -> assertFalse(raised.get() instanceof RpInitiatedLogout.RevocationDiscoveryException,
                            "a failure of the revocation request is not the discovery marker, so the logout "
                                    + "reports it as revocation-request: " + raised.get().getClass().getName()),
                    () -> assertEquals(List.of(), carried.stream()
                                    .filter(message -> message.contains(session.refreshToken())).toList(),
                            "no message of the chain carries the refresh token"),
                    () -> assertEquals(List.of(), carried.stream()
                                    .filter(message -> message.contains(session.accessToken())).toList(),
                            "no message of the chain carries the access token"));
        }

        /**
         * The logout tells a discovery failure from a failure of the revocation request by type alone,
         * so the binding wraps every failure of the metadata supplier into the gateway-side marker,
         * keeps the supplier's failure as its cause and sends nothing. The case above is the matched
         * control: a failure of the revocation request itself is not the marker.
         */
        @Test
        @DisplayName("Should surface a failing metadata supplier as the discovery marker and send no revocation request")
        void shouldSurfaceAFailingMetadataSupplierAsTheDiscoveryMarker() {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();
            RevocationClient revocationClient = revocationClientOf(runtime);
            ClientAuthentication authentication = clientAuthenticationOf(runtime);
            SessionRecord session = loggedOutSession(token());
            IllegalStateException discoveryFailure = new IllegalStateException("discovery unreachable");
            Supplier<ProviderMetadata> failingMetadata = () -> {
                throw discoveryFailure;
            };

            RpInitiatedLogout.RevocationDiscoveryException raised = assertThrows(
                    RpInitiatedLogout.RevocationDiscoveryException.class,
                    () -> BffRuntimeProducer.revokeOnLogout(revocationClient, failingMetadata, authentication, session),
                    "a failure of the metadata supplier reaches the caller as the discovery marker");

            List<String> carried = messagesOfTheChain(raised);
            assertAll("a logout whose provider metadata cannot be obtained",
                    () -> assertSame(discoveryFailure, raised.getCause(),
                            "the supplier's failure is kept as the marker's cause"),
                    () -> assertEquals(List.of(), stub.received(StubIdentityProvider.Endpoint.REVOCATION),
                            "no revocation request is sent without the provider metadata"),
                    () -> assertEquals(List.of(), carried.stream()
                                    .filter(message -> message.contains(session.refreshToken())).toList(),
                            "no message of the chain carries the refresh token"));
        }

        /** The message of {@code thrown} and of every cause it chains, in chain order. */
        private static List<String> messagesOfTheChain(@Nullable Throwable thrown) {
            List<String> messages = new ArrayList<>();
            for (Throwable link = thrown; link != null; link = link.getCause()) {
                messages.add(String.valueOf(link.getMessage()));
            }
            return messages;
        }

        /**
         * The wiring case: the logout the produced runtime dispatches revokes the refresh token of the
         * session it ends, through the runtime's one revocation client and with its one client
         * authentication — the key id is the one every other leg of the runtime signs with.
         */
        @Test
        @DisplayName("Should revoke the session's refresh token when the produced runtime's logout ends the session")
        void shouldRevokeThroughTheProducedLogout() throws Exception {
            BffRuntime runtime = stubProducer(stubOidc().build()).bffRuntime();
            String refreshToken = token();
            String sessionCookie = bind(runtime, loggedOutSession(refreshToken));
            AtomicReference<BffRuntime.ReservedHttpResponse> answered = new AtomicReference<>();

            StubIdentityProvider.ReceivedRequest request = receivedBy(StubIdentityProvider.Endpoint.REVOCATION,
                    () -> answered.set(logout(runtime, sessionCookie)));

            String revocationLegKeyId = keyIdOf(drive(Leg.REVOCATION, runtime));
            assertAll("the logout of the produced runtime",
                    () -> assertEquals(302, answered.get().status(), "the logout completes"),
                    () -> assertEquals(refreshToken, request.form().get("token"),
                            "the ended session's refresh token is revoked"),
                    () -> assertEquals("refresh_token", request.form().get("token_type_hint")),
                    () -> assertEquals(revocationLegKeyId, keyIdOf(request),
                            "with the runtime's one client authentication"),
                    () -> assertEquals(Optional.empty(), sessionBindingOf(runtime).resolve(sessionCookie, NOW),
                            "the local session is ended"),
                    () -> assertEquals(0, recordsContaining(TestLogLevel.WARN,
                            BffLogMessages.WARN.LOGOUT_REVOCATION_FAILED.resolveIdentifierString()),
                            "a revocation the provider accepted is not reported as failed"));
        }

        /**
         * The cookie-mode wiring case. The stateless binding holds nothing server-side, so the session
         * the logout ends is the one sealed in the cookie the request presents, and the revocation request
         * that reaches the identity provider names the refresh token sealed in it — sent through the
         * runtime's one revocation client and with its one client authentication, as in server mode.
         */
        @Test
        @DisplayName("Should revoke the refresh token sealed in the presented cookie when a cookie-mode runtime's logout ends the session")
        void shouldRevokeThroughTheProducedLogoutInCookieMode() throws Exception {
            BffRuntime runtime = stubProducer(stubOidc()
                    .session(OidcConfig.Session.builder().mode("cookie").ttlSeconds(3600).build())
                    .build()).bffRuntime();
            String refreshToken = token();
            String sessionCookie = bind(runtime, loggedOutSession(refreshToken));
            AtomicReference<BffRuntime.ReservedHttpResponse> answered = new AtomicReference<>();

            StubIdentityProvider.ReceivedRequest request = receivedBy(StubIdentityProvider.Endpoint.REVOCATION,
                    () -> answered.set(logout(runtime, sessionCookie)));

            String revocationLegKeyId = keyIdOf(drive(Leg.REVOCATION, runtime));
            assertAll("the logout of the produced cookie-mode runtime",
                    () -> assertInstanceOf(CookieSessionBinding.class, sessionBindingOf(runtime),
                            "precondition: the runtime holds its sessions in the sealed cookie"),
                    () -> assertEquals(302, answered.get().status(), "the logout completes"),
                    () -> assertEquals(refreshToken, request.form().get("token"),
                            "the refresh token sealed in the presented cookie is revoked"),
                    () -> assertEquals("refresh_token", request.form().get("token_type_hint")),
                    () -> assertEquals(revocationLegKeyId, keyIdOf(request),
                            "with the runtime's one client authentication"),
                    () -> assertEquals(0, recordsContaining(TestLogLevel.WARN,
                            BffLogMessages.WARN.LOGOUT_REVOCATION_FAILED.resolveIdentifierString()),
                            "a revocation the provider accepted is not reported as failed"));
        }

        /**
         * Dispatches the reserved logout path on a browser presenting {@code sessionCookie}, with the
         * same-origin proof the logout leg demands before it ends a session.
         */
        private static BffRuntime.ReservedHttpResponse logout(BffRuntime runtime, String sessionCookie) {
            return runtime.dispatch(ReservedEndpoint.LOGOUT,
                    new BffRuntime.ReservedHttpRequest("", sessionCookie, null,
                            new CsrfDefence.FetchMetadata("same-origin", "navigate", "document", null), null, null,
                            null, null, null, "POST", QUOTA_KEY),
                    NOW);
        }

        /** A live session to log out, holding {@code refreshToken} — {@code null} for a session holding none. */
        private static SessionRecord loggedOutSession(@Nullable String refreshToken) {
            return refreshableSession(Set.of("openid"), Set.of("openid"), refreshToken);
        }

        /** The stub's provider metadata, hand-built and naming the stub's revocation endpoint. */
        private ProviderMetadata revocationMetadata() {
            ProviderMetadata metadata = stubMetadata();
            metadata.revocationEndpoint = stub.url(StubIdentityProvider.Endpoint.REVOCATION);
            return metadata;
        }

        /** The one revocation client of an assembled runtime — exactly one, shared by refresh and logout. */
        private static RevocationClient revocationClientOf(BffRuntime runtime) {
            return single(reachableInstancesOf(runtime, RevocationClient.class), "revocation client");
        }

        /** The one client authentication of an assembled runtime. */
        private static ClientAuthentication clientAuthenticationOf(BffRuntime runtime) {
            return single(reachableInstancesOf(runtime, ClientAuthentication.class), "client authentication");
        }

        private static int warningCount() {
            return (int) SheriffDebugCapture.capturedRecords().stream()
                    .filter(captured -> Level.WARNING.equals(captured.getLevel())).count();
        }

        /**
         * Asserts that no record captured so far, down to {@code DEBUG}, carries {@code value} in its
         * message or in the message of a throwable it chains — after proving that a {@code DEBUG} record
         * of the producer and of the engine revocation client is captured at all.
         */
        private static void assertNoRecordCarries(String value, String what) {
            SheriffDebugCapture.assertDebugIsCaptured(BffRuntimeProducer.class, RevocationClient.class);
            List<LogRecord> records = SheriffDebugCapture.capturedRecords();
            assertFalse(records.isEmpty(), "no record was captured, so the absence of the " + what + " proves nothing");
            assertEquals(List.of(), records.stream().map(SheriffDebugCapture::rendered)
                            .filter(line -> line.contains(value)).toList(),
                    "no captured record carries the " + what);
        }

        @ParameterizedTest(name = "{0} sender-constraint key")
        @EnumSource(KeyMode.class)
        @DisplayName("Should refuse, in client-secret mode, a refresh whose token response is of type Bearer as a redeemed grant")
        void shouldRefuseAnUnboundRefreshInClientSecretMode(KeyMode mode) throws Exception {
            SecretFixture fixture = secretFixture(mode).credential();
            BffRuntime runtime = stubProducer(fixture.oidc()).bffRuntime();
            TokenEndpointClient tokenEndpointClient =
                    single(reachableInstancesOf(runtime, TokenEndpointClient.class), "token-endpoint client");
            TokenRefreshCoordinator.RefreshExchange exchange = refreshExchangeOf(runtime);
            stub.script(StubIdentityProvider.Endpoint.TOKEN, tokenAnswer(TYPE_BEARER, token()));
            String refreshToken = token();
            Set<String> scopes = Set.of("openid");

            RuntimeException failure = assertThrows(RuntimeException.class,
                    () -> exchange.exchange(refreshToken, scopes));
            StubIdentityProvider.ReceivedRequest refused =
                    stub.received(StubIdentityProvider.Endpoint.TOKEN).getLast();
            assertPresentsTheBasicCredentialOnly(fixture, refused, "the refused refresh grant");
            assertCarriesAProof(refused, mode);
            assertAll("the binding check of a client-secret runtime",
                    () -> assertEquals(TokenEndpointClient.class, tokenEndpointClient.getClass(),
                            "the one token-endpoint client of the runtime is the engine's own, which refuses"),
                    () -> assertEquals(RefreshFailureClassification.Kind.REDEEMED,
                            RefreshFlow.classify(failure).kind(),
                            "the identity provider consumed the grant, so the session must not be kept"));
            assertNoRecordCarriesTheSecret(fixture);
        }

        /**
         * The positive control of the refusal above: the same client-secret runtime accepts a response of
         * type {@code DPoP} whose access token names the proof key, so the refusal is of the unbound
         * response and not of client-secret mode. The stub mints no token; the test supplies the body.
         */
        @Test
        @DisplayName("Should accept, in client-secret mode, a refresh whose token response is bound to the proof key (control)")
        void shouldAcceptABoundRefreshInClientSecretMode() throws Exception {
            SecretKeyFixture keyed = secretFixture(KeyMode.PROVIDED_EC);
            SecretFixture fixture = keyed.credential();
            BffRuntime runtime = stubProducer(fixture.oidc()).bffRuntime();
            String accessToken = accessTokenBoundTo(keyed.expectedProofKey().orElseThrow());
            stub.script(StubIdentityProvider.Endpoint.TOKEN, tokenAnswer(TYPE_DPOP, accessToken));
            String refreshToken = token();

            RotationResult rotated = refreshExchangeOf(runtime).exchange(refreshToken, Set.of("openid"));

            StubIdentityProvider.ReceivedRequest accepted =
                    stub.received(StubIdentityProvider.Endpoint.TOKEN).getLast();
            assertPresentsTheBasicCredentialOnly(fixture, accepted, "the accepted refresh grant");
            assertAll("a bound token response passes the check in client-secret mode",
                    () -> assertEquals(accessToken, rotated.accessToken().getRawToken()));
            assertNoRecordCarriesTheSecret(fixture);
        }

        /**
         * Asserts that a recorded request authenticates with the {@code client_secret_basic} credential
         * of {@code fixture} and with nothing else: no client assertion and no secret in the form body.
         */
        private static void assertPresentsTheBasicCredentialOnly(SecretFixture fixture,
                StubIdentityProvider.ReceivedRequest request, String what) {
            Map<String, String> form = request.form();
            String authorization = request.header(AUTHORIZATION).orElse("");
            assertTrue(authorization.startsWith(BASIC_SCHEME),
                    what + " authenticates with an Authorization: Basic header, got: " + request.headers().keySet());
            String credential = new String(Base64.getDecoder().decode(authorization.substring(BASIC_SCHEME.length())),
                    StandardCharsets.UTF_8);
            assertAll("client_secret_basic on " + what,
                    () -> assertEquals(fixture.formEncodedCredential(), credential,
                            "the credential is the form-encoded client id and secret, joined by one colon"),
                    () -> assertFalse(form.containsKey(CLIENT_ASSERTION_TYPE), "no client_assertion_type is sent"),
                    () -> assertFalse(form.containsKey(CLIENT_ASSERTION), "no client_assertion is sent"),
                    () -> assertFalse(form.containsKey(CLIENT_SECRET_PARAMETER),
                            "the secret travels in the header only, never as a form parameter"));
        }

        /**
         * Asserts that a recorded token request carries a DPoP proof — a {@code dpop+jwt} that embeds
         * its public key and is signed with the algorithm of {@code mode}.
         *
         * @return the RFC 7638 thumbprint of the proof key
         */
        private static String assertCarriesAProof(StubIdentityProvider.ReceivedRequest request, KeyMode mode)
                throws IOException {
            String proof = proofOf(request);
            JsonNode header = jwtPart(proof, 0);
            assertAll("the DPoP proof of a token request",
                    () -> assertEquals("dpop+jwt", header.path("typ").asText()),
                    () -> assertEquals(mode.algorithm, header.path("alg").asText(), "the algorithm follows the key type"),
                    () -> assertTrue(header.path("jwk").isObject(), "the proof embeds its public key: " + header));
            return proofKeyThumbprint(proof);
        }

        private static BffRuntime.ReservedHttpResponse clientJwks(BffRuntime runtime, String method) {
            return runtime.dispatch(ReservedEndpoint.CLIENT_JWKS,
                    new BffRuntime.ReservedHttpRequest("", null, null, null, null, null, null, null, null, method,
                            QUOTA_KEY), NOW);
        }

        /** The one key a {@code GET} on the client JWKS path publishes, asserting that there is exactly one. */
        private static JsonNode publishedKeyOf(BffRuntime runtime) throws IOException {
            BffRuntime.ReservedHttpResponse response = clientJwks(runtime, "GET");
            assertEquals(200, response.status(), "key mode publishes the client key set");
            assertEquals(Map.of("Cache-Control", "no-store", "Content-Type", "application/json"), response.headers());
            JsonNode document = JSON.readTree(response.bodyOptional().orElseThrow());
            assertEquals(List.of("keys"), memberNamesOf(document), "the document holds the key set and nothing else");
            JsonNode keys = document.path("keys");
            assertEquals(1, keys.size(), "exactly one key is published: " + keys);
            return keys.get(0);
        }

        private static List<String> memberNamesOf(JsonNode object) {
            return object.properties().stream().map(Map.Entry::getKey).toList();
        }

        private static String clientAssertionOf(StubIdentityProvider.ReceivedRequest request) {
            String assertion = request.form().get(CLIENT_ASSERTION);
            assertNotNull(assertion, "the request body carries no client_assertion");
            return assertion;
        }

        /**
         * Verifies a compact JWS against a published JWK with the JDK alone: {@code ES256} over the raw
         * {@code R || S} signature of an EC key, {@code PS256} over an RSA key.
         */
        private static boolean verifies(JsonNode jwk, String compactJws) throws GeneralSecurityException {
            String[] parts = compactJws.split("\\.");
            assertEquals(3, parts.length, "a compact JWS has three parts");
            Signature verifier;
            if (EC_KEY_TYPE.equals(jwk.path("kty").asText())) {
                verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
            } else {
                verifier = Signature.getInstance("RSASSA-PSS");
                verifier.setParameter(new PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1));
            }
            verifier.initVerify(publicKeyOf(jwk));
            verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            return verifier.verify(Base64.getUrlDecoder().decode(parts[2]));
        }

        /** Rebuilds the public key from the published members alone — what an identity provider has to go on. */
        private static PublicKey publicKeyOf(JsonNode jwk) throws GeneralSecurityException {
            if (EC_KEY_TYPE.equals(jwk.path("kty").asText())) {
                assertEquals("P-256", jwk.path("crv").asText(), "the published EC key is on curve P-256");
                AlgorithmParameters parameters = AlgorithmParameters.getInstance(EC_KEY_TYPE);
                parameters.init(new ECGenParameterSpec("secp256r1"));
                return KeyFactory.getInstance(EC_KEY_TYPE).generatePublic(new ECPublicKeySpec(
                        new ECPoint(unsignedMember(jwk, "x"), unsignedMember(jwk, "y")),
                        parameters.getParameterSpec(ECParameterSpec.class)));
            }
            assertEquals("RSA", jwk.path("kty").asText(), "the published key is EC or RSA");
            return KeyFactory.getInstance("RSA").generatePublic(
                    new RSAPublicKeySpec(unsignedMember(jwk, "n"), unsignedMember(jwk, "e")));
        }

        private static BigInteger unsignedMember(JsonNode jwk, String member) {
            return new BigInteger(1, Base64.getUrlDecoder().decode(jwk.path(member).asText()));
        }

        private StubIdentityProvider.ReceivedRequest drive(Leg leg, BffRuntime runtime) {
            return switch (leg) {
                case PUSHED_REQUEST -> pushedRequest(runtime);
                case CODE_EXCHANGE -> codeExchange(runtime);
                case REFRESH_GRANT -> refreshGrant(runtime);
                case REVOCATION -> revocation(runtime);
            };
        }

        /**
         * Drives one login through the runtime's reserved dispatch and returns the pushed authorization
         * request it sent. The stub accepts the push, so the login answers with the redirect.
         */
        private StubIdentityProvider.ReceivedRequest pushedRequest(BffRuntime runtime) {
            StubIdentityProvider.ReceivedRequest request = receivedBy(
                    StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    () -> assertEquals(302, login(runtime, "/").status(),
                            "the stub accepts the push, so the login is redirected to the identity provider"));

            assertEquals("code", request.form().get("response_type"),
                    "the request is the pushed authorization request");
            return request;
        }

        /** Dispatches the reserved login path for {@code returnUrl} on a browser that holds no session. */
        private static BffRuntime.ReservedHttpResponse login(BffRuntime runtime, String returnUrl) {
            return runtime.dispatch(ReservedEndpoint.LOGIN,
                    new BffRuntime.ReservedHttpRequest("", null, null, null, null, returnUrl, null, null, null, "GET",
                            QUOTA_KEY), NOW);
        }

        /** Dispatches the reserved step-up path for {@code returnUrl} on a browser presenting {@code sessionCookie}. */
        private static BffRuntime.ReservedHttpResponse stepUp(BffRuntime runtime, String sessionCookie,
                String returnUrl) {
            return runtime.dispatch(ReservedEndpoint.STEP_UP,
                    new BffRuntime.ReservedHttpRequest("", sessionCookie, null, null, null, returnUrl, null, null, null,
                            "GET", QUOTA_KEY), NOW);
        }

        /** Dispatches the reserved callback path with the raw query and the {@code Cookie} header given. */
        private static BffRuntime.ReservedHttpResponse callback(BffRuntime runtime, String rawQuery,
                String cookieHeader) {
            return runtime.dispatch(ReservedEndpoint.CALLBACK,
                    new BffRuntime.ReservedHttpRequest(rawQuery, cookieHeader, null, null, null, null, null, null, null,
                            "GET", QUOTA_KEY), NOW);
        }

        /** The {@code name=value} pair of the browser-binding cookie a redirect set. */
        private static String bindingCookieOf(BffRuntime.ReservedHttpResponse redirect) {
            assertEquals(1, redirect.setCookieHeaders().size(), "the redirect sets the browser-binding cookie");
            return redirect.setCookieHeaders().getFirst().split(";", 2)[0];
        }

        private static String encoded(@Nullable String value) {
            assertNotNull(value, "the pushed request carries the state the callback has to echo");
            return URLEncoder.encode(value, StandardCharsets.UTF_8);
        }

        /** The one session binding of an assembled runtime, located by the bounded walk. */
        private static SessionBinding sessionBindingOf(BffRuntime runtime) {
            return single(reachableInstancesOf(runtime.sessionStage(), SessionBinding.class), "session binding");
        }

        /** The live session {@code sessionCookie} presents to {@code runtime}, as its binding resolves it now. */
        private static SessionRecord liveSessionOf(BffRuntime runtime, String sessionCookie) {
            return sessionBindingOf(runtime).resolve(sessionCookie, NOW).orElseThrow(
                    () -> new AssertionError("the session is no longer resolvable"));
        }

        /** The scope-driven refresh seam the assembled session stage holds. */
        private static SessionAuthenticationStage.ScopeRefresh scopeRefreshSeamOf(BffRuntime runtime) {
            return single(reachableInstancesOf(runtime.sessionStage(), SessionAuthenticationStage.ScopeRefresh.class),
                    "scope-refresh seam");
        }

        /**
         * A session that holds a refresh token and whose active scope set differs from its granted one —
         * the session a scope-driven refresh is made for.
         */
        private static SessionRecord refreshableSession(Set<String> activeScopes, Set<String> grantedScopes,
                @Nullable String refreshToken) {
            return SessionRecord.builder()
                    .sessionId(SessionRecord.newSessionId())
                    .accessToken(token())
                    .refreshToken(refreshToken)
                    .idToken(token())
                    .sub(SUBJECT)
                    .expiresAt(NOW.plusSeconds(3600))
                    .activeScopes(activeScopes)
                    .grantedScopes(grantedScopes)
                    .build();
        }

        /**
         * A session without a refresh token whose active and granted scope sets are both {@code scopes},
         * valid at the fixed instant the reserved dispatch of these tests is driven with — the session a
         * widening started at the step-up path is made for.
         */
        private static SessionRecord sessionGranted(Set<String> scopes) {
            return refreshableSession(scopes, scopes, null);
        }

        /** Binds {@code session} through the runtime's own binding and returns the cookie pair presenting it. */
        private static String bind(BffRuntime runtime, SessionRecord session) {
            return sessionBindingOf(runtime).bind(session, NOW).setCookieHeaders().getFirst().split(";", 2)[0];
        }

        /**
         * Drives the code exchange through the runtime's reserved login and callback dispatch: the login
         * leg pushes the {@code state} and yields the browser-binding cookie, and the callback presents
         * both with an authorization code. The stub refuses the grant, so the callback answers
         * {@code 400}.
         */
        private StubIdentityProvider.ReceivedRequest codeExchange(BffRuntime runtime) {
            String code = token();

            StubIdentityProvider.ReceivedRequest request = receivedBy(StubIdentityProvider.Endpoint.TOKEN,
                    () -> assertEquals(400, loginAndCallback(runtime, code).status(),
                            "the stub refuses the grant, so the login is not completed"));

            assertAll("the request is the code exchange",
                    () -> assertEquals("authorization_code", request.form().get("grant_type")),
                    () -> assertEquals(code, request.form().get("code")));
            return request;
        }

        /**
         * Drives one login through the runtime's reserved dispatch — the login leg, then the callback
         * presenting {@code code} with the login's {@code state} and browser-binding cookie — and
         * returns the callback's answer. The token endpoint answers from the stub's script, or refuses
         * the grant when nothing is scripted.
         * <p>
         * The redirect of a pushed request carries no {@code state}, so the callback's {@code state} is
         * taken from where the identity provider has it: the form body the stub's
         * pushed-authorization-request endpoint recorded for this login.
         */
        private BffRuntime.ReservedHttpResponse loginAndCallback(BffRuntime runtime, String code) {
            AtomicReference<BffRuntime.ReservedHttpResponse> redirected = new AtomicReference<>();
            StubIdentityProvider.ReceivedRequest pushed = receivedBy(
                    StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    () -> redirected.set(login(runtime, "/")));
            String state = pushed.form().get(PARAM_STATE);
            assertNotNull(state, "the pushed request carries the state the callback has to echo");
            String bindingCookie = redirected.get().setCookieHeaders().getFirst().split(";", 2)[0];
            return runtime.dispatch(ReservedEndpoint.CALLBACK,
                    new BffRuntime.ReservedHttpRequest(
                            "code=" + code + "&state=" + URLEncoder.encode(state, StandardCharsets.UTF_8),
                            bindingCookie, null, null, null, null, null, null, null, "GET", QUOTA_KEY),
                    NOW);
        }

        /**
         * Starts a widening of the session {@code sessionCookie} presents at the step-up path and drives
         * its callback with an authorization code, the widening's {@code state} and both cookies. The
         * token endpoint is scripted to answer the exchange with a token response of type
         * {@code Bearer}, which the stub would otherwise refuse as a grant.
         */
        private WideningCallback wideningAnsweredWithABearerToken(BffRuntime runtime, String sessionCookie) {
            AtomicReference<BffRuntime.ReservedHttpResponse> redirected = new AtomicReference<>();
            StubIdentityProvider.ReceivedRequest pushed = receivedBy(
                    StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST,
                    () -> redirected.set(stepUp(runtime, sessionCookie, SCOPED_ROUTE_PREFIX + "/list")));
            String code = token();
            String query = "code=" + code + "&state=" + encoded(pushed.form().get(PARAM_STATE));
            String cookies = bindingCookieOf(redirected.get()) + "; " + sessionCookie;
            stub.script(StubIdentityProvider.Endpoint.TOKEN, tokenAnswer(TYPE_BEARER, token()));
            AtomicReference<BffRuntime.ReservedHttpResponse> answered = new AtomicReference<>();

            StubIdentityProvider.ReceivedRequest exchange = receivedBy(StubIdentityProvider.Endpoint.TOKEN,
                    () -> answered.set(callback(runtime, query, cookies)));

            return new WideningCallback(pushed, code, exchange, answered.get());
        }

        /** The provider metadata of the stub, hand-built: the issuer, the token endpoint and PKCE S256. */
        private ProviderMetadata stubMetadata() {
            ProviderMetadata metadata = new ProviderMetadata();
            metadata.issuer = stub.issuer();
            metadata.authorizationEndpoint = stub.issuer() + "/authorize";
            metadata.tokenEndpoint = stub.url(StubIdentityProvider.Endpoint.TOKEN);
            metadata.codeChallengeMethodsSupported = List.of(ProviderMetadata.CODE_CHALLENGE_METHOD_S256);
            return metadata;
        }

        private TokenRefreshCoordinator.RefreshExchange refreshExchangeOf(BffRuntime runtime) {
            return single(reachableInstancesOf(refreshCoordinatorOf(runtime),
                    TokenRefreshCoordinator.RefreshExchange.class), "refresh exchange the coordinator holds");
        }

        /** The compact DPoP proof a recorded token request carried. */
        private static String proofOf(StubIdentityProvider.ReceivedRequest request) {
            return request.header(DPOP_HEADER).orElseThrow(
                    () -> new AssertionError("the token request carries no DPoP header: "
                            + request.headers().keySet()));
        }

        /** The RFC 7638 thumbprint of the public key a DPoP proof embeds in its header. */
        private static String proofKeyThumbprint(String proof) throws IOException {
            Map<String, Object> jwk = JSON.convertValue(jwtPart(proof, 0).path("jwk"),
                    new TypeReference<Map<String, Object>>() {
                    });
            return JwkThumbprintUtil.computeThumbprint(jwk);
        }

        /** A success answer of the token endpoint carrying {@code accessToken} under {@code tokenType}. */
        private static StubIdentityProvider.Answer tokenAnswer(String tokenType, String accessToken) {
            ObjectNode body = JSON.createObjectNode()
                    .put("access_token", accessToken)
                    .put("token_type", tokenType)
                    .put("expires_in", 300);
            return StubIdentityProvider.Answer.json(200, body.toString());
        }

        /**
         * An access token the runtime's validator accepts, carrying a {@code cnf} object that names
         * {@code thumbprint}. The stub mints no token, so the test issues one: the claims of a
         * generated test token plus the confirmation claim, signed with the test issuer's own key.
         * The test token library renders a claim as a string or a list, never as an object, which is
         * why the claim is added here rather than through the holder.
         */
        private static String accessTokenBoundTo(String thumbprint) throws Exception {
            return accessTokenBoundTo(thumbprint, null);
        }

        /**
         * {@link #accessTokenBoundTo(String)} naming {@code subject} as its {@code sub} when one is given —
         * a refreshed access token must name the session's subject, which the coordinator's
         * refresh-result verification checks before anything of the rotation is persisted.
         */
        private static String accessTokenBoundTo(String thumbprint, @Nullable String subject) throws Exception {
            TestTokenHolder holder = TestTokenGenerators.accessTokens().next();
            String issued = holder.getRawToken();
            String[] segments = issued.split("\\.");
            assertEquals("RS256", jwtPart(issued, 0).path("alg").asText(),
                    "this helper signs with SHA256withRSA; a holder signing another algorithm needs its own");
            ObjectNode claims = (ObjectNode) jwtPart(issued, 1);
            claims.putObject("cnf").put("jkt", thumbprint);
            if (subject != null) {
                claims.put(ClaimName.SUBJECT.getName(), subject);
            }
            String signingInput = segments[0] + "."
                    + Base64.getUrlEncoder().withoutPadding().encodeToString(JSON.writeValueAsBytes(claims));
            Signature signer = Signature.getInstance("SHA256withRSA");
            signer.initSign(InMemoryKeyMaterialHandler.getPrivateKey(holder.getSigningAlgorithm(), holder.getKeyId()));
            signer.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            return signingInput + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
        }

        /**
         * A key-mode configuration whose {@code sender_constraint} block follows {@code mode}, together
         * with the proof-key thumbprint every proof must then carry — known for a provided key, whose
         * thumbprint the test computes itself, and unknown for a generated one.
         */
        private KeyFixture senderConstraintFixture(KeyMode mode) {
            Supplier<KeyPair> providedKey = mode.providedKey;
            if (providedKey == null) {
                return new KeyFixture(stubOidc().build(), Optional.empty());
            }
            KeyPair keyPair = providedKey.get();
            Path keyFile = TestSigningKeys.writeKeyFile(keyDirectory, keyPair);
            OidcConfig oidc = stubOidc().senderConstraint(senderConstraintSettings(keyFile)).build();
            return new KeyFixture(oidc, Optional.of(new DpopProofGenerator(keyPair, mode.algorithm).jkt()));
        }

        /** A {@code sender_constraint} block naming {@code keyFile}. */
        private static OidcConfig.SenderConstraintSettings senderConstraintSettings(Path keyFile) {
            return new OidcConfig.SenderConstraintSettings(keyFile.toString());
        }

        private StubIdentityProvider.ReceivedRequest refreshGrant(BffRuntime runtime) {
            String refreshToken = token();
            Set<String> scopes = Set.of("openid");
            TokenRefreshCoordinator.RefreshExchange exchange = refreshExchangeOf(runtime);

            StubIdentityProvider.ReceivedRequest request = receivedBy(StubIdentityProvider.Endpoint.TOKEN,
                    () -> assertThrows(RuntimeException.class, () -> exchange.exchange(refreshToken, scopes),
                            "the stub refuses the grant"));

            assertAll("the request is the refresh grant",
                    () -> assertEquals("refresh_token", request.form().get("grant_type")),
                    () -> assertEquals(refreshToken, request.form().get("refresh_token")));
            return request;
        }

        private StubIdentityProvider.ReceivedRequest revocation(BffRuntime runtime) {
            String refreshToken = token();
            TokenRefreshCoordinator.RefreshTokenRevocation revocation = single(
                    reachableInstancesOf(refreshCoordinatorOf(runtime),
                            TokenRefreshCoordinator.RefreshTokenRevocation.class),
                    "revocation seam the coordinator holds");

            StubIdentityProvider.ReceivedRequest request = receivedBy(StubIdentityProvider.Endpoint.REVOCATION,
                    () -> revocation.revoke(refreshToken));

            assertEquals(refreshToken, request.form().get("token"), "the request revokes the presented token");
            return request;
        }

        private TokenRefreshCoordinator refreshCoordinatorOf(BffRuntime runtime) {
            return single(reachableInstancesOf(runtime, TokenRefreshCoordinator.class), "refresh coordinator");
        }

        /** Runs one leg and returns the single request it sent to {@code endpoint}. */
        private StubIdentityProvider.ReceivedRequest receivedBy(StubIdentityProvider.Endpoint endpoint, Runnable leg) {
            int before = stub.received(endpoint).size();
            leg.run();
            List<StubIdentityProvider.ReceivedRequest> received = stub.received(endpoint);
            assertEquals(before + 1, received.size(),
                    "the leg sends exactly one request to the " + endpoint + " endpoint");
            return received.getLast();
        }

        private OidcConfig.OidcConfigBuilder stubOidc() {
            return OidcConfig.builder()
                    .issuer(stub.issuer())
                    .allowedEgressHosts(List.of(LoopbackHost.ADDRESS))
                    .clientId(CLIENT_ID)
                    .scopes(List.of("openid"))
                    .redirectUri(REDIRECT_URI)
                    .session(OidcConfig.Session.builder().mode("server").ttlSeconds(3600).build())
                    .login(OidcConfig.Login.builder().path("/auth/login").build());
        }

        /** A producer whose back-channel reaches the stub through the named trust profile alone. */
        private BffRuntimeProducer stubProducer(OidcConfig oidc) {
            return producer(oidc, new EgressTlsConfig(true, true, null, true, PROFILE),
                    TestTlsConfigurationRegistry.withAnchor(PROFILE, stub.rootCertificate()));
        }

        private KeyFixture keyFixture(KeyMode mode) {
            Supplier<KeyPair> providedKey = mode.providedKey;
            if (providedKey == null) {
                return new KeyFixture(stubOidc().build(), Optional.empty());
            }
            KeyPair keyPair = providedKey.get();
            Path keyFile = TestSigningKeys.writeKeyFile(keyDirectory, keyPair);
            OidcConfig oidc = stubOidc().clientAuthentication(keyFileSettings(keyFile)).build();
            return new KeyFixture(oidc, Optional.of(new DpopProofGenerator(keyPair, mode.algorithm).jkt()));
        }

        /** A {@code client_authentication} block naming {@code keyFile} and declaring no {@code jwks_path}. */
        private static OidcConfig.ClientAuthenticationSettings keyFileSettings(Path keyFile) {
            return OidcConfig.ClientAuthenticationSettings.builder().keyFile(keyFile.toString()).build();
        }

        /**
         * A client id and a secret that both carry characters the form encoding has to escape — a space,
         * a colon, and the reserved characters of a form body — so an unencoded credential and a
         * form-encoded one cannot be the same string.
         */
        private SecretFixture secretFixture() {
            String clientId = "gateway client:" + Generators.letterStrings(4, 8).next();
            String secret = Generators.letterStrings(16, 32).next() + "+/ :&=%" + Generators.letterStrings(4, 8).next();
            return new SecretFixture(stubOidc().clientId(clientId).clientSecret(secret).build(), clientId, secret);
        }

        /**
         * The client-secret fixture with a sender-constraint key resolved the way {@code mode} says: a
         * key file of the mode's key type, or no {@code sender_constraint} block at all for a generated
         * key. No {@code client_authentication} block is declared — the secret authenticates.
         */
        private SecretKeyFixture secretFixture(KeyMode mode) {
            SecretFixture credential = secretFixture();
            Supplier<KeyPair> providedKey = mode.providedKey;
            if (providedKey == null) {
                return new SecretKeyFixture(credential, Optional.empty());
            }
            KeyPair keyPair = providedKey.get();
            Path keyFile = TestSigningKeys.writeKeyFile(keyDirectory, keyPair);
            OidcConfig oidc = stubOidc().clientId(credential.clientId()).clientSecret(credential.secret())
                    .senderConstraint(senderConstraintSettings(keyFile)).build();
            return new SecretKeyFixture(new SecretFixture(oidc, credential.clientId(), credential.secret()),
                    Optional.of(new DpopProofGenerator(keyPair, mode.algorithm).jkt()));
        }

        private String keyIdOf(StubIdentityProvider.ReceivedRequest request) throws IOException {
            return jwtPart(clientAssertionOf(request), 0).path("kid").asText();
        }

        private static JsonNode jwtPart(String compactJwt, int index) throws IOException {
            return JSON.readTree(Base64.getUrlDecoder().decode(compactJwt.split("\\.")[index]));
        }

        /** The decoded query parameters of {@code url}, in URL order; a repeated name fails the test. */
        private static Map<String, String> queryParametersOf(String url) {
            Map<String, String> parameters = new LinkedHashMap<>();
            for (String pair : URI.create(url).getRawQuery().split("&")) {
                String[] nameValue = pair.split("=", 2);
                String name = URLDecoder.decode(nameValue[0], StandardCharsets.UTF_8);
                assertNull(parameters.put(name, nameValue.length == 2
                                ? URLDecoder.decode(nameValue[1], StandardCharsets.UTF_8) : ""),
                        "the URL names " + name + " twice: " + url);
            }
            return parameters;
        }

        /**
         * Asserts that {@code location} is the redirect of a pushed request: the stub's authorization
         * endpoint with {@code client_id} and {@code request_uri}, and nothing else.
         *
         * @return the {@code request_uri} the redirect carries
         */
        private String assertPushedRedirect(String location, String clientId) {
            Map<String, String> query = queryParametersOf(location);
            assertAll("the redirect of a pushed authorization request",
                    () -> assertEquals(stub.issuer() + "/authorize", location.substring(0, location.indexOf('?')),
                            "the browser is sent to the authorization endpoint"),
                    () -> assertEquals(PUSHED_REDIRECT_PARAMETERS, List.copyOf(query.keySet()),
                            "the redirect carries client_id and request_uri and nothing else"),
                    () -> assertEquals(clientId, query.get(PARAM_CLIENT_ID)),
                    () -> assertTrue(String.valueOf(query.get(PARAM_REQUEST_URI)).startsWith(REQUEST_URI_PREFIX),
                            "the request_uri is the identity provider's: " + query.get(PARAM_REQUEST_URI)));
            return query.get(PARAM_REQUEST_URI);
        }

        /** The scope set a recorded pushed authorization request asks for. */
        private static Set<String> scopeOf(StubIdentityProvider.ReceivedRequest pushed) {
            String scope = pushed.form().get("scope");
            assertNotNull(scope, "the pushed request carries no scope parameter: " + pushed.form().keySet());
            return Set.of(scope.split(" "));
        }

        /** A request-URI a test scripts, so the redirect can be shown to carry exactly what the stub answered. */
        private static String scriptedRequestUri() {
            return REQUEST_URI_PREFIX + Generators.letterStrings(16, 24).next();
        }

        private static StubIdentityProvider.Answer pushAccepted(String requestUri) {
            return StubIdentityProvider.Answer.json(201,
                    JSON.createObjectNode().put(PARAM_REQUEST_URI, requestUri).put("expires_in", 60).toString());
        }

        /**
         * An active runtime that reaches the stub through the named trust profile, over a route table
         * carrying two scoped session routes whose needed scope sets differ.
         */
        private BffRuntime scopedRuntime() {
            return producer(stubOidc().build(), new EgressTlsConfig(true, true, null, true, PROFILE),
                    TestTlsConfigurationRegistry.withAnchor(PROFILE, stub.rootCertificate()),
                    new RouteTable(List.of(
                            scopedRoute("orders", SCOPED_ROUTE_PREFIX, SCOPED_NEEDED_SCOPES),
                            scopedRoute("invoices", OTHER_SCOPED_ROUTE_PREFIX, OTHER_SCOPED_NEEDED_SCOPES))))
                    .bffRuntime();
        }

        private static Route scopedRoute(String id, String pathPrefix, Set<String> neededScopes) {
            return Route.builder()
                    .id(id)
                    .match(MatchConfig.builder().pathPrefix(pathPrefix).build())
                    .effectiveAuth(AuthConfig.builder().require(Require.SESSION).build())
                    .effectiveAllowedMethods(Set.of(HttpMethod.GET))
                    .upstream(new ResolvedUpstream("https", id + ".example", 443, ""))
                    .neededScopes(neededScopes)
                    .build();
        }

        /** A live session with no authentication context, the session an upstream step-up challenge meets. */
        private static SessionRecord sessionToElevate() {
            return SessionRecord.builder()
                    .sessionId(SessionRecord.newSessionId())
                    .accessToken(token())
                    .idToken(token())
                    .sub(SUBJECT)
                    .expiresAt(NOW.plusSeconds(3600))
                    .build();
        }

        private static String clientSecretWarning() {
            return ConfigLogMessages.WARN.OIDC_CLIENT_SECRET_AUTHENTICATION.resolveIdentifierString();
        }

        private static String pushRefused() {
            return BffLogMessages.WARN.AUTHORIZATION_PUSH_REFUSED.resolveIdentifierString();
        }

        /** The one pending-authorization store of an assembled runtime, located by the bounded walk. */
        private static InMemoryPendingAuthorizationStore pendingStoreOf(BffRuntime runtime) {
            return single(reachableInstancesOf(runtime, InMemoryPendingAuthorizationStore.class), "pending store");
        }

        private static int recordsContaining(TestLogLevel level, String part) {
            return TestLoggerFactory.getTestHandler().resolveLogMessagesContaining(level, part).size();
        }

        /**
         * Asserts that no record captured so far, down to {@code DEBUG}, carries the secret — neither as
         * written, nor form-encoded, nor inside the Basic credential — in its message or in the message
         * of a throwable it chains.
         * <p>
         * The control comes first: a {@code DEBUG} record of the producer, of the gateway class on
         * the pushed-request leg, and of the two engine clients those legs send through is
         * captured, so the records read below include the {@code DEBUG} output of the code that holds
         * the secret.
         */
        private void assertNoRecordCarriesTheSecret(SecretFixture fixture) {
            SheriffDebugCapture.assertDebugIsCaptured(BffRuntimeProducer.class, ScopedEngineFlows.class,
                    ParClient.class, TokenEndpointClient.class);
            List<LogRecord> records = SheriffDebugCapture.capturedRecords();
            assertFalse(records.isEmpty(),
                    "no record was captured at all, so the absence of the secret would prove nothing");
            List<String> forbidden = List.of(fixture.secret(),
                    URLEncoder.encode(fixture.secret(), StandardCharsets.UTF_8), fixture.basicCredential());
            assertAll("no captured record carries the client secret",
                    records.stream().map(captured -> (Executable) () -> {
                        String rendered = SheriffDebugCapture.rendered(captured);
                        assertTrue(forbidden.stream().noneMatch(rendered::contains),
                                "a " + captured.getLevel() + " record of " + captured.getLoggerName()
                                        + " carries the client secret");
                    }));
        }
    }

    /**
     * {@code oidc.back_channel_origin} and {@code oidc.back_channel_allow_insecure_http} are proven to
     * <em>act</em>, not just parse.
     * <p>
     * <strong>The origin.</strong> The issuer is {@link #PUBLIC_ISSUER}, a name under the RFC 2606
     * {@code .invalid} domain that never resolves, and the stub identity provider advertises exactly that
     * issuer while it listens on loopback. A login can therefore reach the stub only if the engine dials
     * the configured origin instead of the issuer: deleting the {@code backChannelOrigin(...)} call from
     * {@link BffRuntimeProducer#backChannelConfiguration} turns
     * {@link #shouldReachTheIdentityProviderThroughTheOrigin()} red, because discovery then dials the
     * unresolvable issuer. {@link #shouldDialTheIssuerWithoutTheKey()} is the matched control: the same
     * configuration without the key never reaches the stub. The browser, meanwhile, is sent to the
     * authorization endpoint on the public issuer — the origin is transport, never identity.
     * <p>
     * <strong>The cleartext opt-in.</strong> {@code allowInsecureHttp} is set only when the opt-in is
     * {@code true}, on the one configuration every leg dials with, and the widening is reported once per
     * runtime build.
     */
    @Nested
    @EnableTestLogger
    @DisplayName("Back-channel origin (oidc.back_channel_origin) and its cleartext opt-in")
    class BackChannelOrigin {

        private static final String PROFILE = "stub-idp";
        /** RFC 2606: no name under {@code .invalid} resolves, so the issuer itself can never be dialled. */
        private static final String PUBLIC_ISSUER = "https://idp.example.invalid/realms/demo";
        /** An {@code http} origin a cleartext case names; nothing dials it, the cases inspect configuration. */
        private static final String CLEARTEXT_ORIGIN = "http://idp-backchannel.invalid:8080";
        /** An {@code https} origin a case names to show that the opt-in, not the key, decides cleartext. */
        private static final String HTTPS_ORIGIN = "https://idp-backchannel.invalid:8443";
        private static final String SCOPED_ROUTE_PREFIX = "/orders";
        /** {@code oidc.scopes ∪ endpoint.scopes} for the scoped session route. */
        private static final Set<String> SCOPED_NEEDED_SCOPES = Set.of("openid", SCOPED_ENDPOINT_SCOPE);

        private StubIdentityProvider stub;

        @BeforeEach
        void startStub() throws IOException {
            stub = StubIdentityProvider.startAdvertising(PUBLIC_ISSUER);
        }

        @AfterEach
        void stopStub() {
            stub.close();
        }

        @Test
        @DisplayName("Should reach discovery and the pushed request through the origin while the browser is sent to the public issuer")
        void shouldReachTheIdentityProviderThroughTheOrigin() {
            BffRuntime runtime = stubProducer(publicIssuerOidc(stub.origin()), new RouteTable(List.of()))
                    .bffRuntime();

            BffRuntime.ReservedHttpResponse answer = StubIdentityProviderRuntime.login(runtime, "/");

            String location = answer.locationOptional().orElseThrow();
            assertAll("a login whose issuer is unresolvable and whose back channel is the stub's origin",
                    () -> assertEquals(302, answer.status()),
                    () -> assertEquals(PUBLIC_ISSUER + "/authorize", location.substring(0, location.indexOf('?')),
                            "the front channel is untouched: the browser is sent to the public issuer"),
                    () -> assertEquals(1, stub.received(StubIdentityProvider.Endpoint.DISCOVERY).size(),
                            "discovery was dialled at the configured origin, beneath the issuer's path"),
                    () -> assertEquals(1,
                            stub.received(StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST).size(),
                            "the pushed authorization request was dialled at the configured origin"));
        }

        @Test
        @DisplayName("Should dial the unresolvable issuer, and never the stub, without the key (matched control)")
        void shouldDialTheIssuerWithoutTheKey() {
            BffRuntime runtime = stubProducer(publicIssuerOidc(null), new RouteTable(List.of())).bffRuntime();

            assertThrows(GatewayException.class, () -> StubIdentityProviderRuntime.login(runtime, "/"),
                    "without the key discovery dials the issuer, which nothing resolves");

            assertAll("the stub is reachable only through the origin",
                    () -> assertEquals(List.of(), stub.received(StubIdentityProvider.Endpoint.DISCOVERY)),
                    () -> assertEquals(List.of(),
                            stub.received(StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST)));
        }

        @Test
        @DisplayName("Should carry the origin on the one configuration, and push a scoped login through it")
        void shouldCarryTheOriginOnTheOneConfiguration() {
            OidcConfig oidc = publicIssuerOidc(stub.origin());
            BffRuntimeProducer producer = stubProducer(oidc, new RouteTable(List.of(
                    StubIdentityProviderRuntime.scopedRoute("orders", SCOPED_ROUTE_PREFIX, SCOPED_NEEDED_SCOPES))));
            BffRuntime runtime = producer.bffRuntime();

            BffRuntime.ReservedHttpResponse answer =
                    StubIdentityProviderRuntime.login(runtime, SCOPED_ROUTE_PREFIX + "/list");

            ClientConfiguration configuration = producer.backChannelConfiguration(oidc);
            List<StubIdentityProvider.ReceivedRequest> pushed =
                    stub.received(StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST);
            assertAll("the origin is set on the one configuration a scoped login is pushed over",
                    () -> assertEquals(stub.origin(), configuration.getBackChannelOrigin(),
                            "no leg can fall back to dialling the issuer"),
                    () -> assertEquals(302, answer.status(), "the scoped login is redirected"),
                    () -> assertEquals(1, pushed.size(), "its pushed request reached the stub through the origin"),
                    () -> assertEquals(SCOPED_NEEDED_SCOPES, Set.of(String.valueOf(pushed.getFirst().form()
                            .get("scope")).split(" ")), "and it is the scoped login's request"));
        }

        /**
         * The proof of a re-targeted token request names the URL actually contacted, as RFC 9449
         * section 4.3 requires and Keycloak enforces, and not the endpoint the discovery document
         * advertises beneath the public issuer. The stub judges each proof's {@code htu} and
         * {@code htm} against the URL it received the request on and answers {@code invalid_dpop_proof}
         * otherwise, without serving its script. So the second token request exists only because the
         * first proof passed that check and was answered with the scripted nonce challenge, and the
         * second proof names the same received URL, which is exactly the condition under which the stub
         * does not refuse it. A token-sheriff that signs the advertised URL turns this case red: its
         * first proof names {@code https://idp.example.invalid/realms/demo/token}, is refused, and is
         * never retried.
         */
        @Test
        @DisplayName("Should sign every token-request proof for the URL actually contacted")
        void shouldSignEveryTokenRequestProofForTheUrlActuallyContacted() throws Exception {
            BffRuntime runtime = stubProducer(publicIssuerOidc(stub.origin()), new RouteTable(List.of()))
                    .bffRuntime();
            String nonce = token();
            stub.script(StubIdentityProvider.Endpoint.TOKEN, new StubIdentityProvider.Answer(400,
                    Map.of(StubIdentityProviderRuntime.DPOP_NONCE_HEADER, nonce, "Content-Type", "application/json"),
                    "{\"error\":\"use_dpop_nonce\"}"));
            BffRuntime.ReservedHttpResponse redirected = StubIdentityProviderRuntime.login(runtime, "/");
            String state = stub.received(StubIdentityProvider.Endpoint.PUSHED_AUTHORIZATION_REQUEST).getLast().form()
                    .get(StubIdentityProviderRuntime.PARAM_STATE);

            BffRuntime.ReservedHttpResponse callback = StubIdentityProviderRuntime.callback(runtime,
                    "code=" + token() + "&state=" + StubIdentityProviderRuntime.encoded(state),
                    StubIdentityProviderRuntime.bindingCookieOf(redirected));

            String contacted = stub.origin() + "/realms/demo/token";
            List<StubIdentityProvider.ReceivedRequest> received = stub.received(StubIdentityProvider.Endpoint.TOKEN);
            assertEquals(2, received.size(),
                    "the first proof passed the stub's htu check and drew the nonce challenge, so it was retried once");
            JsonNode first = StubIdentityProviderRuntime.jwtPart(
                    StubIdentityProviderRuntime.proofOf(received.getFirst()), 1);
            JsonNode retry = StubIdentityProviderRuntime.jwtPart(
                    StubIdentityProviderRuntime.proofOf(received.getLast()), 1);
            assertAll("both proofs of the re-targeted code exchange name the URL the stub received them on",
                    () -> assertEquals(PUBLIC_ISSUER + "/token", stub.url(StubIdentityProvider.Endpoint.TOKEN),
                            "precondition: the advertised token endpoint is on the unresolvable public issuer"),
                    () -> assertEquals(contacted, first.path("htu").asText(), "the first proof's htu"),
                    () -> assertEquals("POST", first.path("htm").asText(), "the first proof's htm"),
                    () -> assertTrue(first.path("nonce").isMissingNode(), "the first proof carries no nonce"),
                    () -> assertEquals(contacted, retry.path("htu").asText(), "the retry's htu"),
                    () -> assertEquals("POST", retry.path("htm").asText(), "the retry's htm"),
                    () -> assertEquals(nonce, retry.path("nonce").asText(), "the retry echoes the scripted nonce"),
                    () -> assertEquals(400, callback.status(),
                            "the stub refuses the retried grant with its default answer, so no login completes"));
        }

        @Test
        @DisplayName("Should set no origin and no cleartext posture when the key is absent")
        void shouldSetNothingWithoutTheKey() {
            OidcConfig oidc = serverModeOidc();
            BffRuntimeProducer producer = producer(oidc);

            ClientConfiguration base = assembledBackChannel(producer, oidc);

            assertAll("an absent key means one authority for everything, over TLS",
                    () -> assertNull(base.getBackChannelOrigin()),
                    () -> assertFalse(base.isAllowInsecureHttp()),
                    () -> assertEquals(0, insecureHttpWarnings(), "nothing is widened, so nothing is reported"));
        }

        @Test
        @DisplayName("Should admit cleartext under the opt-in and report it once per runtime build")
        void shouldAdmitCleartextUnderTheOptInAndReportItOnce() {
            OidcConfig oidc = withBackChannel(serverModeOidc(), CLEARTEXT_ORIGIN, true);
            BffRuntimeProducer producer = producer(oidc);

            BffRuntime runtime = producer.bffRuntime();
            ClientConfiguration base = producer.backChannelConfiguration(oidc);

            assertAll("the opt-in widens the whole client",
                    () -> assertTrue(runtime.isActive()),
                    () -> assertEquals(CLEARTEXT_ORIGIN, base.getBackChannelOrigin()),
                    () -> assertTrue(base.isAllowInsecureHttp()),
                    () -> assertEquals(1, insecureHttpWarnings(),
                            "the widening is reported once per runtime build, not once per configuration built"));
        }

        @Test
        @DisplayName("Should admit no cleartext without the opt-in, whatever the origin")
        void shouldAdmitNoCleartextWithoutTheOptIn() {
            OidcConfig oidc = withBackChannel(serverModeOidc(), HTTPS_ORIGIN, null);
            BffRuntimeProducer producer = producer(oidc);

            producer.bffRuntime();
            ClientConfiguration base = producer.backChannelConfiguration(oidc);

            assertAll("the key alone sets the origin and never the cleartext posture",
                    () -> assertEquals(HTTPS_ORIGIN, base.getBackChannelOrigin()),
                    () -> assertFalse(base.isAllowInsecureHttp()),
                    () -> assertEquals(0, insecureHttpWarnings()));
        }

        /** A server-mode configuration on {@link #PUBLIC_ISSUER} whose back channel is {@code origin}. */
        private static OidcConfig publicIssuerOidc(@Nullable String origin) {
            return OidcConfig.builder()
                    .issuer(PUBLIC_ISSUER)
                    .allowedEgressHosts(List.of(LoopbackHost.ADDRESS))
                    .clientId("gateway-client")
                    .scopes(List.of("openid"))
                    .redirectUri(REDIRECT_URI)
                    .session(OidcConfig.Session.builder().mode("server").ttlSeconds(3600).build())
                    .login(OidcConfig.Login.builder().path("/auth/login").build())
                    .backChannelOrigin(origin)
                    .build();
        }

        private static OidcConfig withBackChannel(OidcConfig base, @Nullable String origin,
                @Nullable Boolean allowInsecureHttp) {
            return new OidcConfig(base.issuer(), base.clientId(), base.clientSecret(), base.scopes(),
                    base.redirectUri(), base.logout(), base.session(), base.stepUp(), base.userInfo(), base.login(),
                    base.clientAuthentication(), base.senderConstraint(), origin, allowInsecureHttp,
                    base.allowedEgressHosts());
        }

        /** A producer whose back channel trusts the stub's root through the named profile alone. */
        private BffRuntimeProducer stubProducer(OidcConfig oidc, RouteTable routeTable) {
            return producer(oidc, new EgressTlsConfig(true, true, null, true, PROFILE),
                    TestTlsConfigurationRegistry.withAnchor(PROFILE, stub.rootCertificate()), routeTable);
        }

        private static int insecureHttpWarnings() {
            return TestLoggerFactory.getTestHandler().resolveLogMessagesContaining(TestLogLevel.WARN,
                    ConfigLogMessages.WARN.OIDC_BACK_CHANNEL_INSECURE_HTTP.resolveIdentifierString()).size();
        }
    }

    @Nested
    @DisplayName("Gateway-origin derivation (default-port normalization)")
    class OriginDerivation {

        @Test
        @DisplayName("Should drop the default https port 443 so the origin matches a browser Origin header")
        void shouldNormalizeHttpsDefaultPort() {
            assertEquals("https://gw.example.com",
                    BffRuntimeProducer.originOf("https://gw.example.com:443/auth/callback"));
        }

        @Test
        @DisplayName("Should drop the default http port 80 so the origin matches a browser Origin header")
        void shouldNormalizeHttpDefaultPort() {
            assertEquals("http://gw.example.com",
                    BffRuntimeProducer.originOf("http://gw.example.com:80/auth/callback"));
        }

        @Test
        @DisplayName("Should preserve a non-default explicit port and a portless URL")
        void shouldPreserveNonDefaultPort() {
            assertEquals("https://gw.example.com:8443",
                    BffRuntimeProducer.originOf("https://gw.example.com:8443/auth/callback"));
            assertEquals("https://gw.example.com",
                    BffRuntimeProducer.originOf("https://gw.example.com/auth/callback"));
            assertEquals("http://gw.example.com:8080",
                    BffRuntimeProducer.originOf("http://gw.example.com:8080/auth/callback"));
        }

        @Test
        @DisplayName("Should reject a redirect_uri that is not an absolute URI")
        void shouldRejectRelativeRedirectUri() {
            assertThrows(IllegalStateException.class, () -> BffRuntimeProducer.originOf("/auth/callback"));
        }
    }

    /**
     * The quota key the produced runtime counts a pending record under follows the global
     * {@code forwarded.trusted_proxies}: a trusted forwarder's request is keyed on the client it forwards,
     * any other peer on its own address, and the same request through a producer that trusts no forwarder
     * is keyed on the forwarder itself — the matched control that ties the first answer to the key.
     */
    @Nested
    @DisplayName("Pending quota keys honour forwarded.trusted_proxies")
    class PendingQuotaKeyWiring {

        private static final String FORWARDER = "192.0.2.10";
        private static final String FORWARDED_CLIENT = "203.0.113.7";
        private static final String DIRECT_PEER = "198.51.100.23";

        private BffRuntime runtimeTrusting(List<String> trustedProxies) {
            GatewayConfig gatewayConfig = GatewayConfig.builder().version(1).oidc(serverModeOidc())
                    .forwarded(ForwardedConfig.builder().trustedProxies(trustedProxies).build()).build();
            return new BffRuntimeProducer(gatewayConfig, new RouteTable(List.of()),
                    new SingletonInstance<>(TOKEN_VALIDATOR),
                    new JwksTrustProfileResolver(TestTlsConfigurationRegistry.empty()), REVOCATION_EXECUTOR,
                    new GatewayJson(new ObjectMapper()), new RecordingTimers().vertx(), unreadMetrics()).bffRuntime();
        }

        private static PipelineRequest request(String peer) {
            return PipelineRequest.builder().method(HttpMethod.GET).requestPath("/auth/login").peerAddress(peer)
                    .headers(Map.of("X-Forwarded-For", List.of(FORWARDED_CLIENT))).build();
        }

        @Test
        @DisplayName("Should key a trusted forwarder's request on its client and any other peer on its address")
        void shouldHonourTrustedProxies() {
            BffRuntime trusting = runtimeTrusting(List.of(FORWARDER + "/32"));
            BffRuntime untrusting = runtimeTrusting(List.of());

            assertAll("the producer builds the quota-key derivation from forwarded.trusted_proxies",
                    () -> assertEquals(FORWARDED_CLIENT, trusting.pendingQuotaKey(request(FORWARDER)),
                            "a trusted forwarder's request is counted under the client it forwards"),
                    () -> assertEquals(DIRECT_PEER, trusting.pendingQuotaKey(request(DIRECT_PEER)),
                            "an untrusted peer's forwarding header is never read"),
                    () -> assertEquals(FORWARDER, untrusting.pendingQuotaKey(request(FORWARDER)),
                            "control: without the trust the same request is counted under the forwarder"));
        }

        @Test
        @DisplayName("Should hand the session stage the same derivation the runtime exposes")
        void shouldShareOneDerivation() {
            BffRuntime runtime = runtimeTrusting(List.of(FORWARDER + "/32"));

            List<PendingQuotaKeys> derivations = reachableInstancesOf(runtime, PendingQuotaKeys.class);

            assertEquals(1, derivations.size(),
                    "one quota-key derivation serves the reserved paths and the session stage alike");
        }

        /**
         * The shared trust: the producer's quota-key derivation must judge every forwarding header under
         * the trusted-proxy set and the resolver configuration {@link ForwardedTrust} derives from the
         * configuration — the derivation the edge builds its peer gate and resolver from as well. The
         * reference is the trust rule applied by hand to {@link ForwardedTrust#of}'s gate and resolver,
         * not the forward stage itself: this test never runs {@code ForwardPolicyStage}, and no request
         * carries a relayed peer address, so it proves the two callers share one trust and claims nothing
         * about the {@code X-Forwarded-For} the forward stage regenerates. The cases cover a single trusted
         * hop, a chain whose second hop is trusted only through the configured set, a chain whose second
         * hop is not trusted, and an untrusted peer — each a request on which a derivation built from a
         * different trusted set would name a different client.
         */
        @Test
        @DisplayName("Should judge forwarding headers under the trust ForwardedTrust derives for the edge")
        void shouldShareTheEdgeForwardedTrust() {
            String secondHop = "192.0.2.11";
            String untrustedHop = "192.0.2.12";
            GatewayConfig gatewayConfig = GatewayConfig.builder().version(1).oidc(serverModeOidc())
                    .forwarded(ForwardedConfig.builder()
                            .trustedProxies(List.of(FORWARDER + "/32", secondHop + "/32")).build())
                    .build();
            BffRuntime runtime = new BffRuntimeProducer(gatewayConfig, new RouteTable(List.of()),
                    new SingletonInstance<>(TOKEN_VALIDATOR),
                    new JwksTrustProfileResolver(TestTlsConfigurationRegistry.empty()), REVOCATION_EXECUTOR,
                    new GatewayJson(new ObjectMapper()), new RecordingTimers().vertx(), unreadMetrics()).bffRuntime();
            ForwardedTrust edgeTrust = ForwardedTrust.of(gatewayConfig);
            List<PipelineRequest> requests = List.of(
                    request(FORWARDER, FORWARDED_CLIENT),
                    request(FORWARDER, FORWARDED_CLIENT + ", " + secondHop),
                    request(FORWARDER, FORWARDED_CLIENT + ", " + untrustedHop),
                    request(DIRECT_PEER, FORWARDED_CLIENT));

            List<String> produced = requests.stream().map(runtime::pendingQuotaKey).toList();
            List<String> underEdgeTrust = requests.stream()
                    .map(request -> clientUnder(edgeTrust, request)).toList();

            assertAll("the producer judges every forwarding header under the edge's trust",
                    () -> assertEquals(underEdgeTrust, produced,
                            "one client per request under the shared trusted-proxy set and resolver"),
                    () -> assertEquals(List.of(FORWARDED_CLIENT, FORWARDED_CLIENT, untrustedHop, DIRECT_PEER),
                            produced, "precondition: the cases name four different outcomes of the trust"));
        }

        /**
         * The client {@code request} resolves to under {@code trust}'s peer gate and resolver, judged
         * against the request's TCP peer and canonicalized.
         */
        private static String clientUnder(ForwardedTrust trust, PipelineRequest request) {
            if (!trust.peerGate().isTrustedPeer(request.peerAddress())) {
                return SourceKeyResolver.canonicalSource(request.peerAddress());
            }
            return trust.resolver(new SecurityEventCounter()).resolve(request::headerValues).clientIp()
                    .map(SourceKeyResolver::canonicalSource)
                    .orElse(SourceKey.UNKNOWN_SOURCE);
        }

        private static PipelineRequest request(String peer, String forwardedFor) {
            return PipelineRequest.builder().method(HttpMethod.GET).requestPath("/auth/login").peerAddress(peer)
                    .headers(Map.of("X-Forwarded-For", List.of(forwardedFor))).build();
        }

        @Test
        @DisplayName("Should refuse a quota key from an inert runtime")
        void inertRuntimeDerivesNoQuotaKey() {
            BffRuntime inert = producer(null).bffRuntime();
            PipelineRequest request = request(DIRECT_PEER);

            assertFalse(inert.isActive(), "precondition: a gateway without oidc builds no runtime");
            assertThrows(IllegalStateException.class, () -> inert.pendingQuotaKey(request));
        }
    }

    private BffRuntimeProducer producer(@Nullable OidcConfig oidc) {
        return producer(oidc, null, TestTlsConfigurationRegistry.empty());
    }

    private BffRuntimeProducer producer(@Nullable OidcConfig oidc, @Nullable EgressTlsConfig egressTls,
            TestTlsConfigurationRegistry registry) {
        return producer(oidc, egressTls, registry, new RouteTable(List.of()));
    }

    private BffRuntimeProducer producer(@Nullable OidcConfig oidc, @Nullable EgressTlsConfig egressTls,
            TestTlsConfigurationRegistry registry, RouteTable routeTable) {
        return producer(oidc, egressTls, registry, routeTable, new RecordingTimers());
    }

    /** A producer whose periodic timers are recorded by {@code timers} instead of being scheduled. */
    private BffRuntimeProducer producer(@Nullable OidcConfig oidc, @Nullable EgressTlsConfig egressTls,
            TestTlsConfigurationRegistry registry, RouteTable routeTable, RecordingTimers timers) {
        GatewayConfig gatewayConfig = GatewayConfig.builder().version(1).oidc(oidc).egressTls(egressTls).build();
        return producer(gatewayConfig, registry, routeTable, timers);
    }

    /** A producer over {@code gatewayConfig} as given, for a test that sets a key outside the OIDC block. */
    private BffRuntimeProducer producer(GatewayConfig gatewayConfig, TestTlsConfigurationRegistry registry,
            RouteTable routeTable, RecordingTimers timers) {
        return new BffRuntimeProducer(gatewayConfig, routeTable, new SingletonInstance<>(TOKEN_VALIDATOR),
                new JwksTrustProfileResolver(registry),
                REVOCATION_EXECUTOR, new GatewayJson(new ObjectMapper()), timers.vertx(), unreadMetrics());
    }

    /** A metrics adapter over a registry of its own, for a producer whose test reads no meter. */
    private static SheriffMetrics unreadMetrics() {
        return new SheriffMetrics(new SimpleMeterRegistry());
    }

    /**
     * The pending-authorization store the producer builds counts each eviction of a source's own oldest
     * record on {@value SheriffMetrics#SESSION_EVENTS_TOTAL} (ADR-0085). The store is reached through the
     * object graph and filled past one source's share directly, so the assertion is on the producer's
     * binding alone: with the store's counter bound to anything but the injected metrics adapter, the
     * series stays absent.
     */
    @Nested
    @DisplayName("Pending-store own-oldest evictions are counted on the session-events meter")
    class PendingStoreEvictionMetric {

        @Test
        @DisplayName("Should count each own-oldest eviction under sheriff_session_events_total{event}")
        void shouldCountOwnOldestEvictionsOnSessionEvents() {
            SimpleMeterRegistry meters = new SimpleMeterRegistry();
            GatewayConfig gatewayConfig = GatewayConfig.builder().version(1).oidc(serverModeOidc()).build();
            BffRuntime runtime = new BffRuntimeProducer(gatewayConfig, new RouteTable(List.of()),
                    new SingletonInstance<>(TOKEN_VALIDATOR),
                    new JwksTrustProfileResolver(TestTlsConfigurationRegistry.empty()), REVOCATION_EXECUTOR,
                    new GatewayJson(new ObjectMapper()), new RecordingTimers().vertx(), new SheriffMetrics(meters))
                    .bffRuntime();
            InMemoryPendingAuthorizationStore store = single(
                    reachableInstancesOf(runtime, InMemoryPendingAuthorizationStore.class), "pending store");
            Instant now = Instant.parse("2026-07-25T10:00:00Z");
            int overShare = 2;

            for (int i = 0; i < InMemoryPendingAuthorizationStore.MAX_PENDING_PER_SOURCE + overShare; i++) {
                store.store(PendingAuthorizationRecord.create(FlowContext.create(REDIRECT_URI), "/app",
                        List.of("openid"), QUOTA_KEY, now), now);
            }

            var evicted = meters.find(SheriffMetrics.SESSION_EVENTS_TOTAL)
                    .tags("event", EventType.PENDING_AUTHORIZATION_OWN_OLDEST_EVICTED.name()).counter();
            assertNotNull(evicted, "the producer binds the store's event counter to the session-events meter");
            assertEquals(overShare, evicted.count(), 0.0, "one count per own-oldest eviction");
        }
    }

    /**
     * Stands in for the Quarkus-managed Vert.x instance the producer registers its periodic session
     * sweep on. It records every periodic timer and every cancellation and schedules nothing, so a test
     * fires the timer itself instead of waiting for the sweep interval. Every other Vert.x operation is
     * unreachable from the producer and says so.
     */
    private static final class RecordingTimers implements InvocationHandler {

        /** One periodic timer the producer registered. */
        record Periodic(long id, long delayMillis, Handler<?> handler) {
        }

        private final List<Periodic> registered = new CopyOnWriteArrayList<>();
        private final List<Long> cancelled = new CopyOnWriteArrayList<>();
        private final AtomicLong timerIds = new AtomicLong(100);
        private final Vertx vertx = (Vertx) Proxy.newProxyInstance(Vertx.class.getClassLoader(),
                new Class<?>[]{Vertx.class}, this);

        Vertx vertx() {
            return vertx;
        }

        List<Periodic> registered() {
            return registered;
        }

        List<Long> cancelled() {
            return cancelled;
        }

        /** Fires the one registered periodic timer once, on the calling thread, as an event loop would. */
        void fireOnce() {
            assertEquals(1, registered.size(), "exactly one periodic timer must be registered to fire it");
            Periodic periodic = registered.getFirst();
            try {
                Handler.class.getMethod("handle", Object.class).invoke(periodic.handler(), periodic.id());
            } catch (ReflectiveOperationException e) {
                throw new AssertionError("the periodic timer handler could not be fired", e);
            }
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if ("setPeriodic".equals(method.getName())) {
                long id = timerIds.incrementAndGet();
                registered.add(new Periodic(id, (Long) args[args.length - 2], (Handler<?>) args[args.length - 1]));
                return id;
            }
            if ("cancelTimer".equals(method.getName())) {
                cancelled.add((Long) args[0]);
                return Boolean.TRUE;
            }
            throw new UnsupportedOperationException(
                    "the producer must not use Vertx#" + method.getName() + " — only the periodic sweep timer");
        }
    }

    /**
     * The session lifetime the producer wires: the resolved idle timeout reaches the binding of either
     * mode, a server-mode runtime sweeps its store on a periodic timer that is cancelled at shutdown, and
     * the activity-cookie codec exists in cookie mode only.
     */
    @Nested
    @DisplayName("Session lifetime wiring — idle timeout, periodic sweep, activity cookie")
    class SessionLifetimeWiring {

        private static final Instant LOGIN = Instant.parse("2026-07-25T10:00:00Z");

        private final RecordingTimers timers = new RecordingTimers();

        private BffRuntimeProducer producerFor(@Nullable OidcConfig oidc) {
            return producer(oidc, null, TestTlsConfigurationRegistry.empty(), new RouteTable(List.of()), timers);
        }

        private static OidcConfig oidc(String mode, int ttlSeconds, @Nullable Integer idleTimeoutSeconds) {
            byte[] key = new byte[32];
            // Not a repeated byte: the key file refuses a placeholder key.
            for (int index = 0; index < key.length; index++) {
                key[index] = (byte) (0x11 + index * index);
            }
            OidcConfig.Session session = OidcConfig.Session.builder()
                    .mode(mode)
                    .ttlSeconds(ttlSeconds)
                    .idleTimeoutSeconds(idleTimeoutSeconds)
                    .keyFile("cookie".equals(mode) ? sealingKeyFile(Base64.getEncoder().encodeToString(key)) : null)
                    .build();
            return OidcConfig.builder()
                    .issuer(ISSUER)
                    .clientId("gateway-client")
                    .clientSecret("secret")
                    .scopes(List.of("openid"))
                    .redirectUri(REDIRECT_URI)
                    .session(session)
                    .build();
        }

        private static SessionRecord sessionExpiringAt(Instant expiresAt) {
            return SessionRecord.builder()
                    .sessionId(SessionRecord.newSessionId())
                    .accessToken(token())
                    .idToken(token())
                    .sub(SUBJECT)
                    .expiresAt(expiresAt)
                    .build();
        }

        /** The three ways the idle timeout is resolved: declared, omitted under a long ttl, omitted under a short one. */
        static Stream<Arguments> idleTimeouts() {
            return Stream.of(
                    Arguments.of("declared 120 s under ttl 3600 s", 3600, 120, 120),
                    Arguments.of("omitted under ttl 7200 s resolves to 1800 s", 7200, null, 1800),
                    Arguments.of("omitted under ttl 600 s resolves to the ttl", 600, null, 600));
        }

        @ParameterizedTest(name = "server mode: {0}")
        @MethodSource("idleTimeouts")
        @DisplayName("Should hand the resolved idle timeout to the store behind the server-mode binding")
        void shouldHandIdleTimeoutToTheServerModeStore(String label, int ttlSeconds, @Nullable Integer declared,
                int expectedIdleSeconds) {
            BffRuntime runtime = producerFor(oidc("server", ttlSeconds, declared)).bffRuntime();
            InMemorySessionStore store = single(reachableInstancesOf(runtime, InMemorySessionStore.class),
                    "session store");
            // The absolute expiry lies far beyond every idle deadline here, so only the idle timeout decides.
            store.create(sessionExpiringAt(LOGIN.plus(Duration.ofDays(1))), "cookie-handle", LOGIN);
            Instant idleDeadline = LOGIN.plusSeconds(expectedIdleSeconds);

            assertAll(label,
                    () -> assertTrue(store.resolve("cookie-handle", idleDeadline.minusSeconds(1)).isPresent(),
                            "the session is live up to the resolved idle deadline"),
                    () -> assertTrue(store.resolve("cookie-handle", idleDeadline).isEmpty(),
                            "and gone at it"));
        }

        @ParameterizedTest(name = "cookie mode: {0}")
        @MethodSource("idleTimeouts")
        @DisplayName("Should hand the resolved idle timeout to the cookie-mode binding")
        void shouldHandIdleTimeoutToTheCookieModeBinding(String label, int ttlSeconds, @Nullable Integer declared,
                int expectedIdleSeconds) {
            BffRuntime runtime = producerFor(oidc("cookie", ttlSeconds, declared)).bffRuntime();
            CookieSessionBinding binding = single(reachableInstancesOf(runtime, CookieSessionBinding.class),
                    "cookie-mode binding");
            String setCookie = binding.bind(sessionExpiringAt(LOGIN.plusSeconds(ttlSeconds)), LOGIN)
                    .setCookieHeaders().getFirst();
            String cookie = setCookie.substring(0, setCookie.indexOf(';'));
            Instant idleDeadline = LOGIN.plusSeconds(expectedIdleSeconds);

            assertAll(label,
                    () -> assertTrue(binding.resolve(cookie, idleDeadline.minusSeconds(1)).isPresent(),
                            "the session is live up to the resolved idle deadline"),
                    () -> assertTrue(binding.resolve(cookie, idleDeadline).isEmpty(), "and gone at it"));
        }

        @Test
        @DisplayName("Should register one periodic sweep timer at the sweep interval in server mode")
        void shouldRegisterTheSweepTimerInServerMode() {
            producerFor(oidc("server", 3600, null)).bffRuntime();

            assertEquals(1, timers.registered().size(), "a server-mode runtime sweeps its store periodically");
            assertEquals(BffRuntimeProducer.SESSION_SWEEP_INTERVAL.toMillis(),
                    timers.registered().getFirst().delayMillis(), "at the fixed sweep interval");
            assertEquals(60_000L, BffRuntimeProducer.SESSION_SWEEP_INTERVAL.toMillis(),
                    "an expired session leaves memory within 60 s");
            assertTrue(timers.cancelled().isEmpty(), "and the timer stays registered while the gateway runs");
        }

        @Test
        @DisplayName("Should register no sweep timer in cookie mode and on a bearer-only gateway")
        void shouldRegisterNoSweepTimerOutsideServerMode() {
            BffRuntime cookieMode = producerFor(oidc("cookie", 3600, null)).bffRuntime();
            BffRuntime bearerOnly = producerFor(null).bffRuntime();

            assertTrue(cookieMode.isActive(), "precondition: the cookie-mode runtime was assembled");
            assertFalse(bearerOnly.isActive(), "precondition: a gateway without oidc builds no runtime");
            assertTrue(timers.registered().isEmpty(), "neither holds a session to sweep");
        }

        @Test
        @DisplayName("Should cancel the sweep timer at shutdown, once")
        void shouldCancelTheSweepTimerAtShutdown() {
            BffRuntimeProducer serverMode = producerFor(oidc("server", 3600, null));
            serverMode.bffRuntime();
            long timerId = timers.registered().getFirst().id();

            serverMode.cancelSessionSweep();
            serverMode.cancelSessionSweep();

            assertEquals(List.of(timerId), timers.cancelled(),
                    "the registered timer is cancelled, and a second shutdown call cancels nothing more");
        }

        @Test
        @DisplayName("Should cancel nothing at shutdown when no sweep timer was registered")
        void shouldCancelNothingWithoutASweepTimer() {
            BffRuntimeProducer cookieMode = producerFor(oidc("cookie", 3600, null));
            cookieMode.bffRuntime();

            cookieMode.cancelSessionSweep();

            assertTrue(timers.cancelled().isEmpty());
        }

        /**
         * The session is never looked up: it is created already expired and only the timer is fired. The
         * sweep runs on the executor the producer was given, off the thread that fired the timer, so the
         * removal is awaited as a condition.
         */
        @Test
        @DisplayName("Should remove an expired session through the periodic task alone, without any lookup")
        void shouldSweepAnExpiredSessionWithoutALookup() throws Exception {
            BffRuntime runtime = producerFor(oidc("server", 3600, null)).bffRuntime();
            InMemorySessionStore store = single(reachableInstancesOf(runtime, InMemorySessionStore.class),
                    "session store");
            Instant wallClock = Instant.now();
            store.create(sessionExpiringAt(wallClock.minusSeconds(1)), "expired-handle", wallClock.minusSeconds(120));
            store.create(sessionExpiringAt(wallClock.plus(Duration.ofHours(1))), "live-handle", wallClock);
            assertEquals(2, store.size(), "precondition: the expired session still occupies memory");

            timers.fireOnce();

            Awaits.until(() -> store.size() == 1, "the periodic sweep to remove the expired session",
                    Awaits.TEARDOWN_CEILING_SECONDS);
            assertEquals(1, store.size(), "the sweep removed the expired session and nothing else");
            assertTrue(store.resolve("live-handle", wallClock).isPresent(), "the live session is untouched");
        }

        @Test
        @DisplayName("Should wire the activity-cookie codec in cookie mode only")
        void shouldWireTheActivityCodecInCookieModeOnly() {
            BffRuntime cookieMode = producerFor(oidc("cookie", 3600, null)).bffRuntime();
            BffRuntime serverMode = producerFor(oidc("server", 3600, null)).bffRuntime();

            List<SessionActivityCookieCodec> inCookieMode =
                    reachableInstancesOf(cookieMode, SessionActivityCookieCodec.class);
            List<SessionActivityCookieCodec> inServerMode =
                    reachableInstancesOf(serverMode, SessionActivityCookieCodec.class);

            assertAll(
                    () -> assertEquals(1, inCookieMode.size(), "cookie mode keeps the last access in a cookie"),
                    () -> assertTrue(inCookieMode.getFirst().cookieName().endsWith("-activity"),
                            inCookieMode.getFirst().cookieName()),
                    () -> assertTrue(inServerMode.isEmpty(), "server mode keeps the last access in its store"),
                    () -> assertEquals(1, reachableInstancesOf(serverMode, InMemorySessionStore.class).size(),
                            "control: the walk does see the server-mode runtime's store, so the absence above "
                                    + "is the wiring's and not the walk's"));
        }
    }

    /**
     * The check whether a session already satisfies an RFC 9470 challenge: its {@code acr} against the
     * demanded {@code acr_values}, its {@code auth_time} against the demanded {@code max_age}. The table
     * drives the check directly; the wiring cases drive the assembled runtime, so they fail if the producer
     * binds the step-up coordinator or the upstream-signalled leg to anything but this check.
     */
    @Nested
    @DisplayName("Session satisfaction of an RFC 9470 challenge — acr and max_age")
    class SessionSatisfaction {

        private static final Instant NOW = Instant.parse("2026-07-25T10:00:00Z");
        private static final String GOLD = "urn:example:gold";
        private static final String SILVER = "urn:example:silver";
        private static final int MAX_AGE = 300;
        private static final String STEP_UP_PATH = "/auth/step-up";

        /**
         * The rows: label, demanded {@code acr_values} and {@code max_age} (absent when {@code null}), the
         * session's {@code acr}, how many seconds before {@code NOW} it authenticated (no {@code auth_time}
         * when {@code null}), and whether the session satisfies the challenge.
         */
        static Stream<Arguments> challenges() {
            return Stream.of(
                    Arguments.of("acr is the one demanded value", GOLD, null, GOLD, null, true),
                    Arguments.of("acr is one of several demanded values", SILVER + " " + GOLD, null, GOLD, null, true),
                    Arguments.of("acr is none of the demanded values", GOLD, null, SILVER, null, false),
                    Arguments.of("acr is only a substring of a demanded value", GOLD, null, "gold", null, false),
                    Arguments.of("a session without acr meets no demanded value", GOLD, null, null, null, false),
                    Arguments.of("neither acr_values nor max_age is demanded", null, null, null, null, true),
                    Arguments.of("max_age met", null, MAX_AGE, null, 120, true),
                    Arguments.of("max_age met exactly at its boundary", null, MAX_AGE, null, MAX_AGE, true),
                    Arguments.of("max_age exceeded by one second", null, MAX_AGE, null, MAX_AGE + 1, false),
                    Arguments.of("a session without auth_time meets no demanded max_age", null, MAX_AGE, GOLD, null,
                            false),
                    Arguments.of("acr met but max_age exceeded", GOLD, MAX_AGE, GOLD, MAX_AGE + 1, false),
                    Arguments.of("max_age met but acr not", GOLD, MAX_AGE, SILVER, 60, false),
                    Arguments.of("acr and max_age both met", GOLD, MAX_AGE, GOLD, 60, true));
        }

        @ParameterizedTest(name = "{0}: satisfied={5}")
        @MethodSource("challenges")
        @DisplayName("Should judge the session's acr and auth_time against the challenge")
        void shouldJudgeTheSessionAgainstTheChallenge(String label, @Nullable String acrValues,
                @Nullable Integer maxAge, @Nullable String sessionAcr, @Nullable Integer authenticatedSecondsAgo,
                boolean satisfied) {
            SessionRecord session = session(sessionAcr,
                    authenticatedSecondsAgo == null ? null : NOW.minusSeconds(authenticatedSecondsAgo),
                    NOW.plus(Duration.ofHours(1)));

            Optional<SessionRecord> verdict = BffRuntimeProducer.sessionSatisfiesChallenge(session,
                    new StepUpChallenge(acrValues, maxAge), NOW);

            if (satisfied) {
                assertSame(session, verdict.orElseThrow(() -> new AssertionError(label + ": expected satisfied")),
                        label + ": the satisfying session itself is reported");
            } else {
                assertTrue(verdict.isEmpty(), label + ": a browser re-drive is owed");
            }
        }

        @Test
        @DisplayName("Should bind the step-up coordinator to the check: a satisfied challenge stores and sets nothing")
        void shouldBindTheCoordinatorToTheCheck() {
            BffRuntime runtime = producer(serverModeOidc()).bffRuntime();
            InMemoryPendingAuthorizationStore pendingStore = single(
                    reachableInstancesOf(runtime, InMemoryPendingAuthorizationStore.class), "pending store");
            SessionRecord session = session(GOLD, NOW.minusSeconds(60), NOW.plus(Duration.ofHours(1)));

            StepUpCoordinator.StepUpOutcome outcome = runtime.stepUpCoordinator().coordinate(session,
                    new StepUpChallenge(GOLD, MAX_AGE), null, QUOTA_KEY, NOW);

            assertAll("no browser re-drive is owed for a session that already satisfies the challenge",
                    () -> assertTrue(outcome.isSatisfied(), "the runtime's coordinator judges the session itself"),
                    () -> assertSame(session, outcome.session()),
                    () -> assertNull(outcome.location(), "no identity-provider redirect"),
                    () -> assertEquals(List.of(), outcome.setCookieHeaders(), "no binding cookie"),
                    () -> assertEquals(0, pendingStore.size(), "no pending record"));
        }

        /**
         * The upstream-signalled leg of the assembled runtime answers a challenge the relayed session satisfies
         * with the terminal {@code 403} that names no {@code step_up_url}; the matched control, a session that
         * does not satisfy it, gets the browser leg whose {@code step_up_url} names the demanded context.
         */
        @Test
        @DisplayName("Should wire the check into the upstream-signalled leg: satisfied is the terminal 403")
        void shouldWireTheCheckIntoTheUpstreamSignalledLeg() {
            BffRuntime runtime = producer(serverModeOidcWithStepUp()).bffRuntime();
            ServerSessionBinding binding = single(reachableInstancesOf(runtime, ServerSessionBinding.class),
                    "session binding");
            UpstreamStepUp upstreamStepUp = single(reachableInstancesOf(runtime, UpstreamStepUp.class),
                    "upstream-signalled step-up leg");
            Route route = ConfigFixtures.route("orders", "/orders")
                    .upstream(new ResolvedUpstream("https", "orders.example", 443, "")).build();
            UpstreamChallenge challenge = new UpstreamChallenge.InsufficientUserAuthentication(
                    new StepUpChallenge(GOLD, MAX_AGE));
            Instant wallClock = Instant.now();
            SessionRecord satisfying = session(GOLD, wallClock.minusSeconds(60), wallClock.plus(Duration.ofHours(1)));
            SessionRecord shortOfAcr = session(SILVER, wallClock.minusSeconds(60), wallClock.plus(Duration.ofHours(1)));

            UpstreamDecision.Answer terminal = assertInstanceOf(UpstreamDecision.Answer.class, upstreamStepUp.decide(
                    route, challenge, cookieOf(binding, satisfying, wallClock), satisfying.accessToken(), true));
            UpstreamDecision.Answer browserLeg = assertInstanceOf(UpstreamDecision.Answer.class, upstreamStepUp.decide(
                    route, challenge, cookieOf(binding, shortOfAcr, wallClock), shortOfAcr.accessToken(), true));

            assertAll("the satisfied session gets the terminal answer, the other one the browser leg",
                    () -> assertEquals(EventType.UPSTREAM_STEP_UP_REQUIRED, terminal.problem().getEventType()),
                    () -> assertTrue(terminal.problem().getProblemExtensions().isEmpty(),
                            "no step_up_url: a step-up cannot improve on a session that already satisfies the challenge"),
                    () -> assertEquals(List.of(), terminal.setCookieHeaders(), "no Set-Cookie line"),
                    () -> assertEquals(EventType.UPSTREAM_STEP_UP_REQUIRED, browserLeg.problem().getEventType()),
                    () -> assertEquals(STEP_UP_PATH + "?acr_values=urn%3Aexample%3Agold&max_age=" + MAX_AGE,
                            browserLeg.problem().getProblemExtensions().get(UpstreamStepUp.STEP_UP_URL_MEMBER),
                            "control: a session short of the demanded acr is sent to the step-up endpoint"));
        }

        private static SessionRecord session(@Nullable String acr, @Nullable Instant authTime, Instant expiresAt) {
            return SessionRecord.builder()
                    .sessionId(SessionRecord.newSessionId())
                    .accessToken(token())
                    .idToken(token())
                    .sub(SUBJECT)
                    .expiresAt(expiresAt)
                    .acr(acr)
                    .authTime(authTime)
                    .build();
        }

        /** Binds {@code session} and returns the request {@code Cookie} header value that resolves it. */
        private static String cookieOf(ServerSessionBinding binding, SessionRecord session, Instant now) {
            String setCookie = binding.bind(session, now).setCookieHeaders().getFirst();
            return setCookie.substring(0, setCookie.indexOf(';'));
        }

        private static OidcConfig serverModeOidcWithStepUp() {
            return OidcConfig.builder()
                    .issuer(ISSUER)
                    .clientId("gateway-client")
                    .clientSecret("secret")
                    .scopes(List.of("openid"))
                    .redirectUri(REDIRECT_URI)
                    .session(OidcConfig.Session.builder().mode("server").ttlSeconds(3600).build())
                    .stepUp(OidcConfig.StepUp.builder().path(STEP_UP_PATH).build())
                    .build();
        }
    }

    /**
     * CWE-117: every configured free-form value a boot record or a {@code CONFIG_INVALID} refusal of the
     * producer echoes reaches it escaped. Each case plants a control or format character in exactly one
     * value — the {@code egress_tls.oidc_tls_profile} name, the {@code on_failure} spelling, the
     * {@code redirect_uri} — and asserts the six-character escape and the absence of the raw character.
     */
    @Nested
    @EnableTestLogger
    @DisplayName("Escaped echoes — a configured value cannot forge a boot log line")
    class EscapedEchoes {

        private static final String FORGED_PROFILE = "pinned\nApiSheriff-200 forged";
        private static final String ESCAPED_PROFILE = "pinned\\u000AApiSheriff-200 forged";

        private BffRuntimeProducer producerWith(EgressTlsConfig egressTls, Vertx vertx) {
            GatewayConfig gateway = GatewayConfig.builder()
                    .version(1)
                    .oidc(serverModeOidc())
                    .egressTls(egressTls)
                    .build();
            return new BffRuntimeProducer(gateway, new RouteTable(List.of()), new SingletonInstance<>(TOKEN_VALIDATOR),
                    new JwksTrustProfileResolver(TestTlsConfigurationRegistry.empty()), REVOCATION_EXECUTOR,
                    new GatewayJson(new ObjectMapper()), vertx, new SheriffMetrics(new SimpleMeterRegistry()));
        }

        @Test
        @DisplayName("ApiSheriff-126 names an oidc_tls_profile carrying a line feed escaped")
        void escapesTheProfileNameOfTheTrustProfileWarning() {
            Vertx vertx = Vertx.vertx();
            try {
                BffRuntimeProducer producer = producerWith(new EgressTlsConfig(true, true, null, true, FORGED_PROFILE),
                        vertx);

                producer.reportBackChannelPosture(serverModeOidc());

                String identifier = ConfigLogMessages.WARN.OIDC_TRUST_PROFILE_IN_EFFECT.resolveIdentifierString();
                List<String> warnings = TestLoggerFactory.getTestHandler().resolveLogMessages(TestLogLevel.WARN)
                        .stream().map(LogRecord::getMessage)
                        .filter(message -> message != null && message.startsWith(identifier))
                        .toList();
                assertAll("the escaped ApiSheriff-126",
                        () -> assertEquals(1, warnings.size(), () -> "exactly one trust-profile WARN: " + warnings),
                        () -> assertTrue(warnings.getFirst().contains(ESCAPED_PROFILE), warnings.getFirst()),
                        () -> assertEquals(-1, warnings.getFirst().indexOf('\n'), "no raw line feed in the WARN"));
            } finally {
                vertx.close();
            }
        }

        @Test
        @DisplayName("the hostname / trust-profile collision refusal names the profile escaped")
        void escapesTheProfileNameOfTheCollisionRefusal() {
            Vertx vertx = Vertx.vertx();
            try {
                BffRuntimeProducer producer = producerWith(new EgressTlsConfig(true, true, null, false, FORGED_PROFILE),
                        vertx);
                OidcConfig oidc = serverModeOidc();

                GatewayException refused = assertThrows(GatewayException.class,
                        () -> producer.reportBackChannelPosture(oidc));

                assertAll("the escaped collision refusal",
                        () -> assertEquals(EventType.CONFIG_INVALID, refused.getEventType()),
                        () -> assertTrue(refused.getMessage().contains(
                                "egress_tls.oidc_tls_profile '" + ESCAPED_PROFILE + "'"), refused.getMessage()),
                        () -> assertEquals(-1, refused.getMessage().indexOf('\n'), "no raw line feed in the refusal"));
            } finally {
                vertx.close();
            }
        }

        @Test
        @DisplayName("the on_failure refusal names an unrecognised spelling carrying a line feed escaped")
        void escapesTheUnrecognisedOnFailureSpelling() {
            GatewayException refused = assertThrows(GatewayException.class,
                    () -> BffRuntimeProducer.onFailurePolicy("reject\nApiSheriff-200 forged"));

            assertAll("the escaped on_failure refusal",
                    () -> assertEquals(EventType.CONFIG_INVALID, refused.getEventType()),
                    () -> assertTrue(refused.getMessage().contains("'reject\\u000AApiSheriff-200 forged'"),
                            refused.getMessage()),
                    () -> assertEquals(-1, refused.getMessage().indexOf('\n'), "no raw line feed in the refusal"));
        }

        /**
         * A line feed cannot reach this refusal — the URI parser rejects it first — but a bidi override can:
         * {@link URI} admits a non-ASCII character that is neither an ISO control nor a space, so
         * {@code urn:} with one parses, names no host, and reaches the gateway's own refusal.
         */
        @Test
        @DisplayName("the redirect_uri refusal names a URI carrying a bidi override escaped")
        void escapesABidiOverrideInTheRedirectUriRefusal() {
            String override = String.valueOf((char) 0x202E);

            IllegalStateException refused = assertThrows(IllegalStateException.class,
                    () -> BffRuntimeProducer.originOf("urn:gate" + override + "way"));

            assertAll("the escaped redirect_uri refusal",
                    () -> assertTrue(refused.getMessage().contains("urn:gate\\u202Eway"), refused.getMessage()),
                    () -> assertFalse(refused.getMessage().contains(override), "no raw bidi override in the refusal"));
        }
    }

    /**
     * Builds the back-channel configuration exactly as {@code build} does: the posture is reported once,
     * then the one configuration every leg dials with is built.
     */
    private static ClientConfiguration assembledBackChannel(BffRuntimeProducer producer, OidcConfig oidc) {
        producer.reportBackChannelPosture(oidc);
        return producer.backChannelConfiguration(oidc);
    }

    private static OidcConfig serverModeOidc() {
        OidcConfig.Session session = OidcConfig.Session.builder()
                .mode("server")
                .ttlSeconds(3600)
                .build();
        return OidcConfig.builder()
                .issuer(ISSUER)
                .clientId("gateway-client")
                .clientSecret("secret")
                .scopes(List.of("openid"))
                .redirectUri(REDIRECT_URI)
                .session(session)
                .userInfo(OidcConfig.UserInfo.builder()
                        .path("/auth/userinfo")
                        .allowedClaims(List.of("sub", "name"))
                        .defaultView(List.of("sub"))
                        .build())
                .login(OidcConfig.Login.builder().path("/auth/login").build())
                .build();
    }

    /**
     * Writes {@code keyFileContent} to a fresh sealing-key file followed by a newline, as
     * {@code openssl rand -base64 32} writes one, and returns its path.
     */
    private static String sealingKeyFile(String keyFileContent) {
        Path keyFile = sealingKeyDirectory.resolve("session-" + SEALING_KEY_FILES.incrementAndGet() + ".key");
        try {
            Files.writeString(keyFile, keyFileContent + "\n", StandardCharsets.US_ASCII);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return keyFile.toString();
    }

    private static OidcConfig cookieModeOidc() {
        byte[] key = new byte[32];
        // Not a repeated byte: the key file refuses a placeholder key.
        for (int index = 0; index < key.length; index++) {
            key[index] = (byte) (0x11 + index * index);
        }
        return cookieModeOidcWithKey(Base64.getEncoder().encodeToString(key));
    }

    /** A cookie-mode configuration whose sealing-key file holds {@code keyFileContent}. */
    private static OidcConfig cookieModeOidcWithKey(String keyFileContent) {
        return cookieModeOidcWithKey(keyFileContent, ISSUER, "gateway-client");
    }

    /** A cookie-mode configuration for {@code issuer} and {@code clientId} over the given sealing key. */
    private static OidcConfig cookieModeOidcWithKey(String keyFileContent, String issuer, String clientId) {
        OidcConfig.Session session = OidcConfig.Session.builder()
                .mode("cookie")
                .ttlSeconds(3600)
                .keyFile(sealingKeyFile(keyFileContent))
                .build();
        return OidcConfig.builder()
                .issuer(issuer)
                .clientId(clientId)
                .clientSecret("secret")
                .scopes(List.of("openid"))
                .redirectUri(REDIRECT_URI)
                .session(session)
                .userInfo(OidcConfig.UserInfo.builder()
                        .path("/auth/userinfo")
                        .allowedClaims(List.of("sub", "name"))
                        .defaultView(List.of("sub"))
                        .build())
                .login(OidcConfig.Login.builder().path("/auth/login").build())
                .build();
    }

    /**
     * Minimal {@link Instance} test double resolving to a single supplied bean; the producer resolves
     * the validator only on the active path via {@link #get()}.
     */
    private static final class SingletonInstance<T> implements Instance<T> {

        private final T value;

        SingletonInstance(T value) {
            this.value = value;
        }

        @Override
        public T get() {
            return value;
        }

        @Override
        public Instance<T> select(Annotation... qualifiers) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <U extends T> Instance<U> select(Class<U> subtype, Annotation... qualifiers) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <U extends T> Instance<U> select(TypeLiteral<U> subtype, Annotation... qualifiers) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isUnsatisfied() {
            return false;
        }

        @Override
        public boolean isAmbiguous() {
            return false;
        }

        @Override
        public void destroy(T instance) {
            // no-op: the test double owns no lifecycle
        }

        @Override
        public Handle<T> getHandle() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Iterable<? extends Handle<T>> handles() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Iterator<T> iterator() {
            return List.of(value).iterator();
        }
    }
}
