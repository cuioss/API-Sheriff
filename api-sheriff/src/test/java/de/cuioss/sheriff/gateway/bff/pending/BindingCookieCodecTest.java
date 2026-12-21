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
package de.cuioss.sheriff.gateway.bff.pending;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.List;


import de.cuioss.sheriff.gateway.bff.pending.BindingCookieCodec.Binding;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link BindingCookieCodec}: the {@code __Host-} hardening of the emitted
 * {@code Set-Cookie} header, the clearing form, the bounded set of binding slots a browser can hold one
 * proof per in-flight flow in, the choice of the slot a new flow is bound in, and the request-header parse
 * that reads back every bound record id (returning nothing whenever no binding cookie is present or every
 * one is empty-valued — the request-side half of the cross-browser callback rejection).
 */
class BindingCookieCodecTest {

    private final BindingCookieCodec codec = new BindingCookieCodec(Duration.ofMinutes(5));

    @Nested
    @DisplayName("Set-Cookie hardening")
    class SetCookie {

        @Test
        @DisplayName("Should emit a __Host- prefixed, Secure, HttpOnly, SameSite=Lax, Path=/ cookie")
        void shouldEmitHardenedCookie() {
            String header = codec.toSetCookieHeader("record-123", null);

            assertTrue(header.startsWith("__Host-sheriff-binding=record-123"), header);
            assertTrue(header.contains("; Path=/"), header);
            assertTrue(header.contains("; Secure"), header);
            assertTrue(header.contains("; HttpOnly"), header);
            assertTrue(header.contains("; SameSite=Lax"), header);
            assertTrue(header.contains("; Max-Age=300"), header);
        }

        /**
         * A regression fence around the alternative remedy that was CONSIDERED AND REJECTED.
         * <p>
         * The gateway drives {@code response_mode=query} precisely so the OIDC callback is a
         * top-level GET navigation — the request shape a {@code SameSite=Lax} cookie IS sent on.
         * The alternative was to leave the flow on {@code response_mode=form_post} (a cross-site
         * POST, on which a Lax cookie is dropped) and relax this cookie to {@code SameSite=None}
         * instead. That would have had to permit exactly the cross-site sends this cookie exists to
         * prevent, weakening the browser-binding control itself, so it was rejected.
         * <p>
         * This test asserts the rejection is still in force, for every slot. It is deliberately expressed
         * as an explicit absence check rather than left implicit in the positive assertions: a
         * future edit that appended {@code SameSite=None} without removing {@code SameSite=Lax}
         * would still satisfy a `contains("SameSite=Lax")` assertion while shipping the weaker
         * attribute to the browser. The two directions are complementary and BOTH header forms carry
         * both: an absence check cannot see a dropped attribute, and a positive check cannot see an
         * appended one.
         */
        @ParameterizedTest(name = "slot {0}")
        @ValueSource(ints = {0, 1, 2, 3})
        @DisplayName("Should never emit SameSite=None in any slot — the rejected alternative to response_mode=query")
        void shouldNeverEmitSameSiteNone(int slot) {
            String setCookie = codec.toSetCookieHeader(slot, "record-123");
            String clearing = codec.toClearingSetCookieHeader(slot);

            assertAll("no cookie attribute is weakened to make the browser flow work",
                    () -> assertFalse(setCookie.contains("SameSite=None"),
                            "SameSite=None would permit the cross-site sends this cookie exists to block: "
                                    + setCookie),
                    () -> assertFalse(clearing.contains("SameSite=None"),
                            "the clearing form must not weaken the attribute either: " + clearing),
                    () -> assertTrue(setCookie.contains("; SameSite=Lax"),
                            "Lax is correct AND sufficient because the callback is a top-level GET: " + setCookie),
                    // The absence checks above cannot see an attribute that was DROPPED, and absent is
                    // not None: a change that removed SameSite entirely from the clearing header would
                    // satisfy every other assertion here. The set form is fenced positively, so the
                    // clearing form must be too.
                    () -> assertTrue(clearing.contains("; SameSite=Lax"),
                            "the clearing form must carry Lax positively, not merely lack None: " + clearing),
                    () -> assertTrue(setCookie.contains("; HttpOnly") && setCookie.contains("; Secure")
                            && setCookie.contains("; Path=/"), "every slot is hardened alike: " + setCookie));
        }

        @Test
        @DisplayName("Should clear only the named slot with Max-Age=0 while keeping the __Host- attributes")
        void shouldClearOnlyTheNamedSlot() {
            String header = codec.toClearingSetCookieHeader(2);

            assertTrue(header.startsWith("__Host-sheriff-binding-2=;"), header);
            assertTrue(header.contains("; Max-Age=0"), header);
            assertTrue(header.contains("; Path=/"), header);
            assertTrue(header.contains("; Secure"), header);
            assertTrue(header.contains("; HttpOnly"), header);
        }

        @ParameterizedTest(name = "slot {0}")
        @ValueSource(ints = {-1, 4, 99})
        @DisplayName("Should refuse a slot outside the fixed set")
        void shouldRefuseASlotOutsideTheSet(int slot) {
            assertThrows(IllegalArgumentException.class, () -> codec.toSetCookieHeader(slot, "record-123"));
            assertThrows(IllegalArgumentException.class, () -> codec.toClearingSetCookieHeader(slot));
        }
    }

    @Nested
    @DisplayName("The bounded slot set")
    class Slots {

        @Test
        @DisplayName("Should name a fixed set of four slots under the gateway's reserved prefix, the first the legacy name")
        void shouldNameAFixedSetOfSlots() {
            assertEquals(BindingCookieCodec.COOKIE_NAMES, List.of("__Host-sheriff-binding", "__Host-sheriff-binding-1",
                    "__Host-sheriff-binding-2", "__Host-sheriff-binding-3"));
            assertEquals(BindingCookieCodec.SLOT_COUNT, BindingCookieCodec.COOKIE_NAMES.size());
            assertEquals(BindingCookieCodec.COOKIE_NAME, BindingCookieCodec.COOKIE_NAMES.getFirst());
        }

        @Test
        @DisplayName("Should bind a flow started without any binding cookie in the first slot")
        void shouldBindTheFirstFlowInTheFirstSlot() {
            assertEquals(0, codec.freeSlot(null));
            assertEquals(0, codec.freeSlot("theme=dark"));
            assertTrue(codec.toSetCookieHeader("first", "theme=dark").startsWith("__Host-sheriff-binding=first;"));
        }

        @Test
        @DisplayName("Should bind a second flow in a slot the browser does not hold, so it never overwrites the first")
        void shouldNotOverwriteAFlowInFlight() {
            String afterFirst = "__Host-sheriff-binding=first";

            String second = codec.toSetCookieHeader("second", afterFirst);

            assertTrue(second.startsWith("__Host-sheriff-binding-1=second;"), second);
            assertEquals(2, codec.freeSlot(afterFirst + "; __Host-sheriff-binding-1=second"));
            assertEquals(1, codec.freeSlot("__Host-sheriff-binding=a; __Host-sheriff-binding-2=c"),
                    "the lowest slot the browser does not hold is taken");
        }

        @Test
        @DisplayName("Should treat an empty-valued slot as free")
        void shouldTreatAnEmptySlotAsFree() {
            assertEquals(0, codec.freeSlot("__Host-sheriff-binding=; __Host-sheriff-binding-1=b"));
        }

        @Test
        @DisplayName("Should replace the first slot once all four are held — at most four flows are bound at once")
        void shouldReplaceTheFirstSlotWhenEveryOneIsHeld() {
            String full = "__Host-sheriff-binding=a; __Host-sheriff-binding-1=b; __Host-sheriff-binding-2=c; "
                    + "__Host-sheriff-binding-3=d";

            assertEquals(0, codec.freeSlot(full));
        }

        /**
         * The pinned limit of the design: the slot is chosen from the {@code Cookie} header the start request
         * carried, so two flows started by requests that carried the same header — sent before either
         * answer reached the browser — are bound in the same slot, and the answer the browser applies last
         * replaces the other's proof. That flow's callback is then refused without consuming anything (see
         * {@code CallbackEndpointTest}).
         */
        @Test
        @DisplayName("Should bind two flows started from the same prior Cookie header in the same slot (pinned limit)")
        void shouldBindSimultaneousStartsInTheSameSlot() {
            String priorHeader = "__Host-sheriff-binding=first";

            String one = codec.toSetCookieHeader("one", priorHeader);
            String two = codec.toSetCookieHeader("two", priorHeader);

            assertEquals(one.substring(0, one.indexOf('=')), two.substring(0, two.indexOf('=')));
        }
    }

    @Nested
    @DisplayName("Reading the bound record ids")
    class ReadBindings {

        @Test
        @DisplayName("Should read the record id from a Cookie header carrying the binding cookie among others")
        void shouldReadRecordIdFromCookieHeader() {
            String cookieHeader = "other=1; __Host-sheriff-binding=abc123; last=z";
            assertEquals(List.of(new Binding(0, "abc123")), codec.readBindings(cookieHeader));
        }

        @Test
        @DisplayName("Should read every held slot in slot order")
        void shouldReadEverySlot() {
            String cookieHeader = "__Host-sheriff-binding-3=d; x=1; __Host-sheriff-binding=a; __Host-sheriff-binding-1=b";

            assertEquals(List.of(new Binding(0, "a"), new Binding(1, "b"), new Binding(3, "d")),
                    codec.readBindings(cookieHeader));
        }

        @ParameterizedTest(name = "cookie header \"{0}\" yields no binding record id")
        @ValueSource(strings = {"", "   ", "session=abc", "__Host-sheriff-binding=", "notbinding=__Host-sheriff-binding",
                "__Host-sheriff-binding-4=e", "__Host-sheriff-binding-01=e", "__Host-sheriff-binding-x=e"})
        @DisplayName("Should return nothing when no slot is present with a value")
        void shouldReturnEmptyWhenAbsentOrEmpty(String cookieHeader) {
            assertTrue(codec.readBindings(cookieHeader).isEmpty());
        }

        @Test
        @DisplayName("Should return nothing for a null Cookie header (no binding cookie sent)")
        void shouldReturnEmptyForNullHeader() {
            assertTrue(codec.readBindings(null).isEmpty());
        }
    }
}
