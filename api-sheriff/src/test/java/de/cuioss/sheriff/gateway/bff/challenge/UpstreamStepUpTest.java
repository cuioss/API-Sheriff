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

import static org.junit.jupiter.api.Assertions.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import de.cuioss.sheriff.gateway.bff.runtime.SessionAuthenticationStage.RefreshResult;
import de.cuioss.sheriff.gateway.bff.runtime.SessionAuthenticationStage.ScopeRefresh;
import de.cuioss.sheriff.gateway.bff.session.InMemorySessionStore;
import de.cuioss.sheriff.gateway.bff.session.ServerSessionBinding;
import de.cuioss.sheriff.gateway.bff.session.SessionBinding;
import de.cuioss.sheriff.gateway.bff.session.SessionCookieCodec;
import de.cuioss.sheriff.gateway.bff.session.SessionRecord;
import de.cuioss.sheriff.gateway.config.model.HttpMethod;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.edge.upstream.DispatchStage;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.routing.Route;
import de.cuioss.sheriff.gateway.testsupport.ConfigFixtures;
import de.cuioss.sheriff.token.client.flow.StepUpChallengeParser;
import de.cuioss.test.generator.Generators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The per-request decision of the upstream-signalled step-up leg: refresh first and replay a bodyless
 * request exactly once, or answer with the browser leg — the {@code 403} step-up problem whose only
 * extension member is a {@code step_up_url} on the configured step-up path.
 * <p>
 * Every case runs against a real server-mode {@link SessionBinding} holding one live session, and a
 * scripted {@link ScopeRefresh} that records each call. The bodyless flag every case hands the decision is
 * derived by {@link DispatchStage.BodyFraming#of}, the classification the edge passes on, so a method row
 * here is the method row the edge applies.
 */
@EnableGeneratorController
@DisplayName("UpstreamStepUp — refresh first, replay a bodyless request once")
class UpstreamStepUpTest {

    /** The configured {@code oidc.step_up.path} every {@code step_up_url} is built on. */
    private static final String STEP_UP_PATH = "/auth/step-up";

    private final List<Set<String>> refreshCalls = new ArrayList<>();

    private SessionBinding binding;
    private Route route;
    private SessionRecord session;
    private String cookieHeader;
    private String challengedScope;
    private String refreshedToken;
    private List<String> rebindCookies;
    private RefreshResult scriptedRefresh;

    @BeforeEach
    void setUp() {
        binding = new ServerSessionBinding(new InMemorySessionStore(16, Duration.ofHours(8), Integer.MAX_VALUE,
                sessionId -> {
                }), new SessionCookieCodec(SessionCookieCodec.DEFAULT_COOKIE_NAME, Duration.ofHours(1)));
        route = ConfigFixtures.route(Generators.letterStrings(4, 8).next(), "/api")
                .upstream(new ResolvedUpstream("https", "upstream.example", 443, "")).build();
        String activeScope = Generators.letterStrings(6, 12).next();
        challengedScope = "challenged-" + Generators.letterStrings(6, 12).next();
        session = SessionRecord.builder().sessionId(SessionRecord.newSessionId())
                .accessToken(Generators.letterStrings(16, 32).next())
                .refreshToken(Generators.letterStrings(16, 32).next())
                .idToken(Generators.letterStrings(16, 32).next())
                .sub(Generators.letterStrings(8, 16).next())
                .expiresAt(Instant.now().plus(Duration.ofHours(1)))
                .activeScopes(Set.of(activeScope))
                .grantedScopes(Set.of(activeScope, challengedScope))
                .build();
        String setCookie = binding.bind(session, Instant.now()).setCookieHeaders().getFirst();
        cookieHeader = setCookie.substring(0, setCookie.indexOf(';'));
        refreshedToken = Generators.letterStrings(16, 32).next();
        rebindCookies = List.of("rebound=" + Generators.letterStrings(8, 16).next() + "; Path=/; HttpOnly");
        scriptedRefresh = mediateWith(Set.of(activeScope, challengedScope));
    }

    @Nested
    @DisplayName("refresh and replay")
    class Replays {

        @ParameterizedTest(name = "a bodyless {0} is refreshed once and replayed with the refreshed token")
        @EnumSource(value = HttpMethod.class, names = {"GET", "HEAD"})
        void shouldReplayABodylessRequestOnce(HttpMethod method) {
            UpstreamDecision decision = decideScope(bodyless(method, DispatchStage.BodyFraming.of(method, -1L,
                    violation -> {
                    })), session.accessToken());

            UpstreamDecision.Replay replay = assertInstanceOf(UpstreamDecision.Replay.class, decision,
                    "a bodyless request challenged for a granted scope is replayed");
            Set<String> requested = new TreeSet<>(session.activeScopes());
            requested.add(challengedScope);
            assertAll("one refresh for A united with the challenged scope, then one replay",
                    () -> assertEquals(refreshedToken, replay.accessToken(), "the replay carries the refreshed token"),
                    () -> assertEquals(rebindCookies, replay.setCookieHeaders(), "the re-bind's cookies are emitted"),
                    () -> assertEquals(List.of(requested), refreshCalls, "exactly one refresh, for A united with s"));
        }
    }

    @Nested
    @DisplayName("no replay — the browser leg")
    class BrowserLeg {

        /**
         * The dispatch frames only {@code GET} and {@code HEAD} without a declared length as bodyless. Every
         * other request is framed as streamed, whatever length it declares, so it cannot be sent a second
         * time framed like the first.
         */
        @ParameterizedTest(name = "{0} declaring length {1} is not replayed and gets the browser leg")
        @CsvSource({"POST, 12", "DELETE, 1", "PUT, -1", "PATCH, -1", "DELETE, -1", "OPTIONS, -1"})
        void shouldNotReplayABodyBearingRequest(HttpMethod method, long declaredLength) {
            boolean bodyless = DispatchStage.BodyFraming.of(method, declaredLength, violation -> {
            }).bodyless();

            UpstreamDecision decision = decideScope(bodyless, session.accessToken());

            assertBrowserLeg(decision, List.of());
            assertTrue(refreshCalls.isEmpty(), "a body-bearing request goes to the browser leg without a refresh");
        }

        @Test
        @DisplayName("a refresh granting less than the challenged scope gets the browser leg, keeping the re-bind's cookies")
        void shouldAnswerTheBrowserLegForANarrowerGrant() {
            scriptedRefresh = mediateWith(session.activeScopes());

            UpstreamDecision decision = decideScope(true, session.accessToken());

            assertBrowserLeg(decision, rebindCookies);
            assertEquals(1, refreshCalls.size(), "the one refresh was made");
        }

        @Test
        @DisplayName("transparent refresh off: the pass-through obtains nothing and the browser leg answers")
        void shouldAnswerTheBrowserLegWithTransparentRefreshOff() {
            UpstreamStepUp passThrough = new UpstreamStepUp(binding, (live, cookie, requested, now) ->
                    RefreshResult.mediate(new SessionBinding.BoundSession(live, List.of())), STEP_UP_PATH,
                    Clock.systemUTC());

            UpstreamDecision decision = passThrough.decide(route, scopeChallenge(), cookieHeader,
                    session.accessToken(), true);

            assertBrowserLeg(decision, List.of());
        }

        @Test
        @DisplayName("a scope outside the granted set gets the browser leg without a refresh")
        void shouldAnswerTheBrowserLegForAScopeOutsideTheGrant() {
            UpstreamDecision decision = stepUp().decide(route,
                    new UpstreamChallenge.InsufficientScope(Set.of("ungranted-" + challengedScope)), cookieHeader,
                    session.accessToken(), true);

            assertBrowserLeg(decision, List.of());
            assertTrue(refreshCalls.isEmpty(), "no refresh can grant a scope outside S");
        }

        @Test
        @DisplayName("a request relayed without a bearer gets the browser leg without a refresh")
        void shouldAnswerTheBrowserLegWithoutARelayedBearer() {
            UpstreamDecision decision = decideScope(true, null);

            assertBrowserLeg(decision, List.of());
            assertTrue(refreshCalls.isEmpty(), "token_relay: false — there is no relayed token to replace");
        }

        @Test
        @DisplayName("a Cookie header naming a rotated binding gets the browser leg without a refresh")
        void shouldAnswerTheBrowserLegForAStaleCookieHeader() {
            UpstreamDecision decision = decideScope(true, Generators.letterStrings(16, 32).next());

            assertBrowserLeg(decision, List.of());
            assertTrue(refreshCalls.isEmpty(), "a rotated binding cannot start a second exchange");
        }

        @Test
        @DisplayName("an insufficient_user_authentication challenge gets the browser leg without a refresh")
        void shouldAnswerTheBrowserLegForAUserAuthenticationChallenge() {
            StepUpChallengeParser.StepUpChallenge parsed = new StepUpChallengeParser()
                    .parse("Bearer error=\"insufficient_user_authentication\", acr_values=\"urn:example:gold\"")
                    .orElseThrow();

            UpstreamDecision decision = stepUp().decide(route,
                    new UpstreamChallenge.InsufficientUserAuthentication(parsed), cookieHeader,
                    session.accessToken(), true);

            assertBrowserLeg(decision, List.of());
            assertTrue(refreshCalls.isEmpty(), "an RFC 9470 challenge is never answered by a refresh");
        }
    }

    @Nested
    @DisplayName("the step_up_url of the browser leg")
    class StepUpUrl {

        @Test
        @DisplayName("a scope challenge outside the grant points at the step-up path with the scope only")
        void shouldBuildTheScopeUrl() {
            UpstreamDecision decision = stepUp().decide(route,
                    new UpstreamChallenge.InsufficientScope(Set.of("ungranted-" + challengedScope)), cookieHeader,
                    session.accessToken(), true);

            assertBrowserLeg(decision, List.of());
            assertEquals(STEP_UP_PATH + "?scope=ungranted-" + challengedScope, stepUpUrl(decision),
                    "the step-up path and the demanded scope — no request query, no token, no session id");
        }

        @Test
        @DisplayName("several demanded scopes are space-joined and percent-encoded, in challenge order")
        void shouldPercentEncodeAndSpaceJoinTheScopes() {
            UpstreamChallenge demanded = UpstreamChallenge.InsufficientScope.of("orders:write a+b&c=d/e")
                    .orElseThrow();

            UpstreamDecision decision = stepUp().decide(route, demanded, cookieHeader, session.accessToken(), true);

            assertBrowserLeg(decision, List.of());
            assertEquals(STEP_UP_PATH + "?scope=orders%3Awrite%20a%2Bb%26c%3Dd%2Fe", stepUpUrl(decision),
                    "a space is %20 and every reserved character of the upstream text is percent-encoded");
        }

        @Test
        @DisplayName("a body-bearing request challenged for a granted scope still points at that scope")
        void shouldBuildTheScopeUrlForABodyBearingRequest() {
            UpstreamDecision decision = decideScope(false, session.accessToken());

            assertBrowserLeg(decision, List.of());
            assertEquals(STEP_UP_PATH + "?scope=" + challengedScope, stepUpUrl(decision));
        }

        @Test
        @DisplayName("an RFC 9470 challenge points at the step-up path with acr_values and max_age")
        void shouldBuildTheAuthenticationUrl() {
            UpstreamDecision decision = stepUp().decide(route, authenticationChallenge(
                    "Bearer error=\"insufficient_user_authentication\", acr_values=\"urn:example:gold\", max_age=300"),
                    cookieHeader, session.accessToken(), true);

            assertBrowserLeg(decision, List.of());
            assertEquals(STEP_UP_PATH + "?acr_values=urn%3Aexample%3Agold&max_age=300", stepUpUrl(decision));
        }

        @Test
        @DisplayName("an RFC 9470 challenge naming acr_values alone carries no max_age parameter")
        void shouldOmitAnUnnamedMaxAge() {
            UpstreamDecision decision = stepUp().decide(route, authenticationChallenge(
                    "Bearer error=\"insufficient_user_authentication\", acr_values=\"urn:example:gold urn:example:silver\""),
                    cookieHeader, session.accessToken(), true);

            assertBrowserLeg(decision, List.of());
            assertEquals(STEP_UP_PATH + "?acr_values=urn%3Aexample%3Agold%20urn%3Aexample%3Asilver",
                    stepUpUrl(decision));
        }

        @Test
        @DisplayName("an RFC 9470 challenge naming max_age alone carries no acr_values parameter")
        void shouldOmitUnnamedAcrValues() {
            UpstreamDecision decision = stepUp().decide(route, authenticationChallenge(
                    "Bearer error=\"insufficient_user_authentication\", max_age=60"),
                    cookieHeader, session.accessToken(), true);

            assertBrowserLeg(decision, List.of());
            assertEquals(STEP_UP_PATH + "?max_age=60", stepUpUrl(decision));
        }

        @Test
        @DisplayName("without oidc.step_up.path the step-up problem carries no extension member")
        void shouldCarryNoMemberWithoutAStepUpPath() {
            UpstreamDecision decision = stepUp(null).decide(route,
                    new UpstreamChallenge.InsufficientScope(Set.of("ungranted-" + challengedScope)), cookieHeader,
                    session.accessToken(), true);

            UpstreamDecision.Answer answer = assertInstanceOf(UpstreamDecision.Answer.class, decision);
            assertEquals(EventType.UPSTREAM_STEP_UP_REQUIRED, answer.problem().getEventType());
            assertTrue(answer.problem().getProblemExtensions().isEmpty(), "no URL to answer with, no member");
        }

        @Test
        @DisplayName("the step-up problem's internal message names the route only, never the challenge text")
        void shouldKeepTheChallengeOutOfTheMessage() {
            UpstreamDecision decision = stepUp().decide(route,
                    new UpstreamChallenge.InsufficientScope(Set.of("ungranted-" + challengedScope)), cookieHeader,
                    session.accessToken(), true);

            UpstreamDecision.Answer answer = assertInstanceOf(UpstreamDecision.Answer.class, decision);
            assertFalse(answer.problem().getMessage().contains(challengedScope),
                    "the upstream's scope text reaches the client only inside the encoded step_up_url");
        }

        private UpstreamChallenge authenticationChallenge(String header) {
            return new UpstreamChallenge.InsufficientUserAuthentication(
                    new StepUpChallengeParser().parse(header).orElseThrow());
        }
    }

    @Nested
    @DisplayName("refresh failure")
    class RefreshFailure {

        @Test
        @DisplayName("a refresh losing its race to a widening answers the refresh failure without replay or clearing cookie")
        void shouldAnswerTheRefreshFailureForALostRace() {
            scriptedRefresh = RefreshResult.noSession();

            UpstreamDecision decision = decideScope(true, session.accessToken());

            assertRefreshFailure(decision, List.of());
        }

        @Test
        @DisplayName("a refresh that failed answers the refresh failure without a clearing cookie")
        void shouldAnswerTheRefreshFailureForAFailedRequest() {
            scriptedRefresh = RefreshResult.requestFailed();

            UpstreamDecision decision = decideScope(true, session.accessToken());

            assertRefreshFailure(decision, List.of());
        }

        @Test
        @DisplayName("a refresh that ended the session answers the refresh failure with the clearing cookies")
        void shouldClearTheCookiesOfAnEndedSession() {
            scriptedRefresh = RefreshResult.sessionEnded();

            UpstreamDecision decision = decideScope(true, session.accessToken());

            assertRefreshFailure(decision, binding.clearingSetCookieHeaders());
        }

        @Test
        @DisplayName("a session that no longer resolves answers the refresh failure without a refresh")
        void shouldAnswerTheRefreshFailureForAGoneSession() {
            binding.destroy(session);

            UpstreamDecision decision = decideScope(true, session.accessToken());

            assertRefreshFailure(decision, List.of());
            assertTrue(refreshCalls.isEmpty(), "a session that is gone is not refreshed");
        }
    }

    @Test
    @DisplayName("an answer carrying no challenge is relayed")
    void shouldRelayWithoutAChallenge() {
        UpstreamDecision decision = stepUp().decide(route, UpstreamChallenge.None.INSTANCE, cookieHeader,
                session.accessToken(), true);

        assertInstanceOf(UpstreamDecision.Relay.class, decision, "no challenge, nothing to answer");
        assertTrue(refreshCalls.isEmpty(), "no refresh without a challenge");
    }

    @Test
    @DisplayName("the replay and the answer never print a token or a cookie value")
    void shouldRedactTheDecisionStrings() {
        UpstreamDecision replay = decideScope(true, session.accessToken());
        scriptedRefresh = RefreshResult.sessionEnded();
        UpstreamDecision answer = decideScope(true, session.accessToken());

        assertAll("redacted string forms",
                () -> assertFalse(replay.toString().contains(refreshedToken), "the refreshed token: " + replay),
                () -> assertFalse(replay.toString().contains(rebindCookies.getFirst()), "the cookie: " + replay),
                () -> assertTrue(binding.clearingSetCookieHeaders().stream()
                        .noneMatch(cookie -> answer.toString().contains(cookie)), "the clearing cookie: " + answer));
    }

    private static boolean bodyless(HttpMethod method, DispatchStage.BodyFraming framing) {
        assertTrue(framing.bodyless(), "precondition: " + method + " without a declared length is bodyless");
        return framing.bodyless();
    }

    private UpstreamDecision decideScope(boolean bodyless, @Nullable String relayedBearer) {
        return stepUp().decide(route, scopeChallenge(), cookieHeader, relayedBearer, bodyless);
    }

    private UpstreamChallenge scopeChallenge() {
        return new UpstreamChallenge.InsufficientScope(Set.of(challengedScope));
    }

    private UpstreamStepUp stepUp() {
        return stepUp(STEP_UP_PATH);
    }

    private UpstreamStepUp stepUp(@Nullable String stepUpPath) {
        return new UpstreamStepUp(binding, (live, cookie, requested, now) -> {
            refreshCalls.add(Set.copyOf(requested));
            return scriptedRefresh;
        }, stepUpPath, Clock.systemUTC());
    }

    /** A refresh keeping the session, re-bound with the refreshed token and carrying {@code activeScopes}. */
    private RefreshResult mediateWith(Set<String> activeScopes) {
        SessionRecord refreshed = SessionRecord.builder().sessionId(session.sessionId())
                .accessToken(refreshedToken)
                .refreshToken(Generators.letterStrings(16, 32).next())
                .idToken(session.idToken())
                .sub(session.sub())
                .expiresAt(session.expiresAt())
                .activeScopes(activeScopes)
                .grantedScopes(session.grantedScopes())
                .build();
        return RefreshResult.mediate(new SessionBinding.BoundSession(refreshed, rebindCookies));
    }

    private static void assertBrowserLeg(UpstreamDecision decision, List<String> setCookies) {
        UpstreamDecision.Answer answer = assertInstanceOf(UpstreamDecision.Answer.class, decision,
                "the browser leg answers instead of relaying or replaying");
        assertAll("the step-up answer",
                () -> assertEquals(EventType.UPSTREAM_STEP_UP_REQUIRED, answer.problem().getEventType(),
                        "the step-up problem"),
                () -> assertEquals(List.of(UpstreamStepUp.STEP_UP_URL_MEMBER),
                        List.copyOf(answer.problem().getProblemExtensions().keySet()),
                        "step_up_url is the problem's only extension member — never missing_scopes"),
                () -> assertEquals(setCookies, answer.setCookieHeaders(), "the answer's own Set-Cookie lines"));
    }

    /** The {@code step_up_url} member of a browser-leg answer. */
    private static Object stepUpUrl(UpstreamDecision decision) {
        UpstreamDecision.Answer answer = assertInstanceOf(UpstreamDecision.Answer.class, decision);
        return answer.problem().getProblemExtensions().get(UpstreamStepUp.STEP_UP_URL_MEMBER);
    }

    private static void assertRefreshFailure(UpstreamDecision decision, List<String> setCookies) {
        UpstreamDecision.Answer answer = assertInstanceOf(UpstreamDecision.Answer.class, decision,
                "a refresh failure is answered, never replayed");
        assertAll("the refresh-failure answer",
                () -> assertEquals(EventType.TOKEN_MISSING, answer.problem().getEventType(), "the 401 answer"),
                () -> assertEquals(setCookies, answer.setCookieHeaders(), "the answer's own Set-Cookie lines"));
    }
}
