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

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;

import org.jspecify.annotations.Nullable;

/**
 * Encodes and reads the short-lived browser-binding cookies that tie each
 * {@link PendingAuthorizationRecord} to the browser that started it (D2b).
 * <p>
 * <strong>One proof per flow, in a bounded set of slots.</strong> A browser may have several flows in
 * flight at once — two step-ups started from popups or iframes, or a login in one tab while a step-up runs
 * in another — so the binding is not one cookie but a fixed set of {@value #SLOT_COUNT} slots:
 * {@code __Host-sheriff-binding} and {@code __Host-sheriff-binding-1} to {@code __Host-sheriff-binding-3}.
 * Each slot carries the unguessable id of one record and nothing else. A flow is bound in the lowest slot
 * the start request's {@code Cookie} header does not hold ({@link #freeSlot}), so a flow started while
 * another is in flight never overwrites the other's proof. The bound is what keeps the scheme from growing:
 * a flow started while four proofs are held replaces the proof in the first slot, whose flow is then
 * refused at its callback. A proof is held until its cookie expires with its record, so a flow that ended
 * in a login or navigation refusal, which clears no slot, still counts toward the four until then.
 * <p>
 * <strong>Limit: simultaneous starts share a slot.</strong> The slot is chosen from the header the start
 * request carried. Two starts whose requests carried the same header — both sent before either answer
 * reached the browser, as hidden iframes started in one tick can be — are bound in the same slot, and the
 * answer the browser applies last replaces the other's proof. That flow's callback is refused {@code 403}
 * and consumes nothing; the other completes.
 * <p>
 * <strong>What a callback proves.</strong> The cookies are set at redirect time and consulted at callback
 * time: a callback is honoured only for a record one of its binding cookies names <em>and</em> whose
 * {@code state} the callback returns ({@link PendingAuthorizationStore#consume}). The cookies prove every
 * record a callback can reach; the returned {@code state} only picks among them. A callback replayed in a
 * different browser (which carries no binding cookie) is rejected even with a valid {@code state}, and a
 * callback returning another flow's {@code state} consumes nothing. Each slot is cleared on its own
 * ({@link #toClearingSetCookieHeader(int)}), so completing or refusing one flow never removes another's
 * proof.
 * <p>
 * Every slot is hardened by construction: the {@code __Host-} prefix (which the browser only honours with
 * {@code Secure} + {@code Path=/} + no {@code Domain}), plus {@code HttpOnly} (no script access) and
 * {@code SameSite=Lax}. Every slot name lies under the gateway's reserved cookie prefix, so none is ever
 * forwarded to an upstream or accepted from one. The codec is framework-agnostic: it produces and parses
 * raw header values, so it carries no JAX-RS/Vert.x coupling and is unit-testable without a container.
 * <p>
 * <strong>Why {@code SameSite=Lax} is both correct and sufficient here.</strong> The gateway requests
 * every authorization request with {@code response_mode=query} (the engine's per-call
 * {@code ResponseMode.QUERY}, see {@link de.cuioss.sheriff.gateway.bff.login.ScopedEngineFlows}), so the
 * callback the IdP sends the browser to <em>is</em> a top-level GET navigation — precisely the
 * request shape a Lax cookie is sent on, while every cross-site send is still blocked. That is
 * exactly why the gateway does <strong>not</strong> need {@code SameSite=None} on these cookies:
 * {@code None} would have to be paired with the cross-site sends this cookie exists to prevent, so
 * it would weaken the browser-binding control itself. It was considered and rejected. The mode
 * choice and this attribute are one design — do not change either in isolation.
 * <p>
 * Immutable and thread-safe.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class BindingCookieCodec {

    /** The {@code __Host-}-prefixed name of the first binding slot; slot {@code n > 0} appends {@code -n}. */
    public static final String COOKIE_NAME = "__Host-sheriff-binding";

    /** How many flows one browser can hold a binding proof for at once. */
    public static final int SLOT_COUNT = 4;

    /** The name of every binding slot, in slot order; the first is {@link #COOKIE_NAME}. */
    public static final List<String> COOKIE_NAMES = IntStream.range(0, SLOT_COUNT)
            .mapToObj(slot -> slot == 0 ? COOKIE_NAME : COOKIE_NAME + "-" + slot)
            .toList();

    private static final String ATTRIBUTES = "; Path=/; Secure; HttpOnly; SameSite=Lax";

    private final Duration maxAge;

    /**
     * Creates a codec whose set-cookie output carries the given lifetime — normally
     * {@link PendingAuthorizationRecord#FIXED_TTL}, so the cookie and the record expire together.
     *
     * @param maxAge the cookie {@code Max-Age}
     */
    public BindingCookieCodec(Duration maxAge) {
        this.maxAge = Objects.requireNonNull(maxAge, "maxAge");
    }

    /**
     * Builds the {@code Set-Cookie} header value binding a new flow's {@code recordId} in the
     * {@linkplain #freeSlot free slot} of the browser that sent {@code requestCookieHeader}.
     *
     * @param recordId            the pending-authorization record id
     * @param requestCookieHeader the raw {@code Cookie} header of the request starting the flow, may be absent
     * @return the hardened {@code Set-Cookie} header value
     */
    public String toSetCookieHeader(String recordId, @Nullable String requestCookieHeader) {
        return toSetCookieHeader(freeSlot(requestCookieHeader), recordId);
    }

    /**
     * Builds the {@code Set-Cookie} header value binding {@code recordId} in the given slot — the slot a
     * re-drive of a consumed record takes over from it.
     *
     * @param slot     the binding slot, {@code 0} to {@code SLOT_COUNT - 1}
     * @param recordId the pending-authorization record id
     * @return the hardened {@code Set-Cookie} header value
     * @throws IllegalArgumentException when {@code slot} is outside the slot set
     */
    public String toSetCookieHeader(int slot, String recordId) {
        Objects.requireNonNull(recordId, "recordId");
        return "%s=%s; Max-Age=%s%s".formatted(slotName(slot), recordId, maxAge.toSeconds(), ATTRIBUTES);
    }

    /**
     * Builds the {@code Set-Cookie} header value that clears one binding slot (single-use: expire it once
     * the callback has consumed the record it named). No other slot is touched.
     *
     * @param slot the binding slot, {@code 0} to {@code SLOT_COUNT - 1}
     * @return the clearing {@code Set-Cookie} header value
     * @throws IllegalArgumentException when {@code slot} is outside the slot set
     */
    public String toClearingSetCookieHeader(int slot) {
        return slotName(slot) + "=; Max-Age=0" + ATTRIBUTES;
    }

    /**
     * The slot a new flow is bound in: the lowest slot the request's {@code Cookie} header does not hold
     * with a value, or the first slot when it holds all of them.
     *
     * @param requestCookieHeader the raw {@code Cookie} header of the request starting the flow, may be absent
     * @return the slot, {@code 0} to {@code SLOT_COUNT - 1}
     */
    public int freeSlot(@Nullable String requestCookieHeader) {
        boolean[] held = new boolean[SLOT_COUNT];
        for (Binding binding : readBindings(requestCookieHeader)) {
            held[binding.slot()] = true;
        }
        for (int slot = 0; slot < SLOT_COUNT; slot++) {
            if (!held[slot]) {
                return slot;
            }
        }
        return 0;
    }

    /**
     * Reads every binding a request {@code Cookie} header carries, in slot order. A slot present with an
     * empty value is not a binding; for a name present twice, the first occurrence counts.
     *
     * @param cookieHeader the raw {@code Cookie} header value (may be absent/blank)
     * @return the bindings, one per slot held with a non-empty value; empty when there is none
     */
    public List<Binding> readBindings(@Nullable String cookieHeader) {
        if (cookieHeader == null || cookieHeader.isBlank()) {
            return List.of();
        }
        String[] values = new String[SLOT_COUNT];
        for (String pair : cookieHeader.split(";")) {
            String trimmed = pair.trim();
            int equals = trimmed.indexOf('=');
            if (equals <= 0) {
                continue;
            }
            int slot = COOKIE_NAMES.indexOf(trimmed.substring(0, equals));
            if (slot >= 0 && values[slot] == null) {
                values[slot] = trimmed.substring(equals + 1);
            }
        }
        List<Binding> bindings = new ArrayList<>();
        for (int slot = 0; slot < SLOT_COUNT; slot++) {
            if (values[slot] != null && !values[slot].isEmpty()) {
                bindings.add(new Binding(slot, values[slot]));
            }
        }
        return List.copyOf(bindings);
    }

    private static String slotName(int slot) {
        if (slot < 0 || slot >= SLOT_COUNT) {
            throw new IllegalArgumentException("binding slot must be 0 to " + (SLOT_COUNT - 1) + ", but was " + slot);
        }
        return COOKIE_NAMES.get(slot);
    }

    /**
     * One binding proof a request carried: the slot it was read from and the record id it names.
     *
     * @param slot     the binding slot, {@code 0} to {@code SLOT_COUNT - 1}
     * @param recordId the pending-authorization record id the slot names
     * @author API Sheriff Team
     * @since 1.0
     */
    public record Binding(int slot, String recordId) {

        /**
         * Canonical constructor rejecting an absent record id.
         */
        public Binding {
            Objects.requireNonNull(recordId, "recordId");
        }
    }
}
