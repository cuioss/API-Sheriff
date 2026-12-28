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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;


import de.cuioss.sheriff.gateway.bff.BffLogMessages;
import de.cuioss.sheriff.gateway.bff.KeyFiles;
import de.cuioss.tools.logging.CuiLogger;
import org.jspecify.annotations.Nullable;

/**
 * The cookie-mode sealing key material (D2b, {@code session.mode: cookie}), resolved at boot into
 * one of two first-class, fully supported production modes.
 * <p>
 * <strong>(a) {@link Mode#PROVIDED}.</strong> The operator named a key file with
 * {@code oidc.session.key_file}, so the configuration carries a location and never key material
 * (ADR-0072). The file holds one line of base64 — the standard alphabet of RFC 4648 section 4 —
 * that decodes to exactly 32 bytes; whitespace around that line, a trailing LF or CRLF included, is
 * allowed and stripped, and nothing else is. One command creates a valid file:
 * <pre>{@code openssl rand -base64 32 > session.key}</pre>
 * A key of the right length that is plainly a placeholder — one byte or one block of up to 16 bytes repeated,
 * the all-zero key included, or a counting sequence — is refused as well: such a file is a template
 * nobody replaced, and anyone who knows the template could seal a session of their own.
 * The file is read once, bounded to {@value #MAX_KEY_FILE_BYTES} bytes, through the read it shares
 * with the signing-key files ({@link KeyFiles}); the PEM parser of those files is never reached. Every
 * refusal names the field and the defect — never the path, the file content or a decoder message.
 * <p>
 * <strong>(b) {@link Mode#GENERATED}.</strong> Cookie mode is configured with no
 * {@code session.key_file}, so a fresh AES-256 key is generated from {@link SecureRandom} at boot and
 * INFO {@code COOKIE_KEY_GENERATED} records the fact — the mode only, never the material. This mode
 * carries two caveats the operator must accept: <em>every session is dropped on restart</em>, and
 * <em>the key cannot be shared across replicas</em>, so a multi-replica deployment must give every
 * replica the same key file.
 * <p>
 * Exactly one sealing key is ever active — there is no decrypt-only companion key and no in-flight
 * rotation state. Replacing the configured key is therefore a clean break: every cookie still sealed
 * under the withdrawn key unseals to "no session" and the browser simply re-authenticates. Which
 * check refuses such a cookie depends on the two keys. The key id is one byte, so 255 of 256
 * replacement keys carry another id than the withdrawn key and the cookie is refused at the key-id
 * gate, as a key id the gateway does not hold; the remaining one carries the same id, and the cookie
 * is refused by the authentication tag instead. The refusal is certain either way; only the recorded
 * disposition differs ({@code unknown-key-id} or {@code authentication-tag}).
 * <p>
 * <strong>One configured key, three derived uses.</strong> The sealing key seals the session cookie.
 * The identity salt, the key id and the key of the activity cookie are each derived from it under a
 * fixed label of their own, so they need no operator input, differ from the sealing key and from each
 * other, and are the same in every deployment that holds the same sealing key. Replacing the sealing
 * key replaces all of them.
 * <p>
 * The type never logs, serialises, or {@link #toString()}s key bytes; the material is reachable only
 * through {@link #codec(String, String, String, Duration, int)}, {@link #activityCodec(String)} and
 * {@link #identitySalt()}, all of which consume it without disclosing it.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class CookieKeyMaterial {

    private static final CuiLogger LOGGER = new CuiLogger(CookieKeyMaterial.class);

    private static final String ALGORITHM = "AES";
    private static final int AES_256_KEY_BYTES = 32;
    private static final int AES_256_KEY_BITS = AES_256_KEY_BYTES * 8;
    private static final String DIGEST_ALGORITHM = "SHA-256";
    private static final String IDENTITY_SALT_LABEL = "api-sheriff:cookie-session-identity:v1";
    private static final String KEY_ID_LABEL = "api-sheriff:cookie-key-id:v1";
    private static final String ACTIVITY_KEY_LABEL = "api-sheriff:cookie-session-activity-mac-key:v1";
    private static final String ACTIVITY_KEY_ALGORITHM = "HmacSHA256";
    private static final String KEY_FILE_FIELD = "oidc.session.key_file";

    /** The longest repeated block {@link #isPlaceholder} looks for: half of the key. */
    private static final int LONGEST_PLACEHOLDER_PERIOD = AES_256_KEY_BYTES / 2;

    private static final String PLACEHOLDER_DEFECT = "holds a placeholder key — a repeated byte or block of "
            + "up to 16 bytes, or a counting sequence — and not random key material; create one with "
            + "'openssl rand -base64 32'";

    /**
     * The upper bound, in bytes, of a provided key file: one 44-character base64 line of a 32-byte
     * key plus ample room for the whitespace around it.
     */
    static final int MAX_KEY_FILE_BYTES = 256;

    private final Mode mode;
    private final SecretKey currentKey;

    private CookieKeyMaterial(Mode mode, SecretKey currentKey) {
        this.mode = mode;
        this.currentKey = currentKey;
    }

    /**
     * Resolves the configured key file into the active key material.
     *
     * @param keyFile the already-substituted {@code oidc.session.key_file} value — the path of the
     *                key file — or {@code null} to select {@link Mode#GENERATED}
     * @return the resolved material
     * @throws IllegalStateException when the provided file is missing, unreadable, not a regular file
     *                               or larger than {@value #MAX_KEY_FILE_BYTES} bytes, holds no key,
     *                               is not one line of base64, does not decode to exactly 32 bytes,
     *                               or holds a placeholder key
     */
    public static CookieKeyMaterial resolve(@Nullable String keyFile) {
        if (keyFile == null) {
            SecretKey generated = generateKey();
            LOGGER.info(BffLogMessages.INFO.COOKIE_KEY_GENERATED, Mode.GENERATED.diagnosticName());
            return new CookieKeyMaterial(Mode.GENERATED, generated);
        }
        byte[] content = KeyFiles.readBounded(keyFile, KEY_FILE_FIELD, MAX_KEY_FILE_BYTES);
        return new CookieKeyMaterial(Mode.PROVIDED, decodeKey(content));
    }

    /**
     * @return the active key-material mode, for the startup diagnostic and the producer's reporting
     */
    public Mode mode() {
        return mode;
    }

    /**
     * Builds the sealed-cookie codec over this material's one sealing key.
     *
     * @param cookieName          the session-cookie name bound into the associated data
     * @param issuer              the resolved issuer of the identity provider, bound into the
     *                            associated data
     * @param clientId            the resolved OIDC client id, bound into the associated data
     * @param sessionTtl          the absolute session lifetime from login
     * @param maxCookieValueBytes the configured sealed cookie-value size budget
     * @return the codec sealing and unsealing under the current key
     */
    public SealedSessionCookieCodec codec(String cookieName, String issuer, String clientId, Duration sessionTtl,
            int maxCookieValueBytes) {
        return new SealedSessionCookieCodec(cookieName, issuer, clientId, sessionTtl, maxCookieValueBytes,
                currentKey, currentKeyId());
    }

    /**
     * Builds the codec of the activity cookie that accompanies the named session cookie, over a key
     * that exists for that cookie alone.
     * <p>
     * <strong>Why not the sealing key.</strong> The activity cookie is authenticated with
     * HMAC-SHA-256, the session cookie is sealed with AES-GCM, and one key is used for one algorithm
     * only. The activity key is therefore derived from the sealing key under a fixed label, the way
     * the identity salt and the key id are. How often the activity cookie is written is decided by
     * the client, so the key that protects tokens takes no part in it.
     * <p>
     * The derived key bytes never leave this type: they go straight into the codec.
     *
     * @param cookieName the session-cookie name; the activity cookie is named after it
     * @return the codec signing and verifying the activity cookie under the derived activity key
     */
    public SessionActivityCookieCodec activityCodec(String cookieName) {
        SecretKey activityKey = activityKey();
        return new SessionActivityCookieCodec(cookieName, activityKey, keyIdOf(activityKey));
    }

    /**
     * Derives the HMAC-SHA-256 key of the activity cookie: the SHA-256 digest of a fixed label and the
     * sealing key. The same sealing key always yields the same activity key, and the digest cannot be
     * turned back into the sealing key.
     */
    private SecretKey activityKey() {
        try {
            MessageDigest digest = MessageDigest.getInstance(DIGEST_ALGORITHM);
            digest.update(ACTIVITY_KEY_LABEL.getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(digest.digest(currentKey.getEncoded()), ACTIVITY_KEY_ALGORITHM);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(
                    DIGEST_ALGORITHM + " is required to derive the cookie-mode activity key", unavailable);
        }
    }

    /**
     * @return the key id every value sealed under the current key is stamped with
     */
    public byte currentKeyId() {
        return keyIdOf(currentKey);
    }

    /**
     * Derives a key's wire id from the key itself, so a given key carries the same id in every
     * deployment that holds it.
     * <p>
     * Deriving the id from the key — rather than fixing it positionally — is what lets a key change be
     * told apart on the wire: a cookie sealed under the withdrawn key still carries the withdrawn key's
     * id, so {@link SealedSessionCookieCodec#unseal} refuses it at the key-id gate before a {@link
     * javax.crypto.Cipher} is even constructed. A positional id would instead hand every such cookie
     * to the replacement key and fall through to an authentication-tag failure.
     * <p>
     * <strong>The id is a hint, not the control.</strong> It is one byte, so two unrelated keys share
     * it with a probability of 1 in 256. A cookie sealed under a withdrawn key of the same id passes
     * the key-id gate and is refused by the authentication tag: it is refused all the same, but under
     * the {@code authentication-tag} disposition and not as an unknown key id. What keeps a withdrawn
     * key out is the tag, for every key.
     */
    private static byte keyIdOf(SecretKey key) {
        try {
            MessageDigest digest = MessageDigest.getInstance(DIGEST_ALGORITHM);
            digest.update(KEY_ID_LABEL.getBytes(StandardCharsets.UTF_8));
            return digest.digest(key.getEncoded())[0];
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(DIGEST_ALGORITHM + " is required to derive the cookie-mode key id",
                    unavailable);
        }
    }

    /**
     * Derives the per-gateway salt keying the cookie-mode session identity. It is bound to the
     * current sealing key, so it needs no operator input and cannot be recomputed off-gateway; the
     * key bytes never leave this type.
     *
     * @return a fresh copy of the derived salt
     */
    public byte[] identitySalt() {
        try {
            MessageDigest digest = MessageDigest.getInstance(DIGEST_ALGORITHM);
            digest.update(IDENTITY_SALT_LABEL.getBytes(StandardCharsets.UTF_8));
            return digest.digest(currentKey.getEncoded());
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(
                    DIGEST_ALGORITHM + " is required to derive the cookie-mode session identity salt", unavailable);
        }
    }

    /**
     * The sealing key's length in bytes — the crypto-strength fact, carrying none of the material.
     * <p>
     * Package-private on purpose: it exists so a test can assert the AES-256 key <em>length</em>
     * directly. The derived {@link #identitySalt()} cannot stand in for that: it is a fixed-width
     * SHA-256 digest, so it measures 32 bytes for a 128-bit key exactly as for a 256-bit one.
     *
     * @return the current sealing key's encoded length in bytes, always {@value #AES_256_KEY_BYTES}
     */
    int currentKeyLengthBytes() {
        return currentKey.getEncoded().length;
    }

    /**
     * Overridden to expose only the non-sensitive mode — never key material.
     *
     * @return the redacted description
     */
    @Override
    public String toString() {
        return "CookieKeyMaterial[mode=%s]".formatted(mode.diagnosticName());
    }

    private static SecretKey generateKey() {
        try {
            KeyGenerator generator = KeyGenerator.getInstance(ALGORITHM);
            generator.init(AES_256_KEY_BITS, new SecureRandom());
            return generator.generateKey();
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(ALGORITHM + " is required to generate the cookie-mode sealing key",
                    unavailable);
        }
    }

    /**
     * Decodes the content of a provided key file. The token is decoded straight from the file's
     * bytes, so the key material never becomes an immutable {@link String} that could not be wiped.
     * The buffers this class owns are zeroed before this method returns: the file content it is
     * handed, the stripped token copy and the decoded bytes; the {@link SecretKeySpec} keeps its own
     * copy. Copies held by the JDK are not wiped — the internal buffers of the file read, and the copy
     * each {@link SecretKey#getEncoded()} call returns. A byte outside ASCII lies outside the base64
     * alphabet. The strict standard decoder refuses any whitespace or line break inside the token, so
     * a multi-line value or a PEM block is refused. A key of the right length that is a placeholder
     * pattern ({@link #isPlaceholder}) is refused after the length check.
     */
    private static SecretKey decodeKey(byte[] content) {
        byte[] decoded;
        try {
            decoded = decodeToken(content);
        } finally {
            Arrays.fill(content, (byte) 0);
        }
        try {
            if (decoded.length != AES_256_KEY_BYTES) {
                throw refusal("decodes to %d bytes; it must decode to exactly %d bytes (AES-256)"
                        .formatted(decoded.length, AES_256_KEY_BYTES));
            }
            if (isPlaceholder(decoded)) {
                throw refusal(PLACEHOLDER_DEFECT);
            }
            // SecretKeySpec keeps its own copy, so the decoded bytes are wiped below.
            return new SecretKeySpec(decoded, ALGORITHM);
        } finally {
            Arrays.fill(decoded, (byte) 0);
        }
    }

    /**
     * Whether a key of the right length is plainly a placeholder and not random material: one block
     * of at most {@value #LONGEST_PLACEHOLDER_PERIOD} bytes repeated over the whole key — which covers
     * the all-zero key and any other single repeated byte — or a counting sequence, in which each byte
     * differs from the one before it by the same amount.
     * <p>
     * The test refuses a template, it does not measure randomness: a key derived from a passphrase or
     * drawn from a weak generator passes. A key from a sound generator matches either pattern with a
     * probability of about 2<sup>-128</sup>, so no generated key is refused. The refusal names the
     * defect only, never a byte of the key.
     */
    private static boolean isPlaceholder(byte[] key) {
        return repeatsABlock(key) || countsInEqualSteps(key);
    }

    private static boolean repeatsABlock(byte[] key) {
        for (int period = 1; period <= LONGEST_PLACEHOLDER_PERIOD; period++) {
            if (repeatsWithPeriod(key, period)) {
                return true;
            }
        }
        return false;
    }

    private static boolean repeatsWithPeriod(byte[] key, int period) {
        for (int index = period; index < key.length; index++) {
            if (key[index] != key[index - period]) {
                return false;
            }
        }
        return true;
    }

    private static boolean countsInEqualSteps(byte[] key) {
        byte step = (byte) (key[1] - key[0]);
        for (int index = 2; index < key.length; index++) {
            if ((byte) (key[index] - key[index - 1]) != step) {
                return false;
            }
        }
        return true;
    }

    /**
     * Strips the ASCII whitespace around the token and base64-decodes it with the strict standard
     * decoder, wiping the stripped token copy before returning.
     */
    private static byte[] decodeToken(byte[] content) {
        int start = 0;
        int end = content.length;
        while (start < end && isAsciiWhitespace(content[start])) {
            start++;
        }
        while (end > start && isAsciiWhitespace(content[end - 1])) {
            end--;
        }
        if (start == end) {
            throw refusal("holds no key");
        }
        byte[] token = Arrays.copyOfRange(content, start, end);
        try {
            return Base64.getDecoder().decode(token);
        } catch (IllegalArgumentException _) {
            // The decoder's text names the offending character of the key material — name the field
            // and the defect, never chain the cause.
            throw refusal("is not one line of base64");
        } finally {
            Arrays.fill(token, (byte) 0);
        }
    }

    /**
     * Whether a byte is ASCII whitespace that may surround the token — space, tab, line feed, vertical
     * tab, form feed and carriage return. Any other byte, a control character included, stays and is
     * refused by the decoder.
     */
    private static boolean isAsciiWhitespace(byte value) {
        return value == ' ' || value == '\t' || value == '\n' || value == 0x0B || value == '\f' || value == '\r';
    }

    private static IllegalStateException refusal(String defect) {
        return new IllegalStateException(KEY_FILE_FIELD + " " + defect);
    }

    /**
     * The two first-class cookie key-material modes.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    public enum Mode {

        /** The operator named {@code session.key_file}, so sessions survive a restart and replicas share them. */
        PROVIDED("provided key file"),

        /** No key was configured, so one was generated at startup and is lost on restart. */
        GENERATED("generated on startup");

        private final String diagnosticName;

        Mode(String diagnosticName) {
            this.diagnosticName = diagnosticName;
        }

        /**
         * @return the bounded, non-sensitive name this mode is reported under in diagnostics
         */
        public String diagnosticName() {
            return diagnosticName;
        }
    }
}
