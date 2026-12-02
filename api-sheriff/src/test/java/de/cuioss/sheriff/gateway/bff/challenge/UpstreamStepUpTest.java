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
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.logging.Level;

import de.cuioss.sheriff.gateway.bff.BffLogMessages;
import de.cuioss.sheriff.gateway.bff.refresh.StepUpCoordinator;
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
import de.cuioss.sheriff.gateway.testsupport.SheriffDebugCapture;
import de.cuioss.sheriff.token.client.flow.StepUpChallengeParser;
import de.cuioss.test.generator.Generators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import de.cuioss.test.juli.LogAsserts;
import de.cuioss.test.juli.TestLogLevel;
import de.cuioss.test.juli.junit5.EnableTestLogger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The per-request decision of the upstream-signalled step-up leg: refresh first and replay a bodyless
 * request exactly once, or answer with the browser leg — the {@code 403} step-up problem whose only
 * extension member is a {@code step_up_url} on the configured step-up path.
 * <p>
 * Every case runs against a real server-mode {@link SessionBinding} holding one live session, and a
 * scripted {@link ScopeRefresh} that records each call. The bodyless flag every case hands the decision is
 * derived by {@link DispatchStage.BodyFraming#of}, the classification the edge passes on, so a method row
 * here is the method row the edge applies.
 * <p>
 * The log handler captures from {@code DEBUG} upwards ({@link SheriffDebugCapture}), so the loop guard's
 * latched {@code WARN} and the {@code DEBUG} line of its repeats are both observable, and a case that states
 * what the leg does <em>not</em> log examines the {@code DEBUG} lines as well.
 */
@EnableTestLogger(rootLevel = TestLogLevel.DEBUG)
@ExtendWith(SheriffDebugCapture.class)
@EnableGeneratorController
@DisplayName("UpstreamStepUp — refresh first, replay a bodyless request once")
class UpstreamStepUpTest {

    /** The configured {@code oidc.step_up.path} every {@code step_up_url} is built on. */
    private static final String STEP_UP_PATH = "/auth/step-up";

    /** A satisfaction check no session passes, so every RFC 9470 challenge takes the browser leg. */
    private static final StepUpCoordinator.SilentSatisfaction NEVER_SATISFIED =
            (live, challenge, now) -> Optional.empty();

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
                    () -> assertEquals(requested, replay.activeScopes(),
                            "the replay names the refreshed session's active set, which the loop guard reads"),
                    () -> assertEquals(rebindCookies, replay.setCookieHeaders(), "the re-bind's cookies are emitted"),
                    () -> assertEquals(List.of(requested), refreshCalls, "exactly one refresh, for A united with s"));
        }

        @Test
        @DisplayName("a refresh carrying the challenged scope and every route-needed scope is replayed")
        void shouldReplayWhenTheRefreshCarriesTheRouteNeededScopes() {
            route = routeNeeding(session.activeScopes());

            UpstreamDecision decision = decideScope(true, session.accessToken());

            UpstreamDecision.Replay replay = assertInstanceOf(UpstreamDecision.Replay.class, decision,
                    "a refreshed set holding both the challenged and the route-needed scopes is replayed");
            assertTrue(replay.activeScopes().containsAll(route.neededScopes()),
                    "the replayed token carries what the route needs: " + replay.activeScopes());
        }
    }

    /**
     * The loop guard: a request causes at most one refresh and one replay, the answer to the replay is never
     * refreshed or replayed again, and a challenge the relayed token already satisfies is answered with the
     * terminal {@code 403} that carries no {@code step_up_url}.
     */
    @Nested
    @DisplayName("the loop guard")
    class LoopGuard {

        @Test
        @DisplayName("a scope challenge on the replayed answer for the obtained scope: terminal 403, no second refresh")
        void shouldAnswerTheTerminalProblemForTheReplayedScope() {
            UpstreamStepUp stepUp = stepUp();
            UpstreamDecision.Replay replay = replayOnce(stepUp);

            Optional<UpstreamDecision.Answer> answer = stepUp.decideReplayed(route, scopeChallenge(), replay);

            assertTerminal(answer.orElseThrow(() -> new AssertionError("a challenged replay is answered")));
            assertEquals(1, refreshCalls.size(), "the replayed answer is never refreshed again");
        }

        @Test
        @DisplayName("a scope challenge on the replayed answer for another scope: the browser leg, no second refresh")
        void shouldAnswerTheBrowserLegForAnotherScopeOnTheReplayedAnswer() {
            UpstreamStepUp stepUp = stepUp();
            UpstreamDecision.Replay replay = replayOnce(stepUp);
            String otherScope = "other-" + challengedScope;

            Optional<UpstreamDecision.Answer> answer = stepUp.decideReplayed(route,
                    new UpstreamChallenge.InsufficientScope(Set.of(otherScope)), replay);

            UpstreamDecision.Answer browserLeg = answer.orElseThrow(
                    () -> new AssertionError("a challenged replay is answered"));
            assertBrowserLeg(browserLeg, List.of());
            assertEquals(STEP_UP_PATH + "?scope=" + otherScope, stepUpUrl(browserLeg),
                    "one step-up answer for the newly demanded scope");
            assertEquals(1, refreshCalls.size(), "a scope the replay lacks is never refreshed a second time");
        }

        @Test
        @DisplayName("an insufficient_user_authentication challenge on the replayed answer: the browser leg")
        void shouldAnswerTheBrowserLegForAUserAuthenticationChallengeOnTheReplayedAnswer() {
            UpstreamStepUp stepUp = stepUp();
            UpstreamDecision.Replay replay = replayOnce(stepUp);
            UpstreamChallenge challenge = new UpstreamChallenge.InsufficientUserAuthentication(
                    new StepUpChallengeParser().parse("Bearer error=\"insufficient_user_authentication\", max_age=60")
                            .orElseThrow());

            Optional<UpstreamDecision.Answer> answer = stepUp.decideReplayed(route, challenge, replay);

            UpstreamDecision.Answer browserLeg = answer.orElseThrow(
                    () -> new AssertionError("a challenged replay is answered"));
            assertBrowserLeg(browserLeg, List.of());
            assertEquals(STEP_UP_PATH + "?max_age=60", stepUpUrl(browserLeg));
            assertEquals(1, refreshCalls.size(), "an RFC 9470 challenge is never answered by a refresh");
        }

        @Test
        @DisplayName("a replayed answer carrying no challenge is relayed")
        void shouldRelayAReplayedAnswerWithoutAChallenge() {
            UpstreamStepUp stepUp = stepUp();
            UpstreamDecision.Replay replay = replayOnce(stepUp);

            Optional<UpstreamDecision.Answer> answer = stepUp.decideReplayed(route, UpstreamChallenge.None.INSTANCE,
                    replay);

            assertTrue(answer.isEmpty(), "the replay's answer is the client's one response");
            assertEquals(1, refreshCalls.size(), "the one refresh of the request");
        }

        @Test
        @DisplayName("one request through every replayed outcome calls the refresh seam exactly once")
        void shouldNeverRefreshARequestTwice() {
            UpstreamStepUp stepUp = stepUp();
            UpstreamDecision.Replay replay = replayOnce(stepUp);
            List<UpstreamChallenge> replayedChallenges = List.of(UpstreamChallenge.None.INSTANCE, scopeChallenge(),
                    new UpstreamChallenge.InsufficientScope(Set.of("other-" + challengedScope)),
                    new UpstreamChallenge.InsufficientScope(session.grantedScopes()));

            replayedChallenges.forEach(challenge -> stepUp.decideReplayed(route, challenge, replay));

            assertEquals(1, refreshCalls.size(), "the refresh seam is called once per request, whatever the replay "
                    + "is answered with: " + refreshCalls);
        }

        @ParameterizedTest(name = "a scope challenge for scopes the relayed token carries, bodyless={0}: terminal 403 "
                + "without a refresh")
        @ValueSource(booleans = {true, false})
        void shouldAnswerTheTerminalProblemForAScopeAlreadyActive(boolean bodyless) {
            UpstreamDecision decision = stepUp().decide(route,
                    new UpstreamChallenge.InsufficientScope(session.activeScopes()), cookieHeader,
                    session.accessToken(), bodyless);

            assertTerminal(assertInstanceOf(UpstreamDecision.Answer.class, decision,
                    "a challenge the relayed token satisfies is answered, never replayed"));
            assertTrue(refreshCalls.isEmpty(), "no refresh can add a scope the relayed token already carries");
        }

        @Test
        @DisplayName("an insufficient_user_authentication challenge the relayed session satisfies: terminal 403, WARN once")
        void shouldAnswerTheTerminalProblemForASatisfiedAuthenticationChallenge() {
            List<SessionRecord> judged = new ArrayList<>();
            UpstreamStepUp stepUp = stepUp(STEP_UP_PATH, (live, challenge, now) -> {
                judged.add(live);
                return Optional.of(live);
            });

            UpstreamDecision first = stepUp.decide(route, authenticationChallenge(), cookieHeader,
                    session.accessToken(), true);
            stepUp.decide(route, authenticationChallenge(), cookieHeader, session.accessToken(), true);

            assertTerminal(assertInstanceOf(UpstreamDecision.Answer.class, first,
                    "a challenge the session satisfies is answered, never sent to the browser leg"));
            assertEquals(session.sessionId(), judged.getFirst().sessionId(),
                    "the session judged is the one whose access token was relayed");
            assertTrue(refreshCalls.isEmpty(), "an RFC 9470 challenge is never answered by a refresh");
            LogAsserts.assertSingleLogMessagePresentContaining(TestLogLevel.WARN,
                    BffLogMessages.WARN.UPSTREAM_CHALLENGE_ALREADY_SATISFIED.resolveIdentifierString());
            LogAsserts.assertLogMessagePresentContaining(TestLogLevel.WARN, "route '" + route.id() + "' answered a "
                    + StepUpChallengeParser.INSUFFICIENT_USER_AUTHENTICATION + " challenge");
        }

        @Test
        @DisplayName("a request relayed without a bearer, or with another session's token, gets the browser leg")
        void shouldAnswerTheBrowserLegWhenTheRelayedSessionIsUnknown() {
            UpstreamStepUp stepUp = stepUp(STEP_UP_PATH, (live, challenge, now) -> Optional.of(live));

            UpstreamDecision withoutBearer = stepUp.decide(route, authenticationChallenge(), cookieHeader, null, true);
            UpstreamDecision foreignBearer = stepUp.decide(route, authenticationChallenge(), cookieHeader,
                    Generators.letterStrings(16, 32).next(), true);

            assertBrowserLeg(withoutBearer, List.of());
            assertBrowserLeg(foreignBearer, List.of());
        }

        private UpstreamChallenge authenticationChallenge() {
            return new UpstreamChallenge.InsufficientUserAuthentication(new StepUpChallengeParser()
                    .parse("Bearer error=\"insufficient_user_authentication\", acr_values=\"urn:example:gold\"")
                    .orElseThrow());
        }

        @Test
        @DisplayName("the terminal answer is recorded at WARN once per route and challenge kind, at DEBUG afterwards")
        void shouldRecordTheTerminalAnswerOncePerRoute() {
            UpstreamStepUp stepUp = stepUp();
            UpstreamChallenge alreadyActive = new UpstreamChallenge.InsufficientScope(session.activeScopes());

            stepUp.decide(route, alreadyActive, cookieHeader, session.accessToken(), true);
            stepUp.decide(route, alreadyActive, cookieHeader, session.accessToken(), true);

            String identifier = BffLogMessages.WARN.UPSTREAM_CHALLENGE_ALREADY_SATISFIED.resolveIdentifierString();
            LogAsserts.assertSingleLogMessagePresentContaining(TestLogLevel.WARN, identifier);
            LogAsserts.assertLogMessagePresentContaining(TestLogLevel.WARN,
                    "route '" + route.id() + "' answered a " + UpstreamChallenge.InsufficientScope.ERROR + " challenge");
            LogAsserts.assertLogMessagePresentContaining(TestLogLevel.DEBUG,
                    "answered a " + UpstreamChallenge.InsufficientScope.ERROR
                            + " challenge the session already satisfies again");
        }

        @Test
        @DisplayName("another route's first terminal answer is recorded at WARN of its own")
        void shouldRecordEachRouteOnce() {
            UpstreamStepUp stepUp = stepUp();
            UpstreamChallenge alreadyActive = new UpstreamChallenge.InsufficientScope(session.activeScopes());
            Route otherRoute = ConfigFixtures.route("other-" + route.id(), "/other")
                    .upstream(new ResolvedUpstream("https", "upstream.example", 443, "")).build();

            stepUp.decide(route, alreadyActive, cookieHeader, session.accessToken(), true);
            stepUp.decide(otherRoute, alreadyActive, cookieHeader, session.accessToken(), true);

            String identifier = BffLogMessages.WARN.UPSTREAM_CHALLENGE_ALREADY_SATISFIED.resolveIdentifierString();
            List<String> warnings = SheriffDebugCapture.capturedRecords().stream()
                    .filter(captured -> Level.WARNING.equals(captured.getLevel()))
                    .map(SheriffDebugCapture::rendered)
                    .filter(message -> message.contains(identifier))
                    .toList();
            assertEquals(2, warnings.size(), "one WARN per route: " + warnings);
        }

        @Test
        @DisplayName("the loop guard logs neither the challenged scope text nor a token")
        void shouldKeepTheScopeTextAndTheTokenOutOfTheLog() {
            UpstreamStepUp stepUp = stepUp();
            UpstreamDecision.Replay replay = replayOnce(stepUp);
            UpstreamChallenge alreadyActive = new UpstreamChallenge.InsufficientScope(session.activeScopes());

            stepUp.decideReplayed(route, scopeChallenge(), replay);
            stepUp.decide(route, alreadyActive, cookieHeader, session.accessToken(), true);
            stepUp.decide(route, alreadyActive, cookieHeader, session.accessToken(), true);

            SheriffDebugCapture.assertDebugIsCaptured(UpstreamStepUp.class);
            List<String> logged = SheriffDebugCapture.capturedRecords().stream()
                    .map(SheriffDebugCapture::rendered).toList();
            assertAll("no captured record carries upstream scope text or token material",
                    () -> assertTrue(logged.stream().noneMatch(message -> message.contains(challengedScope)),
                            "the challenged scope: " + logged),
                    () -> assertTrue(session.activeScopes().stream()
                                    .noneMatch(scope -> logged.stream().anyMatch(message -> message.contains(scope))),
                            "the active scopes: " + logged),
                    () -> assertTrue(logged.stream().noneMatch(message -> message.contains(session.accessToken())
                            || message.contains(refreshedToken)), "a token: " + logged));
        }

        /** Decides a granted scope challenge on a bodyless request: the request's one refresh and replay. */
        private UpstreamDecision.Replay replayOnce(UpstreamStepUp stepUp) {
            UpstreamDecision decision = stepUp.decide(route, scopeChallenge(), cookieHeader, session.accessToken(),
                    true);
            UpstreamDecision.Replay replay = assertInstanceOf(UpstreamDecision.Replay.class, decision,
                    "precondition: a granted scope on a bodyless request is replayed");
            assertEquals(1, refreshCalls.size(), "precondition: the one refresh of the request");
            return replay;
        }

        /** The terminal answer: the step-up problem without any extension member, and no cookie of its own. */
        private void assertTerminal(UpstreamDecision.Answer answer) {
            assertAll("the loop guard's terminal answer",
                    () -> assertEquals(EventType.UPSTREAM_STEP_UP_REQUIRED, answer.problem().getEventType(),
                            "the 403 step-up problem"),
                    () -> assertTrue(answer.problem().getProblemExtensions().isEmpty(),
                            "no step_up_url: a widening cannot cure a challenge the token already satisfies"),
                    () -> assertEquals(List.of(), answer.setCookieHeaders(), "no Set-Cookie line of its own"),
                    () -> assertFalse(answer.problem().getMessage().contains(challengedScope),
                            "the internal message names the route only"));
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
        @DisplayName("a refresh obtaining the challenged scope but narrowing away a route-needed scope is never replayed")
        void shouldNotReplayShortOfARouteNeededScope() {
            route = routeNeeding(session.activeScopes());
            scriptedRefresh = mediateWith(Set.of(challengedScope));

            UpstreamDecision decision = decideScope(true, session.accessToken());

            assertBrowserLeg(decision, rebindCookies);
            assertEquals(STEP_UP_PATH + "?scope=" + challengedScope, stepUpUrl(decision),
                    "the browser leg for the challenged scope");
            assertEquals(1, refreshCalls.size(), "the one refresh was made, and no replay followed it");
        }

        @Test
        @DisplayName("transparent refresh off: the pass-through obtains nothing and the browser leg answers")
        void shouldAnswerTheBrowserLegWithTransparentRefreshOff() {
            UpstreamStepUp passThrough = new UpstreamStepUp(binding, (live, cookie, requested, now) ->
                            RefreshResult.mediate(new SessionBinding.BoundSession(live, List.of())), NEVER_SATISFIED,
                    STEP_UP_PATH, Clock.systemUTC());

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

        /**
         * An RFC 9470 challenge carries exactly the parameters it names: {@code acr_values} percent-encoded,
         * {@code max_age} as given, and neither parameter when the challenge does not name it.
         */
        @ParameterizedTest(name = "an RFC 9470 challenge points at the step-up path with {1}")
        @CsvSource(delimiter = '|', textBlock = """
                Bearer error="insufficient_user_authentication", acr_values="urn:example:gold", max_age=300 | ?acr_values=urn%3Aexample%3Agold&max_age=300
                Bearer error="insufficient_user_authentication", acr_values="urn:example:gold urn:example:silver" | ?acr_values=urn%3Aexample%3Agold%20urn%3Aexample%3Asilver
                Bearer error="insufficient_user_authentication", max_age=60 | ?max_age=60
                """)
        void shouldBuildTheAuthenticationUrl(String challengeHeader, String expectedQuery) {
            UpstreamDecision decision = stepUp().decide(route, authenticationChallenge(challengeHeader),
                    cookieHeader, session.accessToken(), true);

            assertBrowserLeg(decision, List.of());
            assertEquals(STEP_UP_PATH + expectedQuery, stepUpUrl(decision));
        }

        /**
         * An RFC 9470 challenge naming neither {@code acr_values} nor {@code max_age} would yield a
         * {@code step_up_url} carrying no parameter — the bare step-up path, which the step-up endpoint reads
         * as its route trigger and answers with a redirect, never the completion page the application waits
         * for. That URL is never built: the challenge, read off the wire exactly as the edge reads it, is no
         * challenge to the engine's parser, so the leg relays the upstream answer.
         */
        @Test
        @DisplayName("an RFC 9470 challenge naming neither acr_values nor max_age is relayed, so no step_up_url is built")
        void shouldRelayABareAuthenticationChallenge() {
            UpstreamChallenge bare = UpstreamChallenge.parse(UpstreamChallenge.InsufficientUserAuthentication.STATUS,
                    List.of("Bearer error=\"insufficient_user_authentication\""));

            UpstreamDecision decision = stepUp().decide(route, bare, cookieHeader, session.accessToken(), true);

            assertAll("the bare challenge reaches no browser leg",
                    () -> assertInstanceOf(UpstreamChallenge.None.class, bare,
                            "the engine's parser reads a challenge naming no parameter as no challenge"),
                    () -> assertInstanceOf(UpstreamDecision.Relay.class, decision,
                            "the upstream answer is relayed, so no parameterless step_up_url is answered"),
                    () -> assertTrue(refreshCalls.isEmpty(), "nothing to refresh for"));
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

    /** The fixture route, re-declared to need {@code neededScopes}. */
    private Route routeNeeding(Set<String> neededScopes) {
        return ConfigFixtures.route(route.id(), "/api")
                .upstream(new ResolvedUpstream("https", "upstream.example", 443, ""))
                .neededScopes(neededScopes).build();
    }

    private UpstreamChallenge scopeChallenge() {
        return new UpstreamChallenge.InsufficientScope(Set.of(challengedScope));
    }

    private UpstreamStepUp stepUp() {
        return stepUp(STEP_UP_PATH);
    }

    private UpstreamStepUp stepUp(@Nullable String stepUpPath) {
        return stepUp(stepUpPath, NEVER_SATISFIED);
    }

    private UpstreamStepUp stepUp(@Nullable String stepUpPath, StepUpCoordinator.SilentSatisfaction satisfaction) {
        return new UpstreamStepUp(binding, (live, cookie, requested, now) -> {
            refreshCalls.add(Set.copyOf(requested));
            return scriptedRefresh;
        }, satisfaction, stepUpPath, Clock.systemUTC());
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
