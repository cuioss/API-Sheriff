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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;


import de.cuioss.sheriff.token.client.flow.StepUpChallengeParser;
import de.cuioss.sheriff.token.client.flow.StepUpChallengeParser.StepUpChallenge;
import org.jspecify.annotations.Nullable;

/**
 * The result of reading an upstream answer for a step-up challenge: the upstream status together with
 * every {@code WWW-Authenticate} line it sent, classified into one of three outcomes.
 * <ul>
 *   <li>{@link InsufficientScope} — a {@code 403} carrying a {@code Bearer} challenge with
 *       {@code error="insufficient_scope"} (RFC 6750 §3.1) and a {@code scope} parameter whose tokens
 *       all pass the RFC 6749 {@code scope-token} grammar within the fixed bounds
 *       ({@value InsufficientScope#MAX_TOKENS} tokens of at most {@value InsufficientScope#MAX_TOKEN_LENGTH}
 *       characters each);</li>
 *   <li>{@link InsufficientUserAuthentication} — a {@code 401} carrying a {@code Bearer} challenge with
 *       {@code error="insufficient_user_authentication"} (RFC 9470). The {@code acr_values} /
 *       {@code max_age} grammar is the engine's own {@link StepUpChallengeParser}: this type only
 *       recognises the challenge and hands it over, it defines no second grammar. The bounds it adds
 *       are on {@code max_age} and {@code acr_values}, which must be ones the step-up endpoint accepts
 *       back ({@value InsufficientUserAuthentication#MAX_AGE_MAX_VALUE} at most and never negative;
 *       {@value InsufficientUserAuthentication#MAX_ACR_VALUES_LENGTH} characters at most);</li>
 *   <li>{@link None} — everything else: another status, another or no {@code error}, a challenge kind
 *       answered with the status of the other kind, malformed or over-bound parameters, a header line
 *       that does not parse, or several {@code Bearer} challenges that do not all carry the same
 *       parameters.</li>
 * </ul>
 * <p>
 * <strong>The grammar read.</strong> Each header line is the RFC 9110 §11.6.1 list of challenges: an
 * auth scheme, then comma-separated {@code name=value} parameters whose value is a token or a quoted
 * string. Scheme and parameter names are compared case-insensitively, parameter values exactly. Only
 * {@code Bearer} challenges are classified; a challenge of another scheme on the same or another line is
 * skipped. A {@code Bearer} challenge that repeats a parameter, carries a {@code token68} or a parameter
 * that does not parse classifies as {@link None}.
 * <p>
 * <strong>Untrusted input.</strong> The header text comes from the upstream, so {@link #parse} never
 * throws on it: anything it cannot read is {@link None}, and the request is relayed as it would be without
 * the step-up leg. The scope tokens of an {@link InsufficientScope} are upstream text that passed the
 * grammar and the bounds, and nothing else of the header is retained.
 * <p>
 * Immutable and thread-safe.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public sealed interface UpstreamChallenge {

    /**
     * Classifies an upstream answer.
     *
     * @param status          the upstream response status
     * @param wwwAuthenticate every {@code WWW-Authenticate} value of the upstream response, one entry per
     *                        header line, in the order received; empty when the header is absent
     * @return the classified challenge, {@link None} when the answer carries no step-up challenge this
     *         type recognises
     */
    static UpstreamChallenge parse(int status, List<String> wwwAuthenticate) {
        Objects.requireNonNull(wwwAuthenticate, "wwwAuthenticate");
        List<Map<String, String>> bearerChallenges = new ArrayList<>();
        for (String line : wwwAuthenticate) {
            if (!collectBearerChallenges(line, bearerChallenges)) {
                return None.INSTANCE;
            }
        }
        if (bearerChallenges.isEmpty()) {
            return None.INSTANCE;
        }
        Map<String, String> first = bearerChallenges.getFirst();
        if (bearerChallenges.stream().anyMatch(other -> !other.equals(first))) {
            return None.INSTANCE;
        }
        return classify(status, first);
    }

    /**
     * An RFC 6750 {@code insufficient_scope} challenge answered {@code 403}, naming the scopes the
     * upstream demands.
     *
     * @param scopes the demanded scope tokens, in the order the upstream named them, never empty
     * @author API Sheriff Team
     * @since 1.0
     */
    record InsufficientScope(Set<String> scopes) implements UpstreamChallenge {

        /** The {@code error} value of the RFC 6750 §3.1 scope challenge. */
        public static final String ERROR = "insufficient_scope";

        /** The status the scope challenge is recognised with. */
        public static final int STATUS = 403;

        /** The most scope tokens a challenge may name before it is ignored. */
        public static final int MAX_TOKENS = 8;

        /** The longest scope token, in characters, a challenge may name before it is ignored. */
        public static final int MAX_TOKEN_LENGTH = 128;

        /**
         * Copies the scopes into an unmodifiable set that keeps their order.
         *
         * @throws IllegalArgumentException when {@code scopes} is empty
         */
        public InsufficientScope {
            Objects.requireNonNull(scopes, "scopes");
            if (scopes.isEmpty()) {
                throw new IllegalArgumentException("an insufficient_scope challenge names at least one scope");
            }
            scopes = Collections.unmodifiableSequencedSet(new LinkedHashSet<>(scopes));
        }

        /**
         * Reads a {@code scope} parameter value under the RFC 6749 §3.3 grammar
         * ({@code scope-token *( SP scope-token )}, {@code scope-token = 1*( %x21 / %x23-5B / %x5D-7E )})
         * and the fixed bounds of this type.
         *
         * @param scope the raw parameter value, already unquoted
         * @return the challenge naming those tokens; empty when the value is empty, carries a character
         *         outside the grammar, an empty token (a leading, trailing or doubled space), more than
         *         {@value #MAX_TOKENS} tokens or a token longer than {@value #MAX_TOKEN_LENGTH} characters
         */
        public static Optional<InsufficientScope> of(String scope) {
            Objects.requireNonNull(scope, "scope");
            String[] tokens = scope.split(" ", -1);
            if (scope.isEmpty() || tokens.length > MAX_TOKENS) {
                return Optional.empty();
            }
            Set<String> scopes = new LinkedHashSet<>();
            for (String token : tokens) {
                if (!isScopeToken(token)) {
                    return Optional.empty();
                }
                scopes.add(token);
            }
            return Optional.of(new InsufficientScope(scopes));
        }

        private static boolean isScopeToken(String token) {
            if (token.isEmpty() || token.length() > MAX_TOKEN_LENGTH) {
                return false;
            }
            return token.chars().allMatch(c -> c == 0x21 || (c >= 0x23 && c <= 0x5B) || (c >= 0x5D && c <= 0x7E));
        }
    }

    /**
     * An RFC 9470 {@code insufficient_user_authentication} challenge answered {@code 401}, parsed by the
     * engine.
     *
     * @param challenge the engine's reading of the challenge's {@code acr_values} / {@code max_age}
     * @author API Sheriff Team
     * @since 1.0
     */
    record InsufficientUserAuthentication(StepUpChallenge challenge) implements UpstreamChallenge {

        /** The {@code error} value of the RFC 9470 step-up challenge. */
        public static final String ERROR = "insufficient_user_authentication";

        /** The status the step-up challenge is recognised with. */
        public static final int STATUS = 401;

        /**
         * The largest {@code max_age} a challenge may name: the largest plain decimal of nine digits, the
         * bound the step-up endpoint re-checks the {@code step_up_url} parameter with.
         */
        public static final int MAX_AGE_MAX_VALUE = 999_999_999;

        /**
         * The longest {@code acr_values} a challenge may name, in characters. The value is written
         * percent-encoded into the {@code step_up_url}: three characters for an ASCII character that needs
         * encoding, and six for a character read from a non-ASCII header byte (two UTF-8 bytes), so at most
         * six times this bound. The bound keeps that link far below the edge's request-line limit; without
         * it a challenge that fits the upstream response header could only be answered with a link the
         * gateway's own listener refuses.
         */
        public static final int MAX_ACR_VALUES_LENGTH = 1024;

        /**
         * @throws NullPointerException when {@code challenge} is {@code null}
         */
        public InsufficientUserAuthentication {
            Objects.requireNonNull(challenge, "challenge");
        }
    }

    /**
     * No step-up challenge this type recognises: the upstream answer is relayed as it is.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    record None() implements UpstreamChallenge {

        /** The one instance; the record carries no state. */
        public static final None INSTANCE = new None();
    }

    /**
     * Classifies one {@code Bearer} challenge by its {@code error} parameter and the status it was sent
     * with.
     */
    private static UpstreamChallenge classify(int status, Map<String, String> parameters) {
        String error = parameters.get("error");
        String scope = parameters.get("scope");
        if (InsufficientScope.ERROR.equals(error) && status == InsufficientScope.STATUS && scope != null) {
            return InsufficientScope.of(scope).map(UpstreamChallenge.class::cast).orElse(None.INSTANCE);
        }
        if (InsufficientUserAuthentication.ERROR.equals(error) && status == InsufficientUserAuthentication.STATUS) {
            return new StepUpChallengeParser().parse(render(parameters))
                    .filter(UpstreamChallenge::withinStepUpBounds)
                    .map(InsufficientUserAuthentication::new)
                    .map(UpstreamChallenge.class::cast)
                    .orElse(None.INSTANCE);
        }
        return None.INSTANCE;
    }

    /**
     * Whether the challenge's {@code max_age} and {@code acr_values}, when it names them, are ones the
     * step-up endpoint accepts back: a {@code max_age} that is a non-negative integer of at most
     * {@value InsufficientUserAuthentication#MAX_AGE_MAX_VALUE}, the largest plain decimal of nine digits,
     * and an {@code acr_values} of at most {@value InsufficientUserAuthentication#MAX_ACR_VALUES_LENGTH}
     * characters. The engine's parser also reads a negative {@code max_age}, one of ten digits and an
     * {@code acr_values} of any length, and the leg writes both into the {@code step_up_url} the endpoint
     * re-checks, so a challenge outside the bounds could only be answered with a link the gateway itself
     * refuses. It is not a challenge this type acts on, so it classifies as {@link None} and the upstream
     * answer is relayed as it is.
     */
    private static boolean withinStepUpBounds(StepUpChallenge challenge) {
        boolean maxAgeInBounds = challenge.getMaxAge()
                .map(maxAge -> maxAge >= 0 && maxAge <= InsufficientUserAuthentication.MAX_AGE_MAX_VALUE)
                .orElse(true);
        boolean acrValuesInBounds = challenge.getAcrValues()
                .map(acr -> acr.length() <= InsufficientUserAuthentication.MAX_ACR_VALUES_LENGTH)
                .orElse(true);
        return maxAgeInBounds && acrValuesInBounds;
    }

    /**
     * Renders a parsed {@code Bearer} challenge back into one header value for the engine's RFC 9470
     * parser, so it reads the parameters this type isolated from the line and no challenge of another
     * scheme sharing that line. A token value is written as it is, any other value as a quoted string.
     */
    private static String render(Map<String, String> parameters) {
        StringBuilder rendered = new StringBuilder("Bearer ");
        String separator = "";
        for (Map.Entry<String, String> parameter : parameters.entrySet()) {
            rendered.append(separator).append(parameter.getKey()).append('=');
            String value = parameter.getValue();
            if (isToken(value)) {
                rendered.append(value);
            } else {
                rendered.append('"');
                value.chars().forEach(c -> {
                    if (c == '"' || c == '\\') {
                        rendered.append('\\');
                    }
                    rendered.append((char) c);
                });
                rendered.append('"');
            }
            separator = ", ";
        }
        return rendered.toString();
    }

    /**
     * Reads one header line and adds the parameters of each {@code Bearer} challenge on it — names
     * lower-cased, values unquoted — to {@code bearerChallenges}. A malformed {@code Bearer} challenge is
     * added as a parameter map holding no {@code error}, so it classifies as {@link None} and disagrees
     * with every well-formed one.
     *
     * @return {@code false} when the line does not parse as a list of challenges at all — an element
     *         that is neither a scheme nor a parameter, a parameter ahead of the first scheme, or an
     *         unclosed quoted string
     */
    private static boolean collectBearerChallenges(String line, List<Map<String, String>> bearerChallenges) {
        List<String> elements = listElements(line);
        if (elements == null) {
            return false;
        }
        boolean inChallenge = false;
        @Nullable Map<String, String> current = null;
        for (String element : elements) {
            String scheme = schemeOf(element);
            if (scheme != null) {
                inChallenge = true;
                current = "bearer".equals(scheme.toLowerCase(Locale.ROOT)) ? new LinkedHashMap<>() : null;
                if (current != null) {
                    bearerChallenges.add(current);
                    readParameter(current, element.substring(scheme.length()).strip());
                }
            } else if (inChallenge && isParameter(element)) {
                readParameter(current, element);
            } else {
                return false;
            }
        }
        return true;
    }

    /**
     * Reads one {@code name=value} parameter into the challenge it belongs to. The parameters of a
     * challenge of another scheme ({@code challenge == null}) are skipped. A parameter that does not
     * parse, or repeats a name, marks the challenge malformed.
     */
    private static void readParameter(@Nullable Map<String, String> challenge, String element) {
        if (challenge == null || element.isEmpty()) {
            return;
        }
        int equals = element.indexOf('=');
        String name = equals < 0 ? "" : element.substring(0, equals).strip().toLowerCase(Locale.ROOT);
        String value = equals < 0 ? null : unquote(element.substring(equals + 1).strip());
        if (!isToken(name) || value == null || challenge.containsKey(name) || challenge.containsKey("")) {
            markMalformed(challenge);
            return;
        }
        challenge.put(name, value);
    }

    /**
     * Replaces the parameters of a malformed challenge with the one marker entry, so it carries no
     * {@code error} and never equals a well-formed challenge.
     */
    private static void markMalformed(Map<String, String> challenge) {
        challenge.clear();
        challenge.put("", "");
    }

    /**
     * @return the auth scheme an element opens a challenge with — a token followed by the end of the
     *         element or by whitespace that is not followed by {@code =} — or {@code null} when the
     *         element is a parameter of the current challenge
     */
    private static @Nullable String schemeOf(String element) {
        int end = 0;
        while (end < element.length() && isTokenChar(element.charAt(end))) {
            end++;
        }
        if (end == 0) {
            return null;
        }
        if (end == element.length()) {
            return element;
        }
        if (!Character.isWhitespace(element.charAt(end)) || element.substring(end).strip().startsWith("=")) {
            return null;
        }
        return element.substring(0, end);
    }

    /** @return whether an element reads as {@code token BWS "=" ...} */
    private static boolean isParameter(String element) {
        int equals = element.indexOf('=');
        return equals > 0 && isToken(element.substring(0, equals).strip());
    }

    /**
     * Splits a header line at the commas outside quoted strings, stripping each element and dropping
     * the empty ones (RFC 9110 §5.6.1).
     *
     * @return the elements, or {@code null} when a quoted string is not closed
     */
    private static @Nullable List<String> listElements(String line) {
        List<String> elements = new ArrayList<>();
        StringBuilder element = new StringBuilder();
        boolean quoted = false;
        boolean escaped = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (escaped) {
                escaped = false;
            } else if (quoted && c == '\\') {
                escaped = true;
            } else if (c == '"') {
                quoted = !quoted;
            } else if (c == ',' && !quoted) {
                addElement(elements, element);
                continue;
            }
            element.append(c);
        }
        // An escape is only ever opened inside a quoted string, so an unfinished escape leaves that string
        // unclosed: the quoted flag alone covers both.
        if (quoted) {
            return null;
        }
        addElement(elements, element);
        return elements;
    }

    private static void addElement(List<String> elements, StringBuilder element) {
        String stripped = element.toString().strip();
        if (!stripped.isEmpty()) {
            elements.add(stripped);
        }
        element.setLength(0);
    }

    /**
     * @return the value of a token or a quoted string with its escapes resolved, or {@code null} when
     *         the text is neither
     */
    private static @Nullable String unquote(String value) {
        if (isToken(value)) {
            return value;
        }
        if (value.length() < 2 || value.charAt(0) != '"' || value.charAt(value.length() - 1) != '"') {
            return null;
        }
        StringBuilder unquoted = new StringBuilder();
        boolean escaped = false;
        for (int i = 1; i < value.length() - 1; i++) {
            char c = value.charAt(i);
            if (!escaped && c == '"') {
                return null;
            }
            escaped = !escaped && c == '\\';
            if (!escaped) {
                unquoted.append(c);
            }
        }
        return escaped ? null : unquoted.toString();
    }

    private static boolean isToken(String text) {
        return !text.isEmpty() && text.chars().allMatch(c -> isTokenChar((char) c));
    }

    /** @return whether a character is an RFC 9110 {@code tchar} */
    private static boolean isTokenChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                || "!#$%&'*+-.^_`|~".indexOf(c) >= 0;
    }
}
