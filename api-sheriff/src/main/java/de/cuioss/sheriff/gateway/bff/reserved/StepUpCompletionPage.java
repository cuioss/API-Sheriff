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
package de.cuioss.sheriff.gateway.bff.reserved;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * The gateway-authored page an upstream-signalled step-up lands on: a fixed HTML body whose one inline
 * script reports the outcome to the window that opened the step-up, then closes a popup. The single-page
 * application opens the {@code step_up_url} of a {@code 403} problem in a popup or a hidden iframe, the
 * identity provider's answer returns to the callback, and the callback answers this page instead of a
 * redirect — so the application learns the outcome without navigating away and retries its request.
 * <p>
 * <strong>The message.</strong> The script posts
 * {@code {"type":"api-sheriff-step-up","outcome":"completed"}} or {@code "refused"} to
 * {@code window.opener || window.parent}, naming the gateway's own origin as the target origin, so a
 * window of any other origin is never handed the message. The outcome is one of the two fixed literals
 * of {@link Outcome}; the page reflects no request text, no identity-provider text and no token.
 * <p>
 * <strong>The headers.</strong> Every rendering carries a fresh 128-bit nonce, and the page's
 * {@code Content-Security-Policy} admits that nonce and nothing else:
 * {@code default-src 'none'; script-src 'nonce-…'; base-uri 'none'; form-action 'none'; frame-ancestors 'self'}.
 * {@code frame-ancestors 'self'} lets a same-origin hidden iframe host the page while no other origin can
 * frame it, and {@code X-Frame-Options: SAMEORIGIN} says the same to a user agent that predates
 * {@code frame-ancestors}. The edge writes these over the gateway's {@code security_headers} for this one
 * response, so a configured {@code frame_deny} cannot stop the iframe case. The page is
 * {@code no-store} and {@code no-referrer}.
 * <p>
 * <strong>The nonce generator is held by the instance</strong>, never by a static field: the runtime
 * producer builds the page when it assembles the session runtime, so the generator is seeded at run
 * time and the native image needs no run-time initialisation entry for this class.
 * <p>
 * <strong>Thread safety.</strong> Thread-safe: the instance holds the immutable origin literal and a
 * {@link SecureRandom}, which is safe for concurrent use.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class StepUpCompletionPage {

    /** The status every rendering is answered with. */
    public static final int STATUS = 200;

    /** The {@code type} member of the posted message, fixed so the application can recognise it. */
    public static final String MESSAGE_TYPE = "api-sheriff-step-up";

    private static final int NONCE_BYTES = 16;

    /** Characters a configured origin may carry into the script literal unescaped. */
    private static final String SAFE_ORIGIN_PUNCTUATION = ":/.-[]";

    private static final String PAGE = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
            <meta charset="utf-8">
            <title>Step-up</title>
            </head>
            <body>
            <p>%s</p>
            <script nonce="%s">
            (function () {
              var target = window.opener || window.parent;
              if (target && target !== window) {
                target.postMessage({"type": "%s", "outcome": "%s"}, "%s");
              }
              if (window.opener) {
                window.close();
              }
            })();
            </script>
            </body>
            </html>
            """;

    private final SecureRandom nonceSource = new SecureRandom();
    private final String targetOrigin;

    /**
     * Builds the page for one gateway.
     *
     * @param gatewayOrigin the gateway's own origin (the origin of {@code oidc.redirect_uri}) — the only
     *                      origin the posted message is delivered to
     */
    public StepUpCompletionPage(String gatewayOrigin) {
        this.targetOrigin = scriptLiteral(Objects.requireNonNull(gatewayOrigin, "gatewayOrigin"));
    }

    /**
     * Renders the page for an outcome, with a nonce drawn for this rendering alone.
     *
     * @param outcome the outcome the page reports to its opener
     * @return the body and the fixed headers, the {@code Content-Security-Policy} naming this rendering's
     *         nonce
     */
    public Page render(Outcome outcome) {
        Objects.requireNonNull(outcome, "outcome");
        byte[] bytes = new byte[NONCE_BYTES];
        nonceSource.nextBytes(bytes);
        String nonce = Base64.getEncoder().encodeToString(bytes);
        String body = PAGE.formatted(outcome.text(), nonce, MESSAGE_TYPE, outcome.literal(), targetOrigin);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "text/html; charset=utf-8");
        headers.put("Cache-Control", "no-store");
        headers.put("Content-Security-Policy", "default-src 'none'; script-src 'nonce-" + nonce
                + "'; base-uri 'none'; form-action 'none'; frame-ancestors 'self'");
        headers.put("X-Frame-Options", "SAMEORIGIN");
        headers.put("Referrer-Policy", "no-referrer");
        return new Page(body, headers);
    }

    /**
     * Renders the configured origin as the body of a script string literal: letters, digits and the
     * punctuation an origin is made of pass unchanged, every other character is written as the
     * four-hex-digit JavaScript escape of its UTF-16 code unit, so no origin value can end the literal or
     * the script element.
     */
    private static String scriptLiteral(String origin) {
        StringBuilder literal = new StringBuilder(origin.length());
        for (int i = 0; i < origin.length(); i++) {
            char c = origin.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || SAFE_ORIGIN_PUNCTUATION.indexOf(c) >= 0) {
                literal.append(c);
            } else {
                literal.append(String.format("\\u%04x", (int) c));
            }
        }
        return literal.toString();
    }

    /**
     * The outcome the page reports to its opener.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    public enum Outcome {

        /** The step-up was merged into the live session; the application retries its request. */
        COMPLETED("completed", "Step-up complete. You can close this window."),

        /** The step-up was refused or could not start; the live session is unchanged. */
        REFUSED("refused", "Step-up was not completed. You can close this window.");

        private final String literal;
        private final String text;

        Outcome(String literal, String text) {
            this.literal = literal;
            this.text = text;
        }

        /**
         * @return the fixed {@code outcome} member value of the posted message
         */
        public String literal() {
            return literal;
        }

        /**
         * @return the fixed sentence the page shows
         */
        String text() {
            return text;
        }
    }

    /**
     * One rendering of the page: the HTML body and the fixed headers the edge writes with it.
     *
     * @param body    the HTML body
     * @param headers the response headers, in emission order
     * @author API Sheriff Team
     * @since 1.0
     */
    public record Page(String body, Map<String, String> headers) {

        /**
         * Canonical constructor rejecting an absent body and copying the headers in order.
         *
         * @throws NullPointerException when a component is {@code null}
         */
        public Page {
            Objects.requireNonNull(body, "body");
            headers = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(headers, "headers")));
        }

        /**
         * Overridden so the body and its nonce never reach a log line.
         *
         * @return the header names only
         */
        @Override
        public String toString() {
            return "StepUpCompletionPage.Page[headerNames=" + headers.keySet() + "]";
        }
    }
}
