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

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;


import de.cuioss.test.generator.Generators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link UpstreamChallenge#parse}: the classification of an upstream status and its
 * {@code WWW-Authenticate} lines into an RFC 6750 {@code insufficient_scope} challenge, an RFC 9470
 * {@code insufficient_user_authentication} challenge, or {@link UpstreamChallenge.None}.
 * <p>
 * The header texts are literal on purpose: the grammar they exercise is the contract, so a generated
 * value would hide which rule a case pins. Every refusal case is paired with a positive case that
 * differs from it in the one property the refusal rests on, so a parser that refused everything would
 * fail the positive half.
 */
@EnableGeneratorController
@DisplayName("UpstreamChallenge — classifying an upstream answer for a step-up challenge")
class UpstreamChallengeTest {

    private static final int FORBIDDEN = 403;
    private static final int UNAUTHORIZED = 401;
    private static final String ACR = "urn:example:gold";

    /** A {@code 403} whose one {@code Bearer} challenge names {@code scope} as an RFC 6750 scope challenge. */
    private static String scopeChallenge(String scope) {
        return "Bearer error=\"insufficient_scope\", scope=\"" + scope + "\"";
    }

    /** The scopes of an {@link UpstreamChallenge.InsufficientScope}, failing the test on any other outcome. */
    private static List<String> scopesOf(UpstreamChallenge challenge) {
        UpstreamChallenge.InsufficientScope scope = assertInstanceOf(UpstreamChallenge.InsufficientScope.class,
                challenge, "the answer is classified as an insufficient_scope challenge");
        return List.copyOf(scope.scopes());
    }

    private static void assertNone(UpstreamChallenge challenge, String why) {
        assertInstanceOf(UpstreamChallenge.None.class, challenge, why);
    }

    @Nested
    @DisplayName("insufficient_scope on 403 (RFC 6750 §3.1)")
    class InsufficientScopeChallenge {

        @Test
        @DisplayName("a quoted scope parameter names the demanded scope")
        void shouldParseQuotedScope() {
            UpstreamChallenge parsed = UpstreamChallenge.parse(FORBIDDEN, List.of(scopeChallenge("orders:write")));

            assertEquals(List.of("orders:write"), scopesOf(parsed));
        }

        @Test
        @DisplayName("unquoted token values are read like quoted ones")
        void shouldParseUnquotedValues() {
            UpstreamChallenge parsed = UpstreamChallenge.parse(FORBIDDEN,
                    List.of("Bearer error=insufficient_scope, scope=orders"));

            assertEquals(List.of("orders"), scopesOf(parsed));
        }

        @Test
        @DisplayName("the scheme and the parameter names are compared case-insensitively")
        void shouldReadSchemeAndParameterNamesCaseInsensitively() {
            UpstreamChallenge parsed = UpstreamChallenge.parse(FORBIDDEN,
                    List.of("bEaReR ERROR=\"insufficient_scope\", Scope=\"orders\""));

            assertEquals(List.of("orders"), scopesOf(parsed));
        }

        @Test
        @DisplayName("the error value is compared exactly, not case-insensitively")
        void shouldCompareTheErrorValueExactly() {
            UpstreamChallenge parsed = UpstreamChallenge.parse(FORBIDDEN,
                    List.of("Bearer error=\"INSUFFICIENT_SCOPE\", scope=\"orders\""));

            assertNone(parsed, "a parameter value is case-sensitive, so this is no scope challenge");
        }

        @Test
        @DisplayName("several space-separated scope tokens are kept in the order the upstream named them")
        void shouldKeepMultipleTokensInOrder() {
            UpstreamChallenge parsed = UpstreamChallenge.parse(FORBIDDEN,
                    List.of(scopeChallenge("orders:write profile openid")));

            assertEquals(List.of("orders:write", "profile", "openid"), scopesOf(parsed));
        }

        @Test
        @DisplayName("other parameters, an escaped quote among them, do not disturb the scope")
        void shouldReadAroundOtherParameters() {
            UpstreamChallenge parsed = UpstreamChallenge.parse(FORBIDDEN, List.of(
                    "Bearer realm=\"api\", error=\"insufficient_scope\", "
                            + "error_description=\"needs \\\"orders\\\", too\", scope=\"orders\""));

            assertEquals(List.of("orders"), scopesOf(parsed));
        }

        @Test
        @DisplayName("a challenge of another scheme ahead of the Bearer one on the same line is skipped")
        void shouldSkipAnotherSchemeOnTheSameLine() {
            UpstreamChallenge parsed = UpstreamChallenge.parse(FORBIDDEN,
                    List.of("Basic realm=\"api\", " + scopeChallenge("orders")));

            assertEquals(List.of("orders"), scopesOf(parsed));
        }

        @Test
        @DisplayName("a challenge of another scheme on another line is skipped")
        void shouldSkipAnotherSchemeOnAnotherLine() {
            UpstreamChallenge parsed = UpstreamChallenge.parse(FORBIDDEN,
                    List.of("Basic realm=\"api\"", scopeChallenge("orders")));

            assertEquals(List.of("orders"), scopesOf(parsed));
        }

        @Test
        @DisplayName("two Bearer lines carrying the same parameters agree and are read as one challenge")
        void shouldAcceptAgreeingBearerLines() {
            UpstreamChallenge parsed = UpstreamChallenge.parse(FORBIDDEN,
                    List.of(scopeChallenge("orders"), scopeChallenge("orders")));

            assertEquals(List.of("orders"), scopesOf(parsed));
        }

        @RepeatedTest(8)
        @DisplayName("any scope-token set within the bounds is read back exactly")
        void shouldReadBackGeneratedTokensWithinTheBounds() {
            Set<String> tokens = new LinkedHashSet<>();
            int count = Generators.integers(1, UpstreamChallenge.InsufficientScope.MAX_TOKENS).next();
            while (tokens.size() < count) {
                tokens.add(Generators.letterStrings(1, UpstreamChallenge.InsufficientScope.MAX_TOKEN_LENGTH).next());
            }

            UpstreamChallenge parsed = UpstreamChallenge.parse(FORBIDDEN,
                    List.of(scopeChallenge(String.join(" ", tokens))));

            assertEquals(List.copyOf(tokens), scopesOf(parsed));
        }
    }

    @Nested
    @DisplayName("insufficient_scope refusals — each answered None")
    class InsufficientScopeRefusals {

        @Test
        @DisplayName("an empty scope parameter")
        void shouldRefuseEmptyScope() {
            assertNone(UpstreamChallenge.parse(FORBIDDEN, List.of(scopeChallenge(""))),
                    "an empty scope names nothing to step up to");
        }

        @Test
        @DisplayName("a scope challenge without a scope parameter")
        void shouldRefuseMissingScope() {
            assertNone(UpstreamChallenge.parse(FORBIDDEN, List.of("Bearer error=\"insufficient_scope\"")),
                    "without a scope parameter the challenge names nothing to step up to");
        }

        /**
         * Each value carries one character outside the RFC 6749 {@code scope-token} set
         * ({@code %x21 / %x23-5B / %x5D-7E}): a backslash ({@code %x5C}), a quote ({@code %x22}), a
         * non-ASCII letter, a tab and a control character.
         */
        @ParameterizedTest(name = "scope=\"{0}\"")
        @ValueSource(strings = {"or\\\\ders", "or\\\"ders", "ordérs", "or\tders", "or\001ders"})
        @DisplayName("a scope token carrying a character outside the scope-token grammar")
        void shouldRefuseTokenOutsideTheGrammar(String scope) {
            assertNone(UpstreamChallenge.parse(FORBIDDEN, List.of(scopeChallenge(scope))),
                    "the scope value is upstream text outside the grammar");
        }

        @ParameterizedTest(name = "scope=\"{0}\"")
        @ValueSource(strings = {" orders", "orders ", "orders  profile"})
        @DisplayName("an empty scope token — a leading, trailing or doubled space")
        void shouldRefuseEmptyToken(String scope) {
            assertNone(UpstreamChallenge.parse(FORBIDDEN, List.of(scopeChallenge(scope))),
                    "the grammar separates tokens by exactly one space");
        }

        @Test
        @DisplayName("more tokens than the count bound, while exactly the bound is read")
        void shouldRefuseMoreTokensThanTheBound() {
            List<String> atBound = tokens(UpstreamChallenge.InsufficientScope.MAX_TOKENS);
            List<String> overBound = tokens(UpstreamChallenge.InsufficientScope.MAX_TOKENS + 1);

            assertAll("the count bound",
                    () -> assertEquals(atBound,
                            scopesOf(UpstreamChallenge.parse(FORBIDDEN, List.of(scopeChallenge(String.join(" ", atBound))))),
                            "exactly the bound is read"),
                    () -> assertNone(UpstreamChallenge.parse(FORBIDDEN,
                                    List.of(scopeChallenge(String.join(" ", overBound)))),
                            "one token over the bound is ignored"));
        }

        @Test
        @DisplayName("a token longer than the length bound, while exactly the bound is read")
        void shouldRefuseTokenLongerThanTheBound() {
            String atBound = "s".repeat(UpstreamChallenge.InsufficientScope.MAX_TOKEN_LENGTH);
            String overBound = atBound + "s";

            assertAll("the length bound",
                    () -> assertEquals(List.of(atBound),
                            scopesOf(UpstreamChallenge.parse(FORBIDDEN, List.of(scopeChallenge(atBound)))),
                            "a token of exactly the bound is read"),
                    () -> assertNone(UpstreamChallenge.parse(FORBIDDEN, List.of(scopeChallenge(overBound))),
                            "one character over the bound is ignored"));
        }

        @Test
        @DisplayName("an insufficient_scope challenge answered 401 instead of 403")
        void shouldRefuseScopeChallengeOn401() {
            assertNone(UpstreamChallenge.parse(UNAUTHORIZED, List.of(scopeChallenge("orders"))),
                    "RFC 6750 answers insufficient_scope with 403; the status is part of the recognition");
        }

        @Test
        @DisplayName("two Bearer lines naming different scopes")
        void shouldRefuseConflictingBearerLines() {
            assertNone(UpstreamChallenge.parse(FORBIDDEN, List.of(scopeChallenge("orders"), scopeChallenge("profile"))),
                    "conflicting challenges leave nothing the leg can act on");
        }

        @Test
        @DisplayName("two Bearer challenges on one line naming different scopes")
        void shouldRefuseConflictingBearerChallengesOnOneLine() {
            assertNone(UpstreamChallenge.parse(FORBIDDEN,
                            List.of(scopeChallenge("orders") + ", " + scopeChallenge("profile"))),
                    "conflicting challenges leave nothing the leg can act on");
        }

        @Test
        @DisplayName("a well-formed scope challenge beside a malformed Bearer challenge on another line")
        void shouldRefuseBesideAMalformedBearerChallenge() {
            assertNone(UpstreamChallenge.parse(FORBIDDEN, List.of(scopeChallenge("orders"), "Bearer abc==")),
                    "a malformed Bearer challenge disagrees with every well-formed one");
        }

        @Test
        @DisplayName("a repeated parameter")
        void shouldRefuseRepeatedParameter() {
            assertNone(UpstreamChallenge.parse(FORBIDDEN,
                            List.of("Bearer error=\"insufficient_scope\", scope=\"orders\", scope=\"profile\"")),
                    "a repeated parameter makes the challenge ambiguous");
        }

        @Test
        @DisplayName("a scope challenge of another scheme")
        void shouldRefuseScopeChallengeOfAnotherScheme() {
            assertNone(UpstreamChallenge.parse(FORBIDDEN,
                            List.of("DPoP error=\"insufficient_scope\", scope=\"orders\"")),
                    "only Bearer challenges are classified");
        }

        private static List<String> tokens(int count) {
            List<String> tokens = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                tokens.add("scope" + i);
            }
            return tokens;
        }
    }

    @Nested
    @DisplayName("insufficient_user_authentication on 401 (RFC 9470)")
    class InsufficientUserAuthenticationChallenge {

        @Test
        @DisplayName("the challenge is handed to the engine's parser and carries its acr_values")
        void shouldParseUserAuthenticationChallenge() {
            UpstreamChallenge parsed = UpstreamChallenge.parse(UNAUTHORIZED,
                    List.of("Bearer error=\"insufficient_user_authentication\", acr_values=\"" + ACR + "\""));

            UpstreamChallenge.InsufficientUserAuthentication challenge = assertInstanceOf(
                    UpstreamChallenge.InsufficientUserAuthentication.class, parsed);
            assertEquals(Optional.of(ACR), challenge.challenge().getAcrValues());
        }

        @Test
        @DisplayName("the engine reads only the Bearer challenge, not another scheme sharing its line")
        void shouldHandTheEngineOnlyTheBearerChallenge() {
            UpstreamChallenge parsed = UpstreamChallenge.parse(UNAUTHORIZED, List.of("Basic realm=\"api\", "
                    + "Bearer ERROR=insufficient_user_authentication, ACR_VALUES=\"" + ACR + "\", max_age=300"));

            UpstreamChallenge.InsufficientUserAuthentication challenge = assertInstanceOf(
                    UpstreamChallenge.InsufficientUserAuthentication.class, parsed);
            assertEquals(Optional.of(ACR), challenge.challenge().getAcrValues());
        }

        @ParameterizedTest(name = "max_age={0} is read")
        @ValueSource(strings = {"0", "300", "999999999"})
        @DisplayName("a max_age the step-up endpoint accepts back is carried to the step-up")
        void shouldKeepAMaxAgeWithinTheStepUpBound(String maxAge) {
            UpstreamChallenge parsed = UpstreamChallenge.parse(UNAUTHORIZED, List.of(
                    "Bearer error=\"insufficient_user_authentication\", max_age=" + maxAge));

            UpstreamChallenge.InsufficientUserAuthentication challenge = assertInstanceOf(
                    UpstreamChallenge.InsufficientUserAuthentication.class, parsed);
            assertEquals(Optional.of(Integer.parseInt(maxAge)), challenge.challenge().getMaxAge());
        }

        @ParameterizedTest(name = "max_age={0} is None")
        @ValueSource(strings = {"-1", "1000000000", "2147483647"})
        @DisplayName("a max_age the engine reads but the step-up endpoint refuses is None, so it is relayed")
        void shouldRefuseAMaxAgeOutsideTheStepUpBound(String maxAge) {
            assertNone(UpstreamChallenge.parse(UNAUTHORIZED, List.of(
                            "Bearer error=\"insufficient_user_authentication\", acr_values=\"" + ACR + "\", max_age=" + maxAge)),
                    "a step_up_url carrying this max_age would be refused by the gateway's own endpoint");
        }

        @Test
        @DisplayName("an acr_values at the bound is carried to the step-up")
        void shouldKeepAnAcrValuesAtTheBound() {
            String acrValues = "u".repeat(UpstreamChallenge.InsufficientUserAuthentication.MAX_ACR_VALUES_LENGTH);

            UpstreamChallenge parsed = UpstreamChallenge.parse(UNAUTHORIZED, List.of(
                    "Bearer error=\"insufficient_user_authentication\", acr_values=\"" + acrValues + "\""));

            UpstreamChallenge.InsufficientUserAuthentication challenge = assertInstanceOf(
                    UpstreamChallenge.InsufficientUserAuthentication.class, parsed);
            assertEquals(Optional.of(acrValues), challenge.challenge().getAcrValues());
        }

        @Test
        @DisplayName("an acr_values one character over the bound is None, so it is relayed")
        void shouldRefuseAnAcrValuesOverTheBound() {
            String acrValues = "u".repeat(UpstreamChallenge.InsufficientUserAuthentication.MAX_ACR_VALUES_LENGTH + 1);

            assertNone(UpstreamChallenge.parse(UNAUTHORIZED, List.of(
                            "Bearer error=\"insufficient_user_authentication\", acr_values=\"" + acrValues + "\"")),
                    "a step_up_url carrying this acr_values could exceed the gateway's own request-line limit");
        }

        @Test
        @DisplayName("an insufficient_user_authentication challenge answered 403 instead of 401 is None")
        void shouldRefuseUserAuthenticationChallengeOn403() {
            assertNone(UpstreamChallenge.parse(FORBIDDEN,
                            List.of("Bearer error=\"insufficient_user_authentication\", acr_values=\"" + ACR + "\"")),
                    "RFC 9470 answers insufficient_user_authentication with 401");
        }
    }

    @Nested
    @DisplayName("everything else is None and never throws")
    class Other {

        @Test
        @DisplayName("an absent header")
        void shouldAnswerNoneForAbsentHeader() {
            assertAll("no WWW-Authenticate line",
                    () -> assertNone(UpstreamChallenge.parse(FORBIDDEN, List.of()), "a 403 without a challenge"),
                    () -> assertNone(UpstreamChallenge.parse(UNAUTHORIZED, List.of()), "a 401 without a challenge"));
        }

        @Test
        @DisplayName("a non-Bearer scheme alone")
        void shouldAnswerNoneForNonBearerScheme() {
            assertNone(UpstreamChallenge.parse(UNAUTHORIZED, List.of("Basic realm=\"api\"")),
                    "no Bearer challenge is present");
        }

        @Test
        @DisplayName("another error value")
        void shouldAnswerNoneForAnotherError() {
            assertNone(UpstreamChallenge.parse(UNAUTHORIZED, List.of("Bearer error=\"invalid_token\"")),
                    "an invalid_token challenge is no step-up challenge");
        }

        @Test
        @DisplayName("a Bearer challenge without an error")
        void shouldAnswerNoneForBearerWithoutError() {
            assertNone(UpstreamChallenge.parse(UNAUTHORIZED, List.of("Bearer realm=\"api\"")),
                    "an ordinary Bearer challenge is no step-up challenge");
        }

        @Test
        @DisplayName("a step-up challenge on a status that is neither 401 nor 403")
        void shouldAnswerNoneForAnotherStatus() {
            assertNone(UpstreamChallenge.parse(200, List.of(scopeChallenge("orders"))),
                    "a challenge header on a success answer is not acted on");
        }

        @ParameterizedTest(name = "\"{0}\"")
        @ValueSource(strings = {"", "   ", ",,,", "=", "\"", "Bearer =", "Bearer error=\"insufficient_scope",
                "Bearer error=\"insufficient_scope\", scope=\"orders\\", "scope=\"orders\"",
                "Bearer error=\"insufficient_scope\", scope=\"or\"ders\"", "Bearer abc==",
                "Bearer error=\"insufficient_scope\", scope"})
        @DisplayName("malformed header text is None and never throws")
        void shouldNeverThrowOnMalformedInput(String header) {
            UpstreamChallenge parsed = assertDoesNotThrow(() -> UpstreamChallenge.parse(FORBIDDEN, List.of(header)));

            assertNone(parsed, "header text the parser cannot read is relayed as it would be without the leg");
        }
    }

    @Nested
    @DisplayName("InsufficientScope construction")
    class InsufficientScopeConstruction {

        @Test
        @DisplayName("refuses an empty scope set")
        void shouldRefuseEmptySet() {
            Set<String> empty = Set.of();

            assertThrows(IllegalArgumentException.class, () -> new UpstreamChallenge.InsufficientScope(empty));
        }

        @Test
        @DisplayName("keeps an unmodifiable copy in the given order")
        void shouldKeepUnmodifiableOrderedCopy() {
            Set<String> source = new LinkedHashSet<>(List.of("orders", "profile"));

            UpstreamChallenge.InsufficientScope scope = new UpstreamChallenge.InsufficientScope(source);
            source.add("openid");
            Set<String> scopes = scope.scopes();

            assertAll("an independent, unmodifiable, ordered copy",
                    () -> assertEquals(List.of("orders", "profile"), List.copyOf(scopes)),
                    () -> assertThrows(UnsupportedOperationException.class, () -> scopes.add("openid")));
        }

        @Test
        @DisplayName("of() reads a valid value and refuses an invalid one")
        void shouldReadThroughOf() {
            assertAll("the factory",
                    () -> assertEquals(Optional.of(List.of("orders")),
                            UpstreamChallenge.InsufficientScope.of("orders").map(s -> List.copyOf(s.scopes()))),
                    () -> assertEquals(Optional.empty(), UpstreamChallenge.InsufficientScope.of("or ders ")));
        }
    }
}
