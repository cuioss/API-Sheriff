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

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;


import de.cuioss.sheriff.gateway.bff.BffLogMessages;
import de.cuioss.sheriff.gateway.bff.cookie.SealedSessionCookieCodec.CookieSizeBudgetExceededException;
import de.cuioss.sheriff.gateway.bff.cookie.SealedSessionCookieCodec.Unsealed;
import de.cuioss.test.juli.LogAsserts;
import de.cuioss.test.juli.TestLogLevel;
import de.cuioss.test.juli.junit5.EnableTestLogger;
import de.cuioss.tools.logging.CuiLogger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link SealedSessionCookieCodec} — the AES-256-GCM crypto core of the stateless
 * cookie-mode BFF variant.
 * <p>
 * The security-relevant contracts under test are: round-trip fidelity; a fresh nonce per seal (two
 * seals of one payload never produce the same value); fail-closed unsealing for a flipped byte in
 * <em>each</em> of ciphertext / nonce / tag; the associated-data binding, so a value cannot be
 * replayed under a different cookie name, format version, or key id; the ~4 KB size budget failing
 * the seal rather than truncating; and the absence of key or token material from every emitted
 * header and {@code toString()}.
 * <p>
 * The codec holds exactly one key, so a value stamped with any other key id is refused at the
 * key-id gate before a cipher is constructed — there is no decrypt-only companion key and no
 * try-every-key fallback. That makes withdrawing a key a fail-closed clean break rather than a
 * staged rollover.
 * <p>
 * {@link BoundedRejectionLogging} additionally pins that the rejection WARN is latched per
 * disposition: the unseal path is per-request and pre-authentication, so an unbounded record there
 * would be a remotely-reachable log-amplification lever.
 */
@EnableTestLogger
class SealedSessionCookieCodecTest {

    private static final String COOKIE_NAME = "__Host-sheriff-session";
    private static final String OTHER_COOKIE_NAME = "__Host-other-session";
    private static final String ISSUER = "https://idp.example.test";
    private static final String OTHER_ISSUER = "https://other-idp.example.test";
    private static final String CLIENT_ID = "test-client";
    private static final String OTHER_CLIENT_ID = "other-client";
    private static final Duration TTL = Duration.ofHours(8);
    private static final int BUDGET = SealedSessionCookieCodec.DEFAULT_COOKIE_VALUE_BUDGET;
    private static final Instant LOGIN = Instant.parse("2026-07-27T10:00:00Z");
    private static final byte KEY_ID = 1;
    private static final byte OTHER_KEY_ID = 2;

    /** The id a cookie sealed before a key change still carries — a generation the codec no longer holds. */
    private static final byte WITHDRAWN_KEY_ID = 7;
    private static final String ACCESS_TOKEN = "raw-access-token-SECRET-material";
    private static final String REFRESH_TOKEN = "raw-refresh-token-SECRET-material";
    private static final String ID_TOKEN = "raw-id-token-SECRET-material";
    private static final String SUB = "user-sub-1";
    private static final String SESSION_NONCE = "session-nonce-SECRET-material";
    private static final Set<String> ACTIVE_SCOPES = Set.of("openid", "profile", "email", "orders:read");
    private static final Set<String> GRANTED_SCOPES = Set.of("openid", "profile", "email", "orders:read",
            "orders:write");

    private SecretKey key;
    private SealedSessionCookieCodec codec;

    @BeforeEach
    void setUp() {
        key = aesKey((byte) 0x11);
        codec = new SealedSessionCookieCodec(COOKIE_NAME, ISSUER, CLIENT_ID, TTL, BUDGET, key, KEY_ID);
    }

    private static SecretKey aesKey(byte fill) {
        byte[] material = new byte[32];
        Arrays.fill(material, fill);
        return new SecretKeySpec(material, "AES");
    }

    private static SealedSessionPayload payload() {
        return new SealedSessionPayload(ACCESS_TOKEN, REFRESH_TOKEN, ID_TOKEN, SUB,
                "idp-sid-9", "urn:acr:silver",
                Instant.parse("2026-07-27T09:59:00Z"), LOGIN, SESSION_NONCE, ACTIVE_SCOPES, GRANTED_SCOPES);
    }

    /**
     * Seals bytes the production {@code seal} would never produce, under the codec's key, cookie
     * name and key id and the given format version — bound into both the header and the associated
     * data — so the value authenticates and the unseal path reaches whatever gate the version or the
     * plaintext trips.
     */
    private String sealVerbatim(byte version, byte[] sealedPlaintext) throws Exception {
        byte[] nonce = new byte[12];
        new SecureRandom().nextBytes(nonce);
        byte[] name = COOKIE_NAME.getBytes(StandardCharsets.UTF_8);
        byte[] issuer = ISSUER.getBytes(StandardCharsets.UTF_8);
        byte[] client = CLIENT_ID.getBytes(StandardCharsets.UTF_8);
        byte[] associatedData = ByteBuffer.allocate(3 * Integer.BYTES + name.length + issuer.length + client.length + 2)
                .putInt(name.length).put(name)
                .putInt(issuer.length).put(issuer)
                .putInt(client.length).put(client)
                .put(version).put(KEY_ID).array();

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
        cipher.updateAAD(associatedData);
        byte[] sealed = cipher.doFinal(sealedPlaintext);

        byte[] value = ByteBuffer.allocate(14 + sealed.length)
                .put(version).put(KEY_ID).put(nonce).put(sealed)
                .array();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private static byte[] deflate(byte[] plaintext) {
        try (Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION)) {
            deflater.setInput(plaintext);
            deflater.finish();
            ByteArrayOutputStream compressed = new ByteArrayOutputStream(plaintext.length);
            byte[] chunk = new byte[1024];
            while (!deflater.finished()) {
                compressed.write(chunk, 0, deflater.deflate(chunk));
            }
            return compressed.toByteArray();
        }
    }

    /**
     * The previous format's ten-field frame for {@link #payload()}: the current encoding with its
     * last field — the granted scope set — cut off, which is exactly the shape the previous version
     * sealed.
     */
    private static byte[] previousVersionFrame() {
        byte[] current = payload().encode();
        ByteBuffer buffer = ByteBuffer.wrap(current);
        int tenFieldLength = 0;
        for (int field = 0; field < 10; field++) {
            int length = Short.toUnsignedInt(buffer.getShort());
            buffer.position(buffer.position() + length);
            tenFieldLength += 2 + length;
        }
        return Arrays.copyOf(current, tenFieldLength);
    }

    private static String flipByteAt(String sealedValue, int index) {
        byte[] raw = Base64.getUrlDecoder().decode(sealedValue);
        raw[index] ^= (byte) 0xFF;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    /**
     * Material the seal-time deflation cannot shrink, so a size-budget test still measures the budget
     * rather than the compressor.
     * <p>
     * The payload is deflated before sealing, so a run of one repeated character compresses to almost
     * nothing: a {@code "x".repeat(n)} filler would seal comfortably <em>inside</em> the budget and
     * quietly stop exercising it. Random bytes rendered as base64url are the honest
     * stand-in: base64 carries six bits per byte, so deflate recovers only that quarter and no more.
     */
    private static String incompressible(int approximateCharacters) {
        byte[] random = new byte[approximateCharacters * 3 / 4];
        new SecureRandom().nextBytes(random);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    @Nested
    @DisplayName("Round trip")
    class RoundTrip {

        @Test
        @DisplayName("Should unseal a sealed payload back to an equal payload")
        void shouldRoundTrip() throws Exception {
            SealedSessionPayload original = payload();

            String sealed = codec.seal(original);
            Optional<Unsealed> unsealed = codec.unseal(sealed);

            assertEquals(Optional.of(new Unsealed(original)), unsealed,
                    "the payload survives the round trip intact, authenticated by the sealing key");
        }

        @Test
        @DisplayName("Should carry the active and granted scope sets through seal and unseal")
        void shouldRoundTripScopeSets() throws Exception {
            SealedSessionPayload scoped = payload();
            SealedSessionPayload unscoped = new SealedSessionPayload(ACCESS_TOKEN, null, ID_TOKEN, SUB,
                    null, null, null, LOGIN, SESSION_NONCE, Set.of(), Set.of());

            Unsealed scopedBack = codec.unseal(codec.seal(scoped)).orElseThrow();
            Unsealed unscopedBack = codec.unseal(codec.seal(unscoped)).orElseThrow();

            assertEquals(ACTIVE_SCOPES, scopedBack.payload().activeScopes(),
                    "the active scope set is sealed with the tokens and comes back unchanged");
            assertEquals(GRANTED_SCOPES, scopedBack.payload().grantedScopes(),
                    "the granted scope set is sealed as its own field and comes back unchanged");
            assertTrue(unscopedBack.payload().activeScopes().isEmpty(), "an empty set stays empty");
            assertTrue(unscopedBack.payload().grantedScopes().isEmpty(), "an empty set stays empty");
        }

        @Test
        @DisplayName("Should draw a fresh nonce per seal, so two seals of one payload differ")
        void shouldUseAFreshNoncePerSeal() throws Exception {
            SealedSessionPayload original = payload();

            String first = codec.seal(original);
            String second = codec.seal(original);

            assertNotEquals(first, second,
                    "a fresh random nonce per seal is mandatory — GCM nonce reuse under one key is catastrophic");
            assertEquals(codec.unseal(first), codec.unseal(second), "both seals still unseal to the same payload");
        }

        @Test
        @DisplayName("Should carry the version and key id in the first two bytes of the value")
        void shouldCarryVersionAndKeyIdHeader() throws Exception {
            byte[] raw = Base64.getUrlDecoder().decode(codec.seal(payload()));

            assertEquals(SealedSessionCookieCodec.FORMAT_VERSION, raw[0]);
            assertEquals(KEY_ID, raw[1]);
        }

        @Test
        @DisplayName("Should stamp format version 3 — the eleven-field layout bound to issuer and client id")
        void shouldStampFormatVersionThree() {
            assertEquals(3, SealedSessionCookieCodec.FORMAT_VERSION,
                    "version 3 is the eleven-field, length-prefixed, deflated layout carrying A and S, "
                            + "authenticated with the issuer and the client id in the associated data; any "
                            + "change to the sealed field set or to the associated data must increment it by "
                            + "exactly one, and this pin moves with it");
        }
    }

    @Nested
    @DisplayName("Fail-closed unsealing")
    class FailClosed {

        @Test
        @DisplayName("Should reject a flipped ciphertext byte as no session")
        void shouldRejectFlippedCiphertextByte() throws Exception {
            String sealed = codec.seal(payload());
            // Byte 14 is the first ciphertext byte: version(1) + key-id(1) + nonce(12).
            String tampered = flipByteAt(sealed, 14);

            assertTrue(codec.unseal(tampered).isEmpty(), "a tampered ciphertext is no session, never an error");
        }

        @Test
        @DisplayName("Should reject a flipped nonce byte as no session")
        void shouldRejectFlippedNonceByte() throws Exception {
            String sealed = codec.seal(payload());

            assertTrue(codec.unseal(flipByteAt(sealed, 2)).isEmpty(), "a tampered nonce fails the tag check");
        }

        @Test
        @DisplayName("Should reject a flipped tag byte as no session")
        void shouldRejectFlippedTagByte() throws Exception {
            String sealed = codec.seal(payload());
            int lastByte = Base64.getUrlDecoder().decode(sealed).length - 1;

            assertTrue(codec.unseal(flipByteAt(sealed, lastByte)).isEmpty(), "a tampered tag fails the tag check");
        }

        @Test
        @DisplayName("Should reject a value sealed for a different cookie name (AAD binding)")
        void shouldRejectCookieNameMismatch() throws Exception {
            String sealed = codec.seal(payload());
            SealedSessionCookieCodec otherName = new SealedSessionCookieCodec(OTHER_COOKIE_NAME, ISSUER, CLIENT_ID, TTL, BUDGET, key, KEY_ID);

            assertTrue(otherName.unseal(sealed).isEmpty(),
                    "the cookie name is bound into the associated data, so a value cannot be replayed under another name");
        }

        @Test
        @DisplayName("Should reject a value sealed for another issuer under the same key (QR-215)")
        void shouldRejectIssuerMismatch() throws Exception {
            String sealed = codec.seal(payload());
            SealedSessionCookieCodec otherIssuer = new SealedSessionCookieCodec(COOKIE_NAME, OTHER_ISSUER, CLIENT_ID,
                    TTL, BUDGET, key, KEY_ID);

            assertTrue(otherIssuer.unseal(sealed).isEmpty(),
                    "the issuer is bound into the associated data, so a deployment that shares the key and "
                            + "the cookie name but trusts another identity provider reads no session from it");
            LogAsserts.assertSingleLogMessagePresentContaining(TestLogLevel.WARN, "authentication-tag");
        }

        @Test
        @DisplayName("Should reject a value sealed for another client id under the same key (QR-215)")
        void shouldRejectClientIdMismatch() throws Exception {
            String sealed = codec.seal(payload());
            SealedSessionCookieCodec otherClient = new SealedSessionCookieCodec(COOKIE_NAME, ISSUER, OTHER_CLIENT_ID,
                    TTL, BUDGET, key, KEY_ID);

            assertTrue(otherClient.unseal(sealed).isEmpty(),
                    "the client id is bound into the associated data, so another client of the same identity "
                            + "provider reads no session from it");
            LogAsserts.assertSingleLogMessagePresentContaining(TestLogLevel.WARN, "authentication-tag");
        }

        @Test
        @DisplayName("Should unseal a value under the same name, issuer and client id in another instance (control)")
        void shouldUnsealUnderTheSameBinding() throws Exception {
            String sealed = codec.seal(payload());
            SealedSessionCookieCodec replica = new SealedSessionCookieCodec(COOKIE_NAME, ISSUER, CLIENT_ID, TTL, BUDGET,
                    key, KEY_ID);

            assertTrue(replica.unseal(sealed).isPresent(),
                    "a replica of the same deployment holds the same key, name, issuer and client id and reads "
                            + "the session — the binding names the deployment, not the instance");
        }

        @ParameterizedTest(name = "name ''{0}'', issuer ''{1}'', client ''{2}''")
        @CsvSource({
                "__Host-a, bcd, ef",
                "__Host-abc, d, ef",
                "__Host-ab, c, def",
                "__Host-ab, cde, f",
                "__Host-abcd, e, f"
        })
        @DisplayName("Should keep name, issuer and client id apart: a shifted boundary is another binding")
        void shouldNotConfuseShiftedBoundaries(String name, String issuer, String clientId) throws Exception {
            String sealingName = "__Host-ab";
            String sealingIssuer = "cd";
            String sealingClientId = "ef";
            SealedSessionCookieCodec sealing = new SealedSessionCookieCodec(sealingName, sealingIssuer,
                    sealingClientId, TTL, BUDGET, key, KEY_ID);
            SealedSessionCookieCodec shifted = new SealedSessionCookieCodec(name, issuer, clientId, TTL, BUDGET, key,
                    KEY_ID);

            String sealed = sealing.seal(payload());

            assertAll("the three bound values are length-prefixed",
                    () -> assertEquals(sealingName + sealingIssuer + sealingClientId, name + issuer + clientId,
                            "the case is the same characters: without a length prefix the two bindings are equal"),
                    () -> assertTrue(sealing.unseal(sealed).isPresent(), "the sealing codec reads its own value"),
                    () -> assertTrue(shifted.unseal(sealed).isEmpty(),
                            "the same characters cut at another boundary bind other associated data"));
        }

        @ParameterizedTest
        @ValueSource(strings = {"", " ", "\t"})
        @DisplayName("Should refuse a blank issuer at construction: an unbound value is never sealed")
        void shouldRefuseABlankIssuer(String blank) {
            assertThrows(IllegalArgumentException.class,
                    () -> new SealedSessionCookieCodec(COOKIE_NAME, blank, CLIENT_ID, TTL, BUDGET, key, KEY_ID));
        }

        /**
         * Every header byte other than the current {@code FORMAT_VERSION}, derived from it rather than
         * listed beside it. That covers the previous version {@code 1} (the ten-field layout without
         * the granted scope set) and the next increment above the current one. A hand-kept list
         * mirrors a set defined elsewhere, so the next increment could retire a version this
         * regression never exercises while the test stays green; deriving the range means it cannot.
         *
         * @return one argument per foreign format version, as the {@code byte} the header carries
         */
        static Stream<Arguments> foreignFormatVersions() {
            return IntStream.rangeClosed(Byte.MIN_VALUE, Byte.MAX_VALUE)
                    .filter(version -> version != SealedSessionCookieCodec.FORMAT_VERSION)
                    .mapToObj(foreign -> Arguments.of((byte) foreign));
        }

        @ParameterizedTest
        @MethodSource("foreignFormatVersions")
        @DisplayName("Should reject a cookie stamped with any other format version, before any decrypt")
        void shouldRejectForeignFormatVersions(byte foreign) throws Exception {
            String sealed = codec.seal(payload());
            byte[] raw = Base64.getUrlDecoder().decode(sealed);
            raw[0] = foreign;

            assertTrue(codec.unseal(Base64.getUrlEncoder().withoutPadding().encodeToString(raw)).isEmpty(),
                    "every version other than FORMAT_VERSION is a clean break: a cookie stamped with it "
                            + "is refused at the version gate, with no Cipher constructed, rather than "
                            + "being inflated and parsed against the current framing");
            LogAsserts.assertSingleLogMessagePresentContaining(TestLogLevel.WARN, "unknown-version");
        }

        @Test
        @DisplayName("Should refuse an authentic cookie sealed under the previous version, so its browser logs in again")
        void shouldRefuseCookieSealedUnderPreviousVersion() throws Exception {
            byte previousVersion = (byte) (SealedSessionCookieCodec.FORMAT_VERSION - 1);
            String currentShape = sealVerbatim(SealedSessionCookieCodec.FORMAT_VERSION,
                    deflate(payload().encode()));
            String previousShape = sealVerbatim(previousVersion, deflate(previousVersionFrame()));

            assertEquals(Optional.of(new Unsealed(payload())), codec.unseal(currentShape),
                    "positive control: the hand-sealing reproduces a value the codec accepts, so the "
                            + "refusal below is the version gate, not a sealing defect");
            assertTrue(codec.unseal(previousShape).isEmpty(),
                    "a ten-field cookie sealed before the granted scope set existed is authentic under the "
                            + "key, yet is refused outright — no migration, the session simply re-authenticates");
            LogAsserts.assertSingleLogMessagePresentContaining(TestLogLevel.WARN, "unknown-version");
        }

        @Test
        @DisplayName("Should reject an unknown key id without trying the key it does hold")
        void shouldRejectUnknownKeyId() throws Exception {
            SealedSessionCookieCodec otherKeyId = new SealedSessionCookieCodec(COOKIE_NAME, ISSUER, CLIENT_ID, TTL, BUDGET, key, OTHER_KEY_ID);
            String sealedUnderOtherId = otherKeyId.seal(payload());

            assertTrue(codec.unseal(sealedUnderOtherId).isEmpty(),
                    "the key-id gate is deterministic — never a try-every-key decrypt, even though this value "
                            + "happens to be sealed under the very key the codec holds");
        }

        @Test
        @DisplayName("Should treat a value sealed under a withdrawn key as no session, never an error")
        void shouldRejectValueSealedUnderWithdrawnKey() throws Exception {
            SecretKey withdrawnKey = aesKey((byte) 0x33);
            SealedSessionCookieCodec beforeTheKeyChange =
                    new SealedSessionCookieCodec(COOKIE_NAME, ISSUER, CLIENT_ID, TTL, BUDGET, withdrawnKey, WITHDRAWN_KEY_ID);
            String sealedUnderWithdrawnKey = beforeTheKeyChange.seal(payload());

            assertTrue(codec.unseal(sealedUnderWithdrawnKey).isEmpty(),
                    "with one key and no decrypt-only companion, a key change simply invalidates the "
                            + "outstanding cookies — the owner re-authenticates, the gateway never errors");
        }

        @Test
        @DisplayName("Should reject a value sealed under a different key")
        void shouldRejectForeignKey() throws Exception {
            SealedSessionCookieCodec foreign =
                    new SealedSessionCookieCodec(COOKIE_NAME, ISSUER, CLIENT_ID, TTL, BUDGET, aesKey((byte) 0x22), KEY_ID);
            String sealedUnderForeignKey = foreign.seal(payload());

            assertTrue(codec.unseal(sealedUnderForeignKey).isEmpty(), "a foreign key fails the tag check");
        }

        @Test
        @DisplayName("Should reject a value that is not base64 or is too short")
        void shouldRejectMalformedValue() {
            assertTrue(codec.unseal("not base64 ~~~").isEmpty());
            assertTrue(codec.unseal("AAAA").isEmpty(), "a value shorter than the header plus tag is malformed");
            assertTrue(codec.unseal("").isEmpty());
        }
    }

    @Nested
    @DisplayName("Size budget")
    class SizeBudget {

        @Test
        @DisplayName("Should refuse to seal a payload whose value exceeds the budget, never truncate")
        void shouldRefuseOversizedPayload() {
            String huge = incompressible(BUDGET * 4);
            SealedSessionPayload oversized = new SealedSessionPayload(huge, null, ID_TOKEN, SUB,
                    null, null, null, LOGIN, SESSION_NONCE, Set.of(), Set.of());

            CookieSizeBudgetExceededException thrown =
                    assertThrows(CookieSizeBudgetExceededException.class, () -> codec.seal(oversized));

            assertEquals(BUDGET, thrown.budget());
            assertTrue(thrown.sealedLength() > thrown.budget(),
                    "the reported length is the value that would have been emitted");
        }

        @Test
        @DisplayName("Should seal a realistic payload well inside the budget")
        void shouldSealRealisticPayload() throws Exception {
            String sealed = codec.seal(payload());

            int sealedBytes = sealed.getBytes(StandardCharsets.UTF_8).length;
            // "Well inside" is a measurement, and only a measured length can carry it. Not throwing
            // says the seal completed; it says nothing about where the emitted value landed against
            // the budget, so a payload that grew to one byte under the ceiling would still pass.
            assertTrue(sealedBytes <= BUDGET / 2,
                    () -> "a realistic single-session payload sealed to " + sealedBytes
                            + " bytes, which is not well inside the " + BUDGET + "-byte budget");
            assertEquals(Optional.of(new Unsealed(payload())), codec.unseal(sealed),
                    "a length that no longer unseals would be a meaningless measurement");
        }
    }

    /**
     * The current {@code FORMAT_VERSION} packaging pipeline: {@code encode -> deflate -> seal ->
     * base64url} on the way out, and its exact inverse on the way back.
     * <p>
     * The rejection cases here all seal <em>hand-built</em> bytes under the codec's own key, so they
     * clear the GCM tag and reach the inflate step. That is the only state worth guarding: an
     * unauthenticated buffer never gets this far, and a buffer that authenticates but is not a
     * well-formed stream of this format is precisely what the bound exists for.
     */
    @Nested
    @DisplayName("Packaging pipeline")
    class PackagingPipeline {

        private static final String DISPOSITION_PAYLOAD = "payload-format";

        /**
         * Seals bytes the production {@code seal} would never produce, under the codec's key, cookie
         * name, current version, and key id — so the value authenticates and the unseal path reaches
         * inflate.
         */
        private String sealVerbatim(byte[] sealedPlaintext) throws Exception {
            return SealedSessionCookieCodecTest.this.sealVerbatim(SealedSessionCookieCodec.FORMAT_VERSION,
                    sealedPlaintext);
        }

        @Test
        @DisplayName("Should reject authenticated bytes that are not a deflate stream at all")
        void shouldRejectNonDeflateStream() throws Exception {
            String sealed = sealVerbatim("this is not a deflate stream".getBytes(StandardCharsets.UTF_8));

            assertTrue(codec.unseal(sealed).isEmpty(),
                    "a corrupt stream under a valid tag is no session, never an escaping exception");
            LogAsserts.assertSingleLogMessagePresentContaining(TestLogLevel.WARN, DISPOSITION_PAYLOAD);
        }

        @Test
        @DisplayName("Should reject a well-formed deflate stream that inflates to a foreign frame")
        void shouldRejectForeignFrameInsideAValidStream() throws Exception {
            String sealed = sealVerbatim(deflate("an eleven-field frame this is not".getBytes(StandardCharsets.UTF_8)));

            assertTrue(codec.unseal(sealed).isEmpty(),
                    "inflating cleanly is not the same as carrying the payload shape — the frame guard "
                            + "still has to refuse it");
            LogAsserts.assertSingleLogMessagePresentContaining(TestLogLevel.WARN, DISPOSITION_PAYLOAD);
        }

        @Test
        @DisplayName("Should refuse to inflate past the plaintext bound, however small the sealed value")
        void shouldBoundTheInflatedSize() throws Exception {
            // A megabyte of zeros deflates to roughly a kilobyte, so the sealed value is unremarkable
            // and only the INFLATED size is out of bounds. Without the cap, unsealing this one cookie
            // would allocate a megabyte per request.
            byte[] bomb = deflate(new byte[1024 * 1024]);
            String sealed = sealVerbatim(bomb);

            assertTrue(sealed.length() < BUDGET,
                    "the sealed value is inside the cookie budget — the budget is not what stops this");
            assertTrue(codec.unseal(sealed).isEmpty(),
                    "the inflated size is capped at MAX_PLAINTEXT_BYTES, so an authenticated-but-corrupt "
                            + "buffer cannot drive an unbounded allocation");
            LogAsserts.assertSingleLogMessagePresentContaining(TestLogLevel.WARN, DISPOSITION_PAYLOAD);
        }

        @Test
        @DisplayName("Should round-trip a payload whose fields deflate to less than they measure")
        void shouldRoundTripAcrossCompression() throws Exception {
            SealedSessionPayload highlyCompressible = new SealedSessionPayload("a".repeat(4096),
                    "b".repeat(4096), "c".repeat(4096), SUB, null, null, null, LOGIN, SESSION_NONCE, ACTIVE_SCOPES,
                    GRANTED_SCOPES);

            String sealed = codec.seal(highlyCompressible);

            assertEquals(Optional.of(new Unsealed(highlyCompressible)), codec.unseal(sealed),
                    "compression is transparent to the payload contract");
            assertTrue(sealed.length() < BUDGET,
                    "12 KB of repeating material seals inside a 4 KB budget: " + sealed.length());
        }
    }

    /**
     * The measurement that settles whether cookie mode is viable <em>with a refresh token</em>: a
     * session carrying a live access, refresh and ID token must seal to a value the browser is
     * obliged to keep, with headroom left for claim-set growth.
     * <p>
     * <strong>What the fixture is, and what it is not.</strong> The three tokens are built to the
     * shape Keycloak issues for the {@code integration} realm — an RS256 access and ID token, an
     * HS512 refresh token, the realm's actual role and client names, and a random signature segment
     * of the right width for each algorithm. Randomness matters: a signature is the one part of a JWT
     * deflation cannot help with, so a fixture that used a repeating filler there would report a
     * ratio no real token can reach. This is a faithful <em>shape</em>, not a live token —
     * {@code BffCookieRefreshIT} is what measures the real thing against a running IdP, and this test
     * is the fast gate that fails first when a change costs bytes.
     */
    @Nested
    @DisplayName("Three-token size measurement")
    class ThreeTokenMeasurement {

        // cui-rewrite:disable CuiLogRecordPatternRecipe
        private static final CuiLogger LOGGER = new CuiLogger(ThreeTokenMeasurement.class);

        /**
         * The browser-safe value budget less a 10 % headroom reserve for future claim-set growth:
         * {@code 4019 - 402}. Spelled independently of the production constant, because it is the
         * figure the plan's success criterion names.
         */
        private static final int HEADROOM_FLOOR = 3617;

        /** The session nonce is 32 random bytes rendered base64url — 43 characters that never compress. */
        private static final int SESSION_NONCE_CHARACTERS = 43;

        private static final String RS256_HEADER = """
                {"alg":"RS256","typ":"JWT","kid":"eK3xY2mQvJ8sLd0aTn5PbRc7Zu1WgHfN9iOxKlBmVsE"}""";
        private static final String HS512_HEADER = """
                {"alg":"HS512","typ":"JWT","kid":"7f2a9c14-5e83-4b06-9d71-3a8c0e5b2f49"}""";
        private static final String ISSUER = "https://keycloak:8443/realms/integration";
        private static final String SUBJECT = "b4f2c9e1-3d7a-4856-9f10-2c8e5a7b6d34";
        private static final String IDP_SESSION = "7c1e9a52-6b48-4f03-8d75-1a9c2e4b8f60";

        /** RS256 signs with a 2048-bit key: 256 bytes, 342 base64url characters. */
        private static final int RS256_SIGNATURE_BYTES = 256;

        /** HS512 signs with a 512-bit MAC: 64 bytes, 86 base64url characters. */
        private static final int HS512_SIGNATURE_BYTES = 64;

        private static String jwt(String header, String claims, int signatureBytes) {
            Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
            byte[] signature = new byte[signatureBytes];
            new SecureRandom().nextBytes(signature);
            return encoder.encodeToString(header.getBytes(StandardCharsets.UTF_8)) + "."
                    + encoder.encodeToString(claims.getBytes(StandardCharsets.UTF_8)) + "."
                    + encoder.encodeToString(signature);
        }

        private static String accessToken() {
            return jwt(RS256_HEADER, """
                    {"exp":1785276000,"iat":1785275700,"jti":"onrtac:2f8d1c4b-7a93-4e15-9c62-8b0d5f3a1e77",\
                    "iss":"%s","aud":["account"],"sub":"%s","typ":"Bearer","azp":"integration-client",\
                    "sid":"%s","acr":"1","allowed-origins":["https://localhost:10443"],\
                    "realm_access":{"roles":["offline_access","default-roles-integration",\
                    "uma_authorization","user"]},"resource_access":{"account":{"roles":["manage-account",\
                    "manage-account-links","view-profile"]}},"scope":"openid email profile",\
                    "email_verified":true,"name":"Integration User","preferred_username":"integration-user",\
                    "given_name":"Integration","family_name":"User","email":"integration-user@example.com"}\
                    """.formatted(ISSUER, SUBJECT, IDP_SESSION), RS256_SIGNATURE_BYTES);
        }

        private static String refreshToken() {
            return jwt(HS512_HEADER, """
                    {"exp":1785277500,"iat":1785275700,"jti":"5c9e2b7a-1f43-4d86-b0a2-7e6d38c14f95",\
                    "iss":"%s","aud":"%s","sub":"%s","typ":"Refresh","azp":"integration-client",\
                    "sid":"%s","scope":"openid email profile"}\
                    """.formatted(ISSUER, ISSUER, SUBJECT, IDP_SESSION), HS512_SIGNATURE_BYTES);
        }

        private static String idToken() {
            return jwt(RS256_HEADER, """
                    {"exp":1785276000,"iat":1785275700,"auth_time":1785275699,\
                    "jti":"a1d7f3e0-9b24-4c58-8e16-6f0a3d9c7b52","iss":"%s","aud":"integration-client",\
                    "sub":"%s","typ":"ID","azp":"integration-client",\
                    "nonce":"Qn7xK2vL9pTdRa4WsYc0Bg","sid":"%s","at_hash":"jK8sLd0aTn5PbRc7Zu1WgH",\
                    "acr":"1","email_verified":true,"name":"Integration User",\
                    "preferred_username":"integration-user","given_name":"Integration",\
                    "family_name":"User","email":"integration-user@example.com"}\
                    """.formatted(ISSUER, SUBJECT, IDP_SESSION), RS256_SIGNATURE_BYTES);
        }

        private static SealedSessionPayload threeTokenSession() {
            byte[] nonceMaterial = new byte[32];
            new SecureRandom().nextBytes(nonceMaterial);
            return new SealedSessionPayload(accessToken(), refreshToken(), idToken(), SUBJECT,
                    IDP_SESSION, "1", Instant.parse("2026-07-27T09:59:59Z"), LOGIN,
                    Base64.getUrlEncoder().withoutPadding().encodeToString(nonceMaterial),
                    // The realm's granted scope, carried as the session's active scope set and — as
                    // after a fresh login — as its granted scope set too.
                    Set.of("openid", "email", "profile"), Set.of("openid", "email", "profile"));
        }

        @Test
        @DisplayName("Should seal a live access + refresh + ID token at or below the 3617-byte headroom floor")
        void shouldSealThreeTokenSessionWithinHeadroom() throws Exception {
            SealedSessionPayload session = threeTokenSession();
            int framedBytes = session.encode().length;

            String sealed = codec.seal(session);

            int sealedBytes = sealed.getBytes(StandardCharsets.UTF_8).length;
            // Reported, not merely asserted: the settlement report quotes these figures, and an
            // assertion message that only surfaces on failure cannot supply them.
            // cui-rewrite:disable CuiLogRecordPatternRecipe
            LOGGER.info("FORMAT_VERSION %s three-token measurement: framed plaintext %s bytes, "
                    + "sealed value %s bytes (%s percent of framed), headroom floor %s bytes, "
                    + "browser-safe value budget %s bytes; the %s-character session nonce is "
                    + "random and incompressible and is a fixed floor on the ratio",
                    SealedSessionCookieCodec.FORMAT_VERSION, framedBytes, sealedBytes,
                    // Locale.ROOT: the report quotes this figure, and a locale-dependent decimal
                    // comma would make the same run read differently on a different machine.
                    String.format(Locale.ROOT, "%.1f", 100.0 * sealedBytes / framedBytes),
                    HEADROOM_FLOOR, SealedSessionCookieCodec.BROWSER_SAFE_COOKIE_VALUE_BUDGET,
                    SESSION_NONCE_CHARACTERS);
            assertTrue(sealedBytes <= HEADROOM_FLOOR, () -> String.format(Locale.ROOT, """
                    a three-token session must seal to at most %d bytes — the %d-byte browser-safe value \
                    budget less a 10%% headroom reserve — but it sealed to %d.
                    Framed plaintext: %d bytes. Sealed value: %d bytes, i.e. %.1f%% of the framed size \
                    after deflation and the single outer base64url.
                    The %d-character session nonce is random and incompressible, so it is a fixed floor \
                    on any ratio this pipeline can reach.\
                    """, HEADROOM_FLOOR, SealedSessionCookieCodec.BROWSER_SAFE_COOKIE_VALUE_BUDGET,
                    sealedBytes, framedBytes, sealedBytes, 100.0 * sealedBytes / framedBytes,
                    SESSION_NONCE_CHARACTERS));
        }

        @Test
        @DisplayName("Should keep the whole emitted Set-Cookie header inside the browser's per-cookie guarantee")
        void shouldEmitADeliverableHeader() throws Exception {
            SealedSessionPayload session = threeTokenSession();

            String header = codec.toSetCookieHeader(codec.seal(session), LOGIN, LOGIN);

            int headerBytes = header.getBytes(StandardCharsets.UTF_8).length;
            assertTrue(headerBytes <= SealedSessionCookieCodec.BROWSER_PER_COOKIE_HEADER_GUARANTEE,
                    () -> "the value budget is not the browser's budget: what has to fit 4096 is the whole "
                            + "Set-Cookie header, and this one is " + headerBytes + " bytes");
        }

        @Test
        @DisplayName("Should round-trip the three-token session, so the measurement is of a usable value")
        void shouldRoundTripTheThreeTokenSession() throws Exception {
            SealedSessionPayload session = threeTokenSession();

            assertEquals(Optional.of(new Unsealed(session)), codec.unseal(codec.seal(session)),
                    "a size that no longer unseals would be a meaningless measurement");
        }
    }

    @Nested
    @DisplayName("Set-Cookie hardening and lifetime")
    class SetCookieHeader {

        @Test
        @DisplayName("Should emit the landed hardening attributes")
        void shouldEmitHardenedAttributes() throws Exception {
            String header = codec.toSetCookieHeader(codec.seal(payload()), LOGIN, LOGIN);

            assertTrue(header.startsWith(COOKIE_NAME + "="), header);
            assertTrue(header.contains("Path=/"), header);
            assertTrue(header.contains("Secure"), header);
            assertTrue(header.contains("HttpOnly"), header);
            assertTrue(header.contains("SameSite=Lax"), header);
        }

        @Test
        @DisplayName("Should set Max-Age to the remaining lifetime, so a re-seal never extends the session")
        void shouldSetMaxAgeToRemainingLifetime() throws Exception {
            String sealed = codec.seal(payload());
            Instant halfway = LOGIN.plus(TTL.dividedBy(2));

            String atLogin = codec.toSetCookieHeader(sealed, LOGIN, LOGIN);
            String atHalfway = codec.toSetCookieHeader(sealed, LOGIN, halfway);

            assertTrue(atLogin.contains("Max-Age=" + TTL.toSeconds()), atLogin);
            assertTrue(atHalfway.contains("Max-Age=" + TTL.dividedBy(2).toSeconds()),
                    "a re-seal halfway through the session carries only the remaining lifetime: " + atHalfway);
        }

        @Test
        @DisplayName("Should clamp Max-Age at zero past the absolute deadline")
        void shouldClampMaxAgeAtZero() throws Exception {
            String header = codec.toSetCookieHeader(codec.seal(payload()), LOGIN, LOGIN.plus(TTL).plusSeconds(60));

            assertTrue(header.contains("Max-Age=0"), header);
        }

        @Test
        @DisplayName("Should clear the cookie with an immediate expiry")
        void shouldClearCookie() {
            String header = codec.toClearingSetCookieHeader();

            assertTrue(header.startsWith(COOKIE_NAME + "=;"), header);
            assertTrue(header.contains("Max-Age=0"), header);
        }
    }

    /**
     * The {@code Set-Cookie} overhead derivation — the single source every browser-deliverability
     * comparison in the gateway goes through.
     * <p>
     * These rows are the anti-drift guard the derivation's javadoc promises. The overhead used to be
     * a fixed 77 while {@link SealedSessionCookieCodec#toSetCookieHeader} assembled the header from
     * the <em>configured</em> cookie name and TTL, so a gateway running either off the default
     * emitted a larger header than every guard believed. Pinning the arithmetic against a header the
     * codec actually formatted is what makes a change to one of them alone impossible to land quietly.
     */
    @Nested
    @DisplayName("Set-Cookie header overhead derivation")
    class HeaderOverhead {

        static Stream<Arguments> configurations() {
            return Stream.of(
                    Arguments.of("the default name and a four-digit Max-Age",
                            "__Host-sheriff-session", Duration.ofSeconds(3600)),
                    Arguments.of("the default name and a five-digit Max-Age",
                            "__Host-sheriff-session", Duration.ofSeconds(86_400)),
                    Arguments.of("the shorter name the documented examples use",
                            "__Host-sheriff", Duration.ofSeconds(3600)),
                    Arguments.of("a non-ASCII cookie name, where a byte differs from a code unit",
                            "__Host-sheriff-名", Duration.ofSeconds(3600)),
                    Arguments.of("a cookie name well past the default length",
                            "__Host-a-considerably-longer-session-cookie-name", Duration.ofHours(8)),
                    Arguments.of("a single-digit Max-Age", "s", Duration.ofSeconds(9)),
                    Arguments.of("a seven-digit Max-Age", "__Host-sheriff-session", Duration.ofDays(30)));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("configurations")
        @DisplayName("Should report exactly the bytes the formatted header wraps around the value")
        void shouldMatchTheFormattedHeader(String label, String cookieName, Duration ttl) throws Exception {
            // Arrange — at the login instant Max-Age carries the full TTL, which is the widest the
            // attribute ever gets, so this is the case the derivation must reproduce exactly.
            SealedSessionCookieCodec configured =
                    new SealedSessionCookieCodec(cookieName, ISSUER, CLIENT_ID, ttl, BUDGET, key, KEY_ID);
            String sealed = configured.seal(payload());

            // Act
            String header = configured.toSetCookieHeader(sealed, LOGIN, LOGIN);

            // Assert
            assertEquals(header.getBytes(StandardCharsets.UTF_8).length
                    - sealed.getBytes(StandardCharsets.UTF_8).length,
                    SealedSessionCookieCodec.setCookieHeaderOverhead(cookieName, ttl),
                    () -> "the derivation must count the same bytes the assembly emits: " + header);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("configurations")
        @DisplayName("Should never understate the overhead once Max-Age has shrunk below the full TTL")
        void shouldBoundEveryLaterHeader(String label, String cookieName, Duration ttl) throws Exception {
            // A re-seal mid-session carries a smaller remaining lifetime and therefore possibly fewer
            // Max-Age digits. A deliverability guard must not report a header smaller than one the
            // gateway can actually send, so the derivation is an upper bound over the whole session.
            SealedSessionCookieCodec configured =
                    new SealedSessionCookieCodec(cookieName, ISSUER, CLIENT_ID, ttl, BUDGET, key, KEY_ID);
            String sealed = configured.seal(payload());
            int derived = SealedSessionCookieCodec.setCookieHeaderOverhead(cookieName, ttl);

            String halfway = configured.toSetCookieHeader(sealed, LOGIN, LOGIN.plus(ttl.dividedBy(2)));
            String expired = configured.toSetCookieHeader(sealed, LOGIN, LOGIN.plus(ttl).plusSeconds(60));

            assertTrue(halfway.getBytes(StandardCharsets.UTF_8).length
                    - sealed.getBytes(StandardCharsets.UTF_8).length <= derived, halfway);
            assertTrue(expired.getBytes(StandardCharsets.UTF_8).length
                    - sealed.getBytes(StandardCharsets.UTF_8).length <= derived, expired);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("configurations")
        @DisplayName("Should never emit a Max-Age above the configured TTL, even when now precedes the login instant")
        void shouldCapMaxAgeAtTheConfiguredTtl(String label, String cookieName, Duration ttl) throws Exception {
            // A clock reading BEFORE the login instant makes the naive remaining lifetime exceed the
            // configured TTL, which both emits a longer-lived cookie than configured and can add a
            // Max-Age digit the derivation did not count. The cap is what the javadoc already claims
            // ("at most sessionTtl"); this control is what makes the claim true rather than stated.
            SealedSessionCookieCodec configured =
                    new SealedSessionCookieCodec(cookieName, ISSUER, CLIENT_ID, ttl, BUDGET, key, KEY_ID);
            String sealed = configured.seal(payload());
            int derived = SealedSessionCookieCodec.setCookieHeaderOverhead(cookieName, ttl);

            String beforeLogin = configured.toSetCookieHeader(sealed, LOGIN, LOGIN.minusSeconds(1));

            assertTrue(beforeLogin.contains("; Max-Age=" + ttl.toSeconds() + ";"),
                    () -> "Max-Age must be capped at the configured TTL: " + beforeLogin);
            assertTrue(beforeLogin.getBytes(StandardCharsets.UTF_8).length
                    - sealed.getBytes(StandardCharsets.UTF_8).length <= derived, beforeLogin);
        }

        @Test
        @DisplayName("Should keep the documented default-configuration constant equal to the derivation")
        void shouldPinTheDefaultConfigurationConstant() {
            // Twenty-two bytes of default cookie name, one for the separator, ten for the Max-Age
            // attribute label, four for a four-digit lifetime, and forty for the hardening
            // attributes: seventy-seven in total. The figure is spelled here independently of the
            // production arithmetic because it is the number the operator-facing catalogue quotes.
            assertEquals(77, SealedSessionCookieCodec.DEFAULT_SET_COOKIE_HEADER_OVERHEAD);
            assertEquals(SealedSessionCookieCodec.DEFAULT_SET_COOKIE_HEADER_OVERHEAD,
                    SealedSessionCookieCodec.setCookieHeaderOverhead(
                            "__Host-sheriff-session", Duration.ofSeconds(3600)),
                    "the default-configuration constant is the derivation's default-configuration case");
            assertEquals(4019, SealedSessionCookieCodec.BROWSER_SAFE_COOKIE_VALUE_BUDGET);
            assertEquals(SealedSessionCookieCodec.BROWSER_SAFE_COOKIE_VALUE_BUDGET,
                    SealedSessionCookieCodec.DEFAULT_COOKIE_VALUE_BUDGET,
                    "the shipped default IS the browser-safe budget: a default above it puts every "
                            + "gateway that declares nothing into the band where the emitted header is "
                            + "past the guarantee and nothing says so");
        }

        @Test
        @DisplayName("Should refuse a blank or absent cookie name rather than derive a nonsense overhead")
        void shouldRefuseUnusableInputs() {
            Duration oneSecond = Duration.ofSeconds(1);
            assertThrows(IllegalArgumentException.class,
                    () -> SealedSessionCookieCodec.setCookieHeaderOverhead("  ", oneSecond));
            assertThrows(NullPointerException.class,
                    () -> SealedSessionCookieCodec.setCookieHeaderOverhead(COOKIE_NAME, null));
        }
    }

    @Nested
    @DisplayName("Cookie header reading")
    class Reading {

        @Test
        @DisplayName("Should read the sealed value out of a Cookie header among other cookies")
        void shouldReadSealedValue() {
            String header = "other=1; " + COOKIE_NAME + "=sealed-value; another=2";

            assertEquals(Optional.of("sealed-value"), codec.readSealedValue(header));
        }

        @Test
        @DisplayName("Should read nothing from an absent, blank, empty-valued, or unrelated Cookie header")
        void shouldReadNothingWithoutTheCookie() {
            assertTrue(codec.readSealedValue(null).isEmpty());
            assertTrue(codec.readSealedValue("   ").isEmpty());
            assertTrue(codec.readSealedValue("other=1").isEmpty());
            assertTrue(codec.readSealedValue(COOKIE_NAME + "=").isEmpty());
        }
    }

    @Nested
    @DisplayName("No secret disclosure")
    class NoSecretDisclosure {

        @Test
        @DisplayName("Should keep token material out of the emitted Set-Cookie header")
        void shouldNotLeakTokensIntoTheHeader() throws Exception {
            String header = codec.toSetCookieHeader(codec.seal(payload()), LOGIN, LOGIN);

            assertFalse(header.contains(ACCESS_TOKEN), "the access token is sealed, never emitted in the clear");
            assertFalse(header.contains(REFRESH_TOKEN), "the refresh token is sealed, never emitted in the clear");
            assertFalse(header.contains(ID_TOKEN), "the ID token is sealed, never emitted in the clear");
        }

        @Test
        @DisplayName("Should keep key material out of the exception message on an oversized seal")
        void shouldNotLeakKeyMaterialIntoTheOverBudgetMessage() {
            String huge = incompressible(BUDGET * 4);
            SealedSessionPayload oversized = new SealedSessionPayload(huge, null, ID_TOKEN, SUB,
                    null, null, null, LOGIN, SESSION_NONCE, Set.of(), Set.of());

            CookieSizeBudgetExceededException thrown =
                    assertThrows(CookieSizeBudgetExceededException.class, () -> codec.seal(oversized));

            assertFalse(thrown.getMessage().contains(huge), "the offending payload is never echoed");
            assertFalse(thrown.getMessage().contains(ID_TOKEN), "no token material appears in the message");
        }
    }

    /**
     * The rejection WARN is bounded: one catalogued record per disposition per codec, every repeat
     * at DEBUG.
     * <p>
     * {@code unseal} runs per request and is reached before the caller is authenticated, so an
     * unconditional WARN is a log-amplification lever any client can pull with a junk cookie — and
     * one that fires without any attacker for a whole re-authentication window after a key change,
     * because with a single sealing key every still-live cookie takes the {@code unknown-key-id}
     * branch on every one of its requests.
     */
    @Nested
    @DisplayName("Bounded rejection logging")
    class BoundedRejectionLogging {

        /** Far more repeats than any bound under test, so an unlatched record could not pass. */
        private static final int REPEATS = 50;

        private static final String MALFORMED = "malformed";
        private static final String UNKNOWN_KEY_ID = "unknown-key-id";
        private static final String AUTHENTICATION_TAG = "authentication-tag";

        @Test
        @DisplayName("Should record ONE WARN for a whole re-authentication window of withdrawn-key cookies")
        void shouldLatchTheUnknownKeyIdWarn() throws Exception {
            SealedSessionCookieCodec beforeTheKeyChange =
                    new SealedSessionCookieCodec(COOKIE_NAME, ISSUER, CLIENT_ID, TTL, BUDGET, aesKey((byte) 0x33), WITHDRAWN_KEY_ID);
            String sealedUnderWithdrawnKey = beforeTheKeyChange.seal(payload());

            for (int request = 0; request < REPEATS; request++) {
                assertTrue(codec.unseal(sealedUnderWithdrawnKey).isEmpty(), "every attempt is still 'no session'");
            }

            LogAsserts.assertSingleLogMessagePresentContaining(TestLogLevel.WARN, UNKNOWN_KEY_ID);
            LogAsserts.assertSingleLogMessagePresentContaining(TestLogLevel.WARN,
                    BffLogMessages.WARN.COOKIE_UNSEAL_REJECTED.resolveIdentifierString());
        }

        @Test
        @DisplayName("Should record ONE WARN however many junk cookies an unauthenticated client sends")
        void shouldLatchTheMalformedWarnAgainstAnUnauthenticatedClient() {
            for (int request = 0; request < REPEATS; request++) {
                assertTrue(codec.unseal("not base64 ~~~").isEmpty(), "a junk cookie is 'no session'");
            }

            LogAsserts.assertSingleLogMessagePresentContaining(TestLogLevel.WARN, MALFORMED);
        }

        @Test
        @DisplayName("Should still record each distinct disposition once, so no rejection class is silenced")
        void shouldRecordEachDispositionOnce() throws Exception {
            String tampered = flipByteAt(codec.seal(payload()), 14);

            for (int request = 0; request < REPEATS; request++) {
                codec.unseal("not base64 ~~~");
                codec.unseal(tampered);
            }

            LogAsserts.assertSingleLogMessagePresentContaining(TestLogLevel.WARN, MALFORMED);
            LogAsserts.assertSingleLogMessagePresentContaining(TestLogLevel.WARN, AUTHENTICATION_TAG);
        }
    }
}
