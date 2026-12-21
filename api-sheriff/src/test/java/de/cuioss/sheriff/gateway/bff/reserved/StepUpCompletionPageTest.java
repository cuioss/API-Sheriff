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

import static org.junit.jupiter.api.Assertions.*;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


import de.cuioss.sheriff.gateway.bff.reserved.StepUpCompletionPage.Outcome;
import de.cuioss.sheriff.gateway.bff.reserved.StepUpCompletionPage.Page;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Tests for {@link StepUpCompletionPage}: the fixed page an upstream-signalled step-up lands on. Every
 * rendering carries a fresh 128-bit nonce that the {@code Content-Security-Policy} and the one inline
 * script share, the script posts one of the two fixed outcome literals to the gateway's own origin, and
 * the page carries nothing but its fixed text.
 * <p>
 * The literals here are the contract: the exact header set, the exact policy and the exact message
 * shape are what a browser and the single-page application consume, so they are asserted verbatim.
 */
@DisplayName("StepUpCompletionPage — fixed opener page with a per-response nonce")
class StepUpCompletionPageTest {

    private static final String GATEWAY_ORIGIN = "https://gw.example.com";
    private static final Pattern SCRIPT_NONCE = Pattern.compile("<script nonce=\"([^\"]+)\">");

    private final StepUpCompletionPage page = new StepUpCompletionPage(GATEWAY_ORIGIN);

    private static String scriptNonce(Page rendered) {
        Matcher matcher = SCRIPT_NONCE.matcher(rendered.body());
        assertTrue(matcher.find(), "the page carries exactly one nonce-bearing script: " + rendered.body());
        String nonce = matcher.group(1);
        assertFalse(matcher.find(), "the page carries one script only");
        return nonce;
    }

    @Nested
    @DisplayName("Headers")
    class Headers {

        @ParameterizedTest(name = "the {0} page carries exactly the fixed header set")
        @EnumSource(Outcome.class)
        @DisplayName("Should answer the fixed header set, the policy naming this rendering's nonce")
        void shouldAnswerTheFixedHeaderSet(Outcome outcome) {
            Page rendered = page.render(outcome);
            String nonce = scriptNonce(rendered);

            Map<String, String> expected = new LinkedHashMap<>();
            expected.put("Content-Type", "text/html; charset=utf-8");
            expected.put("Cache-Control", "no-store");
            expected.put("Content-Security-Policy", "default-src 'none'; script-src 'nonce-" + nonce
                    + "'; base-uri 'none'; form-action 'none'; frame-ancestors 'self'");
            expected.put("X-Frame-Options", "SAMEORIGIN");
            expected.put("Referrer-Policy", "no-referrer");
            assertEquals(expected, rendered.headers(), "the exact header set");
            assertEquals(List.copyOf(expected.keySet()), List.copyOf(rendered.headers().keySet()),
                    "the headers in emission order");
        }

        @Test
        @DisplayName("Should hand out headers the caller cannot modify")
        void shouldHandOutUnmodifiableHeaders() {
            Map<String, String> headers = page.render(Outcome.COMPLETED).headers();

            assertThrows(UnsupportedOperationException.class, () -> headers.put("X-Frame-Options", "DENY"));
        }
    }

    @Nested
    @DisplayName("Nonce")
    class Nonce {

        @Test
        @DisplayName("Should draw a 128-bit nonce for each rendering")
        void shouldDrawA128BitNonce() {
            byte[] decoded = Base64.getDecoder().decode(scriptNonce(page.render(Outcome.COMPLETED)));

            assertEquals(16, decoded.length, "128 bits of nonce");
        }

        @Test
        @DisplayName("Should draw a different nonce for every rendering, in the policy and the script alike")
        void shouldDrawAFreshNoncePerRendering() {
            Page first = page.render(Outcome.COMPLETED);
            Page second = page.render(Outcome.COMPLETED);

            String firstNonce = scriptNonce(first);
            String secondNonce = scriptNonce(second);
            assertNotEquals(firstNonce, secondNonce, "a nonce is never reused across responses");
            assertTrue(first.headers().get("Content-Security-Policy").contains("'nonce-" + firstNonce + "'"));
            assertTrue(second.headers().get("Content-Security-Policy").contains("'nonce-" + secondNonce + "'"));
        }
    }

    @Nested
    @DisplayName("Message")
    class Message {

        @Test
        @DisplayName("Should post the completed literal to the gateway origin")
        void shouldPostCompletedToTheGatewayOrigin() {
            String body = page.render(Outcome.COMPLETED).body();

            assertTrue(body.contains("target.postMessage({\"type\": \"api-sheriff-step-up\", "
                    + "\"outcome\": \"completed\"}, \"https://gw.example.com\");"), body);
        }

        @Test
        @DisplayName("Should post the refused literal to the gateway origin")
        void shouldPostRefusedToTheGatewayOrigin() {
            String body = page.render(Outcome.REFUSED).body();

            assertTrue(body.contains("target.postMessage({\"type\": \"api-sheriff-step-up\", "
                    + "\"outcome\": \"refused\"}, \"https://gw.example.com\");"), body);
        }

        @Test
        @DisplayName("Should fix the outcome literals the application recognises")
        void shouldFixTheOutcomeLiterals() {
            assertEquals("api-sheriff-step-up", StepUpCompletionPage.MESSAGE_TYPE);
            assertEquals("completed", Outcome.COMPLETED.literal());
            assertEquals("refused", Outcome.REFUSED.literal());
            assertEquals(200, StepUpCompletionPage.STATUS);
        }

        @Test
        @DisplayName("Should post to the opener or the parent and close only a popup")
        void shouldTargetOpenerOrParent() {
            String body = page.render(Outcome.COMPLETED).body();

            assertAll("the script's target and close",
                    () -> assertTrue(body.contains("var target = window.opener || window.parent;")),
                    () -> assertTrue(body.contains("if (target && target !== window) {"),
                            "a page opened directly posts nothing"),
                    () -> assertTrue(body.contains("if (window.opener) {\n    window.close();"),
                            "a hidden iframe is never closed by its own script"));
        }

        @Test
        @DisplayName("Should escape an origin character that could end the script literal")
        void shouldEscapeAnOriginThatCouldEndTheLiteral() {
            String body = new StepUpCompletionPage("https://gw.example.com\"</script>").render(Outcome.COMPLETED)
                    .body();

            String escapedQuote = "\\" + "u0022";
            String escapedLess = "\\" + "u003c";
            String escapedGreater = "\\" + "u003e";
            assertTrue(body.contains("\"https://gw.example.com" + escapedQuote + escapedLess + "/script"
                    + escapedGreater + "\""), body);
            assertEquals(1, body.split("</script>", -1).length - 1, "the origin cannot close the script element");
        }
    }

    @Nested
    @DisplayName("Reflection")
    class Reflection {

        @ParameterizedTest(name = "the {0} page is identical for every rendering but its nonce")
        @EnumSource(Outcome.class)
        @DisplayName("Should render a body fixed by the outcome alone, reflecting no request text")
        void shouldRenderAFixedBody(Outcome outcome) {
            Page first = page.render(outcome);
            Page second = page.render(outcome);

            assertEquals(first.body().replace(scriptNonce(first), "NONCE"),
                    second.body().replace(scriptNonce(second), "NONCE"),
                    "the page has no input but the outcome, so it can reflect nothing a request carried");
        }

        @Test
        @DisplayName("Should keep the body and its nonce out of the string form")
        void shouldRedactTheStringForm() {
            Page rendered = page.render(Outcome.COMPLETED);

            String text = rendered.toString();
            assertFalse(text.contains(scriptNonce(rendered)), "the nonce never reaches a log line: " + text);
            assertFalse(text.contains("<script"), "the body never reaches a log line: " + text);
        }
    }

    @Nested
    @DisplayName("Argument contract")
    class ArgumentContract {

        @Test
        @DisplayName("Should reject an absent origin, outcome, body or header map")
        void shouldRejectAbsentArguments() {
            assertThrows(NullPointerException.class, () -> new StepUpCompletionPage(null));
            assertThrows(NullPointerException.class, () -> page.render(null));
            assertThrows(NullPointerException.class, () -> new Page(null, Map.of()));
            assertThrows(NullPointerException.class, () -> new Page("body", null));
        }
    }
}
