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
package de.cuioss.sheriff.gateway.bff.cookie;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;


import de.cuioss.sheriff.gateway.bff.BffLogMessages;
import de.cuioss.sheriff.gateway.http.GatewayCookies;
import de.cuioss.tools.logging.CuiLogger;
import org.jspecify.annotations.Nullable;

/**
 * The AES-256-GCM sealed-session cookie codec (D1, {@code session.mode: cookie}) — the
 * cryptographic core of the stateless BFF variant.
 * <p>
 * <strong>Cookie value layout.</strong> {@code version(1B) || key-id(1B) || nonce(12B) ||
 * ciphertext || tag(16B)}, base64url-encoded without padding — <em>once</em>, for transport. The
 * {@code version}, {@code key-id}, the cookie <em>name</em>, the <em>issuer</em> of the identity
 * provider and the OIDC <em>client id</em> are bound into the GCM <em>associated data</em>, so a
 * sealed value cannot be replayed under a different format version, a different key generation, a
 * different cookie name, or at a gateway that holds the same sealing key but is a client of another
 * identity provider or another client of the same one — the tag check fails and the value unseals to
 * "no session".
 * <p>
 * <strong>What the associated data does not bind.</strong> There is no deployment identifier. Two
 * gateways configured with the same sealing key, cookie name, issuer and client id accept each
 * other's cookies: that is what lets replicas share sessions, and it is the only thing that tells a
 * replica from a second deployment. Deployments that must not share sessions get sealing keys of
 * their own. The host binding of the cookie itself is the browser's, through the {@code __Host-}
 * prefix of its name.
 * <p>
 * <strong>Packaging pipeline.</strong> The ciphertext covers a <em>deflated</em>
 * {@link SealedSessionPayload#encode() length-prefixed raw UTF-8 payload}: encode, deflate, seal,
 * base64url. Compress-then-encrypt is safe <em>here</em> and only here because the seals give no
 * practical length oracle. A cross-site request can drive a re-seal — a top-level navigation makes the
 * gateway re-validate the session and, when its access token is due or lacks a declared scope, refresh
 * or widen it, and the step-up path is a {@code GET} that carries no CSRF check — but the conditions a
 * compression oracle needs are absent:
 * <ul>
 *   <li>the only attacker influence on the plaintext is which scope names the identity provider returns
 *       to a refresh or widening the attacker drives; no byte of any field comes from a request;</li>
 *   <li>every re-seal carries the freshly issued access token of the refresh or widening that caused it,
 *       so each seal compresses an access token no earlier seal carried;</li>
 *   <li>the material that stays the same across re-seals — the session nonce, and the ID token, which a
 *       refresh response without one leaves as it was, so two seals can compress the same ID token — has
 *       no attacker-varied byte next to it, so it cannot be probed;</li>
 *   <li>the distinct plaintexts an attacker can cause are bounded by the scope names the identity
 *       provider returns — a refresh replaces the active scope set with the response's scope, so the set
 *       can shrink as well as grow, and a widening adds the names the identity provider grants — not by
 *       the number of requests it sends;</li>
 *   <li>reading the sealed length needs an on-path observer of the cookie size; the cross-site page
 *       that drives a re-seal cannot read the gateway's {@code Set-Cookie} header.</li>
 * </ul>
 * See {@code doc/adr/0043} for the CRIME/BREACH discriminator that bounds that claim.
 * <p>
 * <strong>Inflation is bounded.</strong> {@link #unseal} inflates only bytes the GCM tag has already
 * authenticated, so this is not untrusted-input decompression; the inflated size is nonetheless
 * capped at {@link SealedSessionPayload#MAX_PLAINTEXT_BYTES} so an authenticated-but-corrupt buffer
 * cannot drive an unbounded allocation. A malformed or over-long stream takes the same
 * {@code payload-format} rejection a malformed payload does — "no session", never an error.
 * <p>
 * <strong>Nonce discipline.</strong> {@link #seal} draws a fresh 96-bit nonce from
 * {@link SecureRandom} on <em>every</em> call. The nonce is never derived from the payload and
 * never counter-based: GCM nonce reuse under one key is catastrophic (it leaks the authentication
 * subkey and the XOR of the two plaintexts), so the only safe construction here is a fresh random
 * nonce per seal.
 * <p>
 * <strong>Fail-closed unsealing.</strong> {@link #unseal} reads the {@code version} and
 * {@code key-id} and selects the key <em>deterministically</em> — never a try-every-key decrypt.
 * Any authentication-tag failure, malformed length, unknown version, or unknown key id returns
 * {@link Optional#empty()}: a tampered cookie is "no session", never a {@code 500}. The rejection
 * is logged with its non-sensitive disposition only, and the catalogued {@code WARN} is
 * <em>latched per disposition</em> — see {@link #reject} for why an unlatched record on this path
 * is a remotely-reachable log-amplification lever.
 * <p>
 * <strong>Exactly one key.</strong> The codec holds a single sealing key and stamps its key id into
 * every value; there is no decrypt-only companion key and no in-flight rotation state. Changing the
 * configured key is a clean break: every value still sealed under the withdrawn key carries an
 * unknown key id and is therefore <em>unauthenticated</em> — "no session", never an error — so the
 * browser simply re-authenticates. The key id is one byte, so for 1 in 256 replacement keys the
 * withdrawn key's id is the current one as well; such a value passes the key-id gate and is refused
 * by the authentication tag, as unauthenticated as the others (see {@code CookieKeyMaterial}).
 * <p>
 * <strong>Size budget.</strong> A sealed value larger than the configured
 * {@linkplain #maxCookieValueBytes() budget} fails the seal with
 * {@link CookieSizeBudgetExceededException} and a logged warning — never a silent truncation. Cookie
 * splitting across multiple {@code Set-Cookie} headers remains a deliberate non-goal: the packaging
 * pipeline above is the answer instead, and it is what makes a three-token session fit a single
 * browser-safe cookie. An operator whose token set still does not fit after packaging is expected to
 * reduce it or run server mode.
 * <p>
 * The budget is <strong>one declared number</strong> ({@code oidc.session.max_cookie_size},
 * defaulting to {@link #DEFAULT_COOKIE_VALUE_BUDGET}) that drives BOTH ends of the round trip: the
 * seal-time budget enforced here, and the gateway's pre-route {@code Cookie} header-value cap in
 * {@code edge.assembly.SecurityPostures}. Encoding the same limit as two independent constants is what made
 * cookie mode unusable before — every request carrying a live sealed cookie was rejected {@code 400}
 * at the edge by a 2048-character header-value cap that the seal budget of the day (then 4096)
 * contradicted.
 * <p>
 * <strong>Absolute lifetime.</strong> {@link #toSetCookieHeader} sets {@code Max-Age} to the
 * <em>remaining</em> lifetime computed from the payload's login instant, so a re-seal after a token
 * refresh never extends the session. The header reuses the landed hardening: {@code Secure},
 * {@code HttpOnly}, {@code SameSite=Lax} and {@code Path=/} are emitted unconditionally from
 * {@code HARDENING_ATTRIBUTES}. The {@code __Host-} prefix is <em>not</em> in that set — it is part
 * of the cookie <em>name</em>. The default {@code session.cookie_name} carries it, and boot
 * validation ({@code OidcSessionRules}, the session-cookie name rule run by {@code ConfigValidator})
 * refuses a configured name that does not start with it, so every name this codec is built with
 * keeps the host-binding a browser enforces on the prefix. The codec itself does not re-check the
 * name.
 * <p>
 * The codec is framework-agnostic and safe for concurrent use — it holds only immutable
 * configuration and a thread-safe {@link SecureRandom}, and creates a fresh {@link Cipher} per
 * operation.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class SealedSessionCookieCodec {

    private static final CuiLogger LOGGER = new CuiLogger(SealedSessionCookieCodec.class);

    /**
     * The current sealed-cookie format version, bound into the GCM associated data.
     * <p>
     * Version {@code 3} is the eleven-field {@link SealedSessionPayload} — the session's tokens and
     * bookkeeping plus the active scope set {@code A} the mediated token was granted and the granted
     * scope set {@code S} the IdP is known to grant the session — framed as length-prefixed raw UTF-8
     * and deflated before sealing, with the issuer and the client id in the associated data. It
     * superseded version {@code 2}, the same payload sealed with associated data that named neither;
     * a version-{@code 2} cookie is refused at the version gate and its browser logs in again.
     * <p>
     * <strong>Versioning rule.</strong> The value is incremented by exactly one on every change to
     * the sealed payload's field set (a field added, removed or re-framed) and on every change to
     * what the associated data binds or how it is framed. A change that leaves all of these untouched
     * keeps the version. A value of an earlier associated-data shape would fail the tag whatever its
     * version byte; the increment is what has it refused as an old format and not recorded as a
     * tampered one. Every increment is a clean break with no
     * migration path: {@link #unseal} reads the leading version byte and rejects anything other than
     * {@code FORMAT_VERSION} at an explicit gate, before a {@link Cipher} is even constructed — so a
     * cookie of any other version is refused outright rather than being inflated and mis-parsed
     * against the current framing, and decryption is never attempted for it. The version byte is
     * additionally bound into the GCM associated data, so it cannot be forged onto a value sealed
     * under a different version either. Cookie sessions sealed under any other version are therefore
     * refused fail-closed and the browser simply logs in again, once.
     */
    public static final byte FORMAT_VERSION = 3;

    /**
     * The {@code Max-Age} attribute introducer, shared by the header assembly in
     * {@link #toSetCookieHeader} and the overhead derivation in
     * {@link #setCookieHeaderOverhead(String, Duration)} so the two can never count different bytes.
     */
    private static final String MAX_AGE_ATTRIBUTE = "; Max-Age=";

    /**
     * The invariant hardening attribute run, shared by the header assembly in
     * {@link #toSetCookieHeader} and the overhead derivation in
     * {@link #setCookieHeaderOverhead(String, Duration)}.
     */
    private static final String HARDENING_ATTRIBUTES = "; Path=/; Secure; HttpOnly; SameSite=Lax";

    /** The {@code =} between the cookie name and its value. */
    private static final int NAME_VALUE_SEPARATOR_BYTES = 1;

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int HEADER_BYTES = 2 + NONCE_BYTES;
    private static final int MIN_SEALED_BYTES = HEADER_BYTES + (TAG_BITS / 8);

    /** The transfer-buffer size for the deflate/inflate loops — a working buffer, not a bound. */
    private static final int ZIP_CHUNK_BYTES = 1024;

    /**
     * The per-cookie budget RFC 6265 6.1 asks a user agent to honour, in bytes.
     * <p>
     * It governs the <em>whole</em> {@code Set-Cookie} header — the cookie's name, its value
     * <em>and</em> its attributes summed together — never the value in isolation. Every
     * browser-deliverability comparison <em>in the gateway</em> goes through this constant plus
     * {@link #DEFAULT_SET_COOKIE_HEADER_OVERHEAD} rather than against
     * {@link #DEFAULT_COOKIE_VALUE_BUDGET}, because the latter measures a different quantity.
     * The integration suite deliberately does not: its own budget constant is declared
     * independently of this one so the test cannot inherit a product-side mistake in the very
     * number it exists to check.
     */
    public static final int BROWSER_PER_COOKIE_HEADER_GUARANTEE = 4096;

    /**
     * The bytes {@link #toSetCookieHeader} wraps around the sealed value <em>under the default
     * cookie name and a 3600-second TTL</em> — the default-configuration case, and nothing wider:
     * <ul>
     *   <li><strong>23</strong> for {@code __Host-sheriff-session=} — 22 name bytes
     *       ({@code SessionCookieCodec.DEFAULT_COOKIE_NAME}) plus the {@code =} separator;</li>
     *   <li><strong>54</strong> for the attribute run
     *       {@code ; Max-Age=3600; Path=/; Secure; HttpOnly; SameSite=Lax} — 50 invariant bytes plus
     *       the four {@code Max-Age} digits a 3600-second session TTL produces.</li>
     * </ul>
     * <strong>This constant is NOT the general answer, and no guard may be built on it.</strong>
     * Both inputs are configurable ({@code session.cookie_name}, {@code session.ttl_seconds}) and
     * {@link #toSetCookieHeader} uses the <em>configured</em> pair, so a longer cookie name or a TTL
     * past 9999 seconds emits a larger header than this figure describes. The general answer is
     * {@link #setCookieHeaderOverhead(String, Duration)}, which derives the overhead from the
     * resolved configuration; {@code OidcSessionRules}, run by {@code ConfigValidator} at boot, goes
     * through that method, never through this constant. What survives here is the documented
     * default-configuration figure the reference material and the {@code ApiSheriff-114} /
     * {@code ApiSheriff-124} catalogue entries cite, kept pinned to the derivation by
     * {@code SealedSessionCookieCodecTest} so the two cannot drift.
     */
    public static final int DEFAULT_SET_COOKIE_HEADER_OVERHEAD = 77;

    /**
     * The largest sealed cookie-<em>value</em> budget whose emitted {@code Set-Cookie} header still
     * fits {@link #BROWSER_PER_COOKIE_HEADER_GUARANTEE} <em>under the default configuration</em>:
     * {@code 4096 - 77 = 4019}.
     * <p>
     * It is the default-configuration case of
     * {@code BROWSER_PER_COOKIE_HEADER_GUARANTEE - }{@link #setCookieHeaderOverhead(String, Duration)},
     * carried as a named constant because it is the figure the operator-facing documentation quotes.
     * A deliverability threshold is computed from the resolved configuration through that method
     * rather than read from here — a gateway running a longer cookie name has a lower browser-safe
     * value budget than 4019, and comparing against this constant would under-warn by exactly the
     * configured deviation.
     * <p>
     * What the constant also records is why the shipped default is this figure and not the round
     * {@code 4096}: a default of 4096 left a 77-byte band — a value budget in {@code 4020..4096} — in
     * which the gateway emitted a header the browser is not obliged to keep and nothing anywhere said
     * so. The default now IS this constant, which closes the band at its widest and most common
     * instance: the gateway that declared no budget at all.
     */
    public static final int BROWSER_SAFE_COOKIE_VALUE_BUDGET =
            BROWSER_PER_COOKIE_HEADER_GUARANTEE - DEFAULT_SET_COOKIE_HEADER_OVERHEAD;

    /**
     * The default sealed cookie-<em>value</em> size budget in bytes — the browser-safe
     * {@link #BROWSER_SAFE_COOKIE_VALUE_BUDGET}, {@code 4019}.
     * <p>
     * <strong>It is a VALUE budget, and the browser's 4096 is a HEADER budget.</strong> The two are
     * not the same number and must not be compared to each other directly: RFC 6265 6.1 asks a user
     * agent to honour ~4096 bytes for the whole {@code Set-Cookie} header — name, value <em>and</em>
     * attributes together. A default of 4096 was therefore not "the browser's limit" but 77 bytes
     * past it under the default configuration, and every gateway that left the key omitted ran there.
     * Deriving the default from the guarantee instead of restating it means the two can never drift.
     * <p>
     * <strong>It is the default-configuration case, not a universal safe value.</strong> The
     * overhead it subtracts is the default cookie name and a four-digit {@code Max-Age}; a gateway
     * running a longer {@code session.cookie_name} or a TTL past 9999 seconds emits a wider header
     * around the same value and is still over the guarantee. That case is exactly what
     * {@code OidcSessionRules} warns on at boot, deriving the overhead from the resolved
     * configuration via {@link #setCookieHeaderOverhead(String, Duration)} rather than from any
     * constant here.
     */
    public static final int DEFAULT_COOKIE_VALUE_BUDGET = BROWSER_SAFE_COOKIE_VALUE_BUDGET;

    /**
     * The smallest configurable budget: the encoded length of the sealed envelope alone
     * ({@code version || key-id || nonce || tag}, base64url without padding), carrying no ciphertext
     * at all. A budget below this could not admit even a structurally minimal sealed value, so it is
     * refused at boot rather than failing every seal at runtime.
     * <p>
     * It is a <em>floor</em>, not an achievable length: the shortest value this codec actually emits
     * is longer, because even an empty payload deflates to a non-empty stream. Keeping the constant
     * at the envelope size states exactly what it guards — the structural minimum — without pinning
     * it to whatever the compressor happens to produce for an input the gateway never seals.
     */
    public static final int COOKIE_VALUE_BUDGET_FLOOR = (4 * MIN_SEALED_BYTES + 2) / 3;

    /**
     * The largest configurable budget (8 KiB), deliberately kept well below the gateway's 16 KiB
     * inbound request-header-block limit ({@code EdgeHardeningOptions}). The {@code Cookie} header
     * shares that block with every other inbound header, so a budget at or above the transport
     * ceiling would produce a value the seal accepts but the transport rejects with {@code 431}.
     */
    public static final int COOKIE_VALUE_BUDGET_CEILING = 8192;

    private static final String DISPOSITION_MALFORMED = "malformed";
    private static final String DISPOSITION_UNKNOWN_VERSION = "unknown-version";
    private static final String DISPOSITION_UNKNOWN_KEY_ID = "unknown-key-id";
    private static final String DISPOSITION_TAG = "authentication-tag";
    private static final String DISPOSITION_PAYLOAD = "payload-format";

    /**
     * Latches the catalogued rejection {@code WARN} to the FIRST occurrence of each disposition in
     * this codec's lifetime; every later occurrence of that same disposition is a {@code DEBUG}
     * diagnostic. Set membership is drawn exclusively from the five private
     * {@code DISPOSITION_*} constants — {@link #reject} is private and no call site passes a
     * computed value — so the set is bounded by construction and the latch holds no session state,
     * preserving the codec's statelessness and thread-safety.
     */
    private final Set<String> warnedDispositions = ConcurrentHashMap.newKeySet();

    private final SecureRandom secureRandom = new SecureRandom();
    private final String cookieName;
    private final byte[] boundContext;
    private final Duration sessionTtl;
    private final int maxCookieValueBytes;
    private final SecretKey currentKey;
    private final byte currentKeyId;

    /**
     * Assembles the codec over its one sealing key — every value is sealed and unsealed under that
     * single key.
     *
     * @param cookieName          the session-cookie name (bound into the associated data)
     * @param issuer              the resolved issuer of the identity provider the gateway is a
     *                            client of (bound into the associated data)
     * @param clientId            the resolved OIDC client id (bound into the associated data); empty
     *                            when the configuration names none
     * @param sessionTtl          the absolute session lifetime from login
     * @param maxCookieValueBytes the sealed cookie-value size budget, the ONE declared number that
     *                            also drives the gateway's pre-route {@code Cookie} header-value cap
     * @param currentKey          the AES-256 key values are sealed under
     * @param currentKeyId        the id identifying {@code currentKey} in the cookie header
     */
    public SealedSessionCookieCodec(String cookieName, String issuer, String clientId, Duration sessionTtl,
            int maxCookieValueBytes, SecretKey currentKey, byte currentKeyId) {
        this.cookieName = requireNonBlank(cookieName);
        this.boundContext = boundContext(this.cookieName, requireNonBlankIssuer(issuer),
                Objects.requireNonNull(clientId, "clientId"));
        this.sessionTtl = Objects.requireNonNull(sessionTtl, "sessionTtl");
        this.maxCookieValueBytes = requireViableBudget(maxCookieValueBytes);
        this.currentKey = Objects.requireNonNull(currentKey, "currentKey");
        this.currentKeyId = currentKeyId;
    }

    /**
     * Seals a payload into the cookie value.
     * <p>
     * A successful seal is not logged here: only the caller knows whether the seal is the creating
     * write of a login or a re-seal after a refresh, step-up or widening, and the two are logged at
     * different levels ({@code CookieSessionBinding}). Only the over-budget refusal is logged by the
     * codec itself.
     *
     * @param payload the session payload to seal
     * @return the base64url-encoded sealed cookie value
     * @throws CookieSizeBudgetExceededException when the sealed value exceeds the configured
     *         {@linkplain #maxCookieValueBytes() budget}
     */
    public String seal(SealedSessionPayload payload) throws CookieSizeBudgetExceededException {
        Objects.requireNonNull(payload, "payload");
        byte[] nonce = new byte[NONCE_BYTES];
        secureRandom.nextBytes(nonce);

        byte[] sealed;
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, currentKey, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(associatedData(FORMAT_VERSION, currentKeyId));
            sealed = cipher.doFinal(deflate(payload.encode()));
        } catch (GeneralSecurityException sealingFailure) {
            // A misconfigured key (wrong algorithm or length) is an operator error the gateway
            // cannot serve around — unlike unsealing, sealing has no "no session" fallback.
            throw new IllegalStateException("cookie-mode session sealing failed", sealingFailure);
        }

        byte[] value = ByteBuffer.allocate(HEADER_BYTES + sealed.length)
                .put(FORMAT_VERSION).put(currentKeyId).put(nonce).put(sealed).array();
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(value);
        if (encoded.length() > maxCookieValueBytes) {
            LOGGER.warn(BffLogMessages.WARN.COOKIE_SIZE_BUDGET_EXCEEDED, encoded.length());
            throw new CookieSizeBudgetExceededException(encoded.length(), maxCookieValueBytes);
        }
        return encoded;
    }

    /**
     * Unseals a cookie value back into its payload, fail-closed.
     *
     * @param cookieValue the base64url-encoded sealed value read from the request cookie
     * @return the authenticated payload; empty when the value is malformed, carries an unknown
     *         version or key id, or fails its authentication tag — every rejection is "no session",
     *         never an error
     */
    public Optional<Unsealed> unseal(String cookieValue) {
        Objects.requireNonNull(cookieValue, "cookieValue");
        byte[] raw;
        try {
            raw = Base64.getUrlDecoder().decode(cookieValue);
        } catch (IllegalArgumentException _) {
            // Covers a cookie value that is not valid base64url at all (truncated, re-encoded by an
            // intermediary, or simply foreign) — "no session", never an error.
            return reject(DISPOSITION_MALFORMED);
        }
        if (raw.length < MIN_SEALED_BYTES) {
            return reject(DISPOSITION_MALFORMED);
        }
        byte version = raw[0];
        if (version != FORMAT_VERSION) {
            return reject(DISPOSITION_UNKNOWN_VERSION);
        }
        byte keyId = raw[1];
        // Deterministic check against the one stamped id — never a try-every-key decrypt.
        if (keyId != currentKeyId) {
            return reject(DISPOSITION_UNKNOWN_KEY_ID);
        }

        byte[] nonce = new byte[NONCE_BYTES];
        System.arraycopy(raw, 2, nonce, 0, NONCE_BYTES);
        byte[] sealed = new byte[raw.length - HEADER_BYTES];
        System.arraycopy(raw, HEADER_BYTES, sealed, 0, sealed.length);

        byte[] compressed;
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, currentKey, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(associatedData(version, keyId));
            compressed = cipher.doFinal(sealed);
        } catch (GeneralSecurityException _) {
            // Covers the tag mismatch (tampered ciphertext / nonce / tag, a value replayed under a
            // different cookie name, issuer or client id, or one sealed under a withdrawn key whose
            // one-byte id is the current one) — all are "no session", never an error.
            return reject(DISPOSITION_TAG);
        }
        Optional<byte[]> plaintext = inflate(compressed);
        if (plaintext.isEmpty()) {
            return reject(DISPOSITION_PAYLOAD);
        }
        Optional<SealedSessionPayload> payload = SealedSessionPayload.decode(plaintext.get());
        if (payload.isEmpty()) {
            return reject(DISPOSITION_PAYLOAD);
        }
        return payload.map(Unsealed::new);
    }

    /**
     * Builds the hardened {@code Set-Cookie} header carrying the sealed value, with {@code Max-Age}
     * set to the session's <em>remaining</em> absolute lifetime so a re-seal never extends it.
     *
     * @param sealedValue  the sealed cookie value from {@link #seal}
     * @param loginInstant the payload's absolute login instant
     * @param now          the reference instant
     * @return the hardened {@code Set-Cookie} header value
     */
    public String toSetCookieHeader(String sealedValue, Instant loginInstant, Instant now) {
        Objects.requireNonNull(sealedValue, "sealedValue");
        Objects.requireNonNull(loginInstant, "loginInstant");
        Objects.requireNonNull(now, "now");
        long configuredTtlSeconds = Math.max(0L, sessionTtl.toSeconds());
        long remaining = Math.clamp(
                Duration.between(now, loginInstant.plus(sessionTtl)).toSeconds(),
                0L, configuredTtlSeconds);
        return cookieName + "=" + sealedValue + MAX_AGE_ATTRIBUTE + remaining + HARDENING_ATTRIBUTES;
    }

    /**
     * Builds the {@code Set-Cookie} header value that clears the sealed session cookie.
     *
     * @return the clearing {@code Set-Cookie} header value
     */
    public String toClearingSetCookieHeader() {
        return cookieName + "=" + MAX_AGE_ATTRIBUTE + "0" + HARDENING_ATTRIBUTES;
    }

    /**
     * The bytes {@link #toSetCookieHeader} wraps around the sealed value for a given configuration —
     * the ONE derivation every browser-deliverability comparison goes through.
     * <p>
     * <strong>Why it lives here rather than in the validator.</strong> A deliverability guard needs
     * the size of the emitted {@code Set-Cookie} header, and the only place that header is assembled
     * is {@link #toSetCookieHeader}. Deriving the overhead anywhere else means a second copy of the
     * same arithmetic drifting away from the first — which is exactly how a fixed 77-byte figure came
     * to stand in for a configurable quantity, leaving a gateway with a longer
     * {@code session.cookie_name} or a five-digit {@code session.ttl_seconds} emitting an
     * over-guarantee header with nothing to say so. This method and the header assembly count the
     * same two constants, and {@code SealedSessionCookieCodecTest} pins them against a formatted
     * header so a change to either alone turns a test red.
     * <p>
     * <strong>{@code Max-Age} is counted at its widest.</strong> The emitted attribute carries the
     * <em>remaining</em> lifetime, which is at most {@code sessionTtl} (the value at the login
     * instant) and shrinks from there, so the digit count of the full TTL is an upper bound on every
     * header this codec will ever emit for that configuration. A deliverability guard wants exactly
     * that bound: it must not report a header smaller than one the gateway can actually send.
     *
     * @param cookieName the resolved session-cookie name ({@code session.cookie_name}, or the
     *                   {@code __Host-} default when the key is omitted)
     * @param sessionTtl the resolved absolute session lifetime ({@code session.ttl_seconds})
     * @return the number of bytes the emitted {@code Set-Cookie} header adds around the sealed value
     */
    public static int setCookieHeaderOverhead(String cookieName, Duration sessionTtl) {
        requireNonBlank(cookieName);
        Objects.requireNonNull(sessionTtl, "sessionTtl");
        long widestMaxAge = Math.max(0L, sessionTtl.toSeconds());
        return cookieName.getBytes(StandardCharsets.UTF_8).length
                + NAME_VALUE_SEPARATOR_BYTES
                + MAX_AGE_ATTRIBUTE.length()
                + Long.toString(widestMaxAge).length()
                + HARDENING_ATTRIBUTES.length();
    }

    /**
     * Reads the sealed value out of a request {@code Cookie} header.
     *
     * @param cookieHeader the raw {@code Cookie} header value (may be absent/blank)
     * @return the sealed value when the session cookie is present and non-empty; empty otherwise
     */
    public Optional<String> readSealedValue(@Nullable String cookieHeader) {
        return GatewayCookies.requestCookieValue(cookieHeader, cookieName).filter(value -> !value.isEmpty());
    }

    /**
     * @return the configured absolute session lifetime from login
     */
    public Duration sessionTtl() {
        return sessionTtl;
    }

    /**
     * @return the configured sealed cookie-value size budget in bytes — the same declared number the
     *         gateway derives its pre-route {@code Cookie} header-value cap from
     */
    public int maxCookieValueBytes() {
        return maxCookieValueBytes;
    }

    /**
     * Compresses the encoded payload before it is sealed — the step that makes a three-token session
     * fit a single browser-safe cookie.
     * <p>
     * {@link Deflater#BEST_COMPRESSION} is chosen over the default level because the work is done
     * once per session change rather than per request, so the extra CPU buys
     * cookie bytes at a cost that is not on the hot path. The incompressible 43-character session
     * nonce is a fixed floor on what any level can achieve.
     */
    private static byte[] deflate(byte[] plaintext) {
        try (Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION)) {
            deflater.setInput(plaintext);
            deflater.finish();
            ByteArrayOutputStream compressed = new ByteArrayOutputStream(plaintext.length);
            byte[] chunk = new byte[ZIP_CHUNK_BYTES];
            while (!deflater.finished()) {
                compressed.write(chunk, 0, deflater.deflate(chunk));
            }
            return compressed.toByteArray();
        }
    }

    /**
     * Expands an authenticated compressed payload, bounded by
     * {@link SealedSessionPayload#MAX_PLAINTEXT_BYTES}.
     * <p>
     * The input has already cleared the GCM tag, so this is not untrusted-input decompression and the
     * bound is not a defence against a chosen compression bomb. It is the allocation guard for the
     * one case that survives authentication: a buffer sealed under this key that is not a well-formed
     * stream of this format — a corrupt or foreign payload — which could otherwise expand without
     * limit. Every refusal is {@link Optional#empty()}, which the caller turns into the
     * {@code payload-format} rejection: "no session", never an error.
     */
    private static Optional<byte[]> inflate(byte[] compressed) {
        try (Inflater inflater = new Inflater()) {
            inflater.setInput(compressed);
            ByteArrayOutputStream plaintext = new ByteArrayOutputStream(compressed.length);
            byte[] chunk = new byte[ZIP_CHUNK_BYTES];
            while (!inflater.finished()) {
                int produced = inflater.inflate(chunk);
                if (produced == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    // A truncated stream, or one demanding a preset dictionary this format never
                    // writes: the inflater can make no further progress and would otherwise spin.
                    return Optional.empty();
                }
                if (plaintext.size() + produced > SealedSessionPayload.MAX_PLAINTEXT_BYTES) {
                    return Optional.empty();
                }
                plaintext.write(chunk, 0, produced);
            }
            return Optional.of(plaintext.toByteArray());
        } catch (DataFormatException _) {
            return Optional.empty();
        }
    }

    /**
     * The associated data of one seal or unseal: the bound context, then the version and the key id.
     */
    private byte[] associatedData(byte version, byte keyId) {
        return ByteBuffer.allocate(boundContext.length + 2).put(boundContext).put(version).put(keyId).array();
    }

    /**
     * The part of the associated data that is the same for every value of this codec: the cookie name,
     * the issuer and the client id, each as its UTF-8 bytes behind a four-byte length. The length
     * prefix is what keeps the three apart: without it the name {@code a} with the issuer {@code bc}
     * would bind the same bytes as the name {@code ab} with the issuer {@code c}.
     */
    private static byte[] boundContext(String cookieName, String issuer, String clientId) {
        byte[] name = cookieName.getBytes(StandardCharsets.UTF_8);
        byte[] issuerBytes = issuer.getBytes(StandardCharsets.UTF_8);
        byte[] client = clientId.getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocate(3 * Integer.BYTES + name.length + issuerBytes.length + client.length)
                .putInt(name.length).put(name)
                .putInt(issuerBytes.length).put(issuerBytes)
                .putInt(client.length).put(client)
                .array();
    }

    /**
     * Records the rejection and returns "no session".
     * <p>
     * <strong>This runs on EVERY failed unseal, and a failed unseal is remotely reachable.</strong>
     * {@link #unseal} is called per request from the session-authentication stage and from every
     * reserved BFF endpoint, and it is reached <em>before</em> anything about the caller is
     * authenticated — any client sending a junk {@code Cookie} header takes the
     * {@code malformed} or {@code authentication-tag} branch. An unconditional {@code WARN} here
     * is therefore an unauthenticated log-amplification lever (CWE-779) on a security gateway,
     * degrading the very channel a genuine tamper signal has to surface in.
     * <p>
     * The same shape floods without any attacker: with one sealing key there is no rollover, so
     * after a key change every still-live cookie takes the {@code unknown-key-id} branch once per
     * request per session for the entire re-authentication window. That is precisely the condition
     * the retired {@code previous_key} rollover path carried an {@link java.util.concurrent.atomic.AtomicBoolean}
     * latch for; collapsing to one key removed the latch while making its triggering condition more
     * frequent, so the bound is restored here, at the surface that actually emits the record.
     * <p>
     * The bound is one catalogued {@code WARN} per disposition per process: the operator still sees
     * every distinct rejection class the first time it occurs — the signal an alert fires on — while
     * the record count stays at most five regardless of request rate. Every repeat is a {@code DEBUG}
     * diagnostic, which carries no {@link de.cuioss.tools.logging.LogRecord} by the CUI logging
     * contract. No sensitive data is involved either way: the disposition is a fixed constant, never
     * the offending cookie value.
     *
     * @param disposition the bounded, non-sensitive rejection disposition
     * @return always {@link Optional#empty()} — a rejection is "no session", never an error
     */
    private Optional<Unsealed> reject(String disposition) {
        if (warnedDispositions.add(disposition)) {
            LOGGER.warn(BffLogMessages.WARN.COOKIE_UNSEAL_REJECTED, disposition);
        } else {
            LOGGER.debug("Sealed session cookie rejected: %s — already recorded at WARN for this "
                    + "disposition, so the repeat stays at DEBUG", disposition);
        }
        return Optional.empty();
    }

    /**
     * Refuses a budget that could not admit even a structurally minimal sealed value. The
     * operator-facing bounds check (floor AND ceiling, with a config-pointer message) lives in
     * {@code ConfigValidator}; this is the codec's own structural guard for programmatic callers.
     */
    private static int requireViableBudget(int maxCookieValueBytes) {
        if (maxCookieValueBytes < COOKIE_VALUE_BUDGET_FLOOR) {
            throw new IllegalArgumentException("maxCookieValueBytes must be at least %d, but was %d"
                    .formatted(COOKIE_VALUE_BUDGET_FLOOR, maxCookieValueBytes));
        }
        return maxCookieValueBytes;
    }

    private static String requireNonBlankIssuer(String issuer) {
        Objects.requireNonNull(issuer, "issuer");
        if (issuer.isBlank()) {
            throw new IllegalArgumentException("issuer must not be blank");
        }
        return issuer;
    }

    private static String requireNonBlank(String cookieName) {
        Objects.requireNonNull(cookieName, "cookieName");
        if (cookieName.isBlank()) {
            throw new IllegalArgumentException("cookieName must not be blank");
        }
        return cookieName;
    }

    /**
     * The successful outcome of {@link #unseal(String)}: the authenticated session payload.
     * <p>
     * <strong>Load-bearing — do not remove.</strong> This record is the payload wrapper of
     * {@link #unseal(String)}'s return type, and its production consumer is the
     * {@code readSealedValue(…).flatMap(codec::unseal).filter(…).map(…)} chain in
     * {@code CookieSessionBinding.resolve}. That call site uses the <em>method-reference</em> form
     * {@code codec::unseal}, so a reachability search for the call form {@code unseal(} alone reports
     * this API as having no production consumer — a false "unused" verdict that would justify an
     * unsafe removal. Search both forms before re-opening the question.
     * <p>
     * The {@code Optional<Unsealed>} return type is <em>not</em> a residue of the PLAN-36 sweep:
     * {@link de.cuioss.sheriff.gateway.bff.cookie.SealedSessionCookieCodec#unseal(String)} is a
     * computed method return, and ADR-0033 retires {@code Optional} only from <em>stored</em>
     * positions — fields, declared parameters and record components. A computed return is explicitly
     * sanctioned, so a future sweep should not re-flag it.
     *
     * @param payload the authenticated session payload
     * @author API Sheriff Team
     * @since 1.0
     */
    public record Unsealed(SealedSessionPayload payload) {

        /**
         * Canonical constructor rejecting an absent payload.
         */
        public Unsealed {
            Objects.requireNonNull(payload, "payload");
        }
    }

    /**
     * Raised when a sealed cookie value exceeds the browser-safe size budget. Checked by design:
     * the caller must decide what to do rather than silently emit a value the browser will drop.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    public static final class CookieSizeBudgetExceededException extends Exception {

        private static final long serialVersionUID = 1L;

        private final transient int sealedLength;
        private final transient int budget;

        CookieSizeBudgetExceededException(int sealedLength, int budget) {
            super("sealed session cookie is %d bytes, over the %d byte budget".formatted(sealedLength, budget));
            this.sealedLength = sealedLength;
            this.budget = budget;
        }

        /**
         * @return the length the sealed value would have had
         */
        public int sealedLength() {
            return sealedLength;
        }

        /**
         * @return the configured budget the value exceeded
         */
        public int budget() {
            return budget;
        }
    }
}
