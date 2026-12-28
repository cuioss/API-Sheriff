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
package de.cuioss.sheriff.gateway.config.validation.rule;

import static de.cuioss.sheriff.gateway.config.validation.rule.RuleSupport.GATEWAY_FILE;
import static de.cuioss.sheriff.gateway.config.validation.rule.RuleSupport.renderForMessage;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;


import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationRecord;
import de.cuioss.sheriff.gateway.bff.reserved.ReservedPathRegistry;
import de.cuioss.sheriff.gateway.bff.reserved.ReservedPathRegistry.ReservedEndpoint;
import de.cuioss.sheriff.gateway.config.RouteTableBuilder;
import de.cuioss.sheriff.gateway.config.load.ConfigError;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.OidcConfig;
import de.cuioss.sheriff.gateway.http.LocationPathReview;
import de.cuioss.sheriff.gateway.http.PathParameterPolicy;
import de.cuioss.sheriff.token.client.config.BackChannelOriginValidator;
import de.cuioss.sheriff.token.commons.transport.EgressHostValidator;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * The boot-time {@link ValidationRule}s that judge how the gateway's OIDC client authenticates to the
 * identity provider, where it dials it, and where it sends a browser back to.
 * <p>
 * The client-authentication rule ({@link #validateClientAuthentication}) refuses a document that
 * declares both {@code oidc.client_secret} and {@code oidc.client_authentication.key_file}, since the
 * two select different client authentications, and a declared {@code oidc.client_secret} that resolves
 * to a blank value. The schema does not encode the exclusion; this rule owns it, because its message has
 * to name both keys.
 * <p>
 * The signing-key separation rule ({@link #validateSigningKeyFilesDistinct}) refuses, in the
 * key-based mode, a document whose {@code oidc.client_authentication.key_file} and
 * {@code oidc.sender_constraint.key_file} name the same file: the client assertion and the DPoP proofs
 * must be signed with different keys (FAPI 2.0 section 6.8). It reads no key material: when both
 * files exist the file system decides whether they are one file, so a link to the other key file is
 * refused here; when a file is missing, only a pair whose spelling proves one file is refused. The same
 * key provided in two different files, or reached through two paths this rule cannot prove to be one
 * file, is refused where the runtime is assembled, once both keys are read.
 * <p>
 * The back-channel origin rule ({@link #validateBackChannelOrigin}) holds
 * {@code oidc.back_channel_origin} to a bare {@code http}/{@code https} origin, admits an {@code http}
 * origin only under {@code oidc.back_channel_allow_insecure_http: true}, and refuses that opt-in when
 * there is nothing to opt in for — each refusal on its key's own pointer, in fixed text. The cleartext
 * WARN for an admitted {@code http} origin is emitted where the runtime is assembled, not here: this
 * class logs nothing.
 * <p>
 * The default-return-URL rule ({@link #validateDefaultReturnUrl}) requires a declared
 * {@code oidc.login.default_return_url} to be same-origin with {@code oidc.redirect_uri}, judged by the
 * predicate the runtime applies to a request-supplied return target, and to name no reserved OIDC path.
 * <p>
 * The logout-landing rule ({@link #validateLogoutFinalRedirect}) holds a declared
 * {@code oidc.logout.final_redirect} to a gateway path or an absolute {@code http}/{@code https} URL,
 * and refuses one that names a reserved OIDC path other than the login path.
 * <p>
 * Every rule appends file- and pointer-annotated {@link ConfigError}s to the shared list and never fails
 * fast (ADR-0009). Stateless, and free of framework dependencies as the pre-boot rule requires of this
 * package (ADR-0061, ADR-0062).
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@UtilityClass
public class OidcClientRules {

    private static final String OIDC_CLIENT_SECRET_POINTER = "/oidc/client_secret";
    // java:S1075 — a fixed JSON-pointer into the config document (schema key), not a customizable URI/filesystem path.
    @SuppressWarnings("java:S1075")
    private static final String OIDC_SENDER_CONSTRAINT_KEY_FILE_POINTER = "/oidc/sender_constraint/key_file";
    // java:S1075 — a fixed JSON-pointer into the config document (schema key), not a customizable URI/filesystem path.
    @SuppressWarnings("java:S1075")
    private static final String OIDC_LOGIN_DEFAULT_RETURN_URL_POINTER = "/oidc/login/default_return_url";
    // java:S1075 — a fixed JSON-pointer into the config document (schema key), not a customizable URI/filesystem path.
    @SuppressWarnings("java:S1075")
    private static final String OIDC_LOGOUT_FINAL_REDIRECT_POINTER = "/oidc/logout/final_redirect";
    private static final String OIDC_BACK_CHANNEL_ORIGIN_POINTER = "/oidc/back_channel_origin";

    /** A run of {@code /}, folded to one before a landing target is compared with a reserved path. */
    private static final Pattern SLASH_RUN = Pattern.compile("/{2,}");
    /** A host label a browser reads as a number: decimal or octal digits, or {@code 0x} hexadecimal. */
    private static final Pattern NUMERIC_LABEL = Pattern.compile("\\d+|0[xX][0-9a-fA-F]*");
    private static final String IPV4_OCTET = "(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)";
    /** The one spelling of an IPv4 address a browser leaves as written. */
    private static final Pattern CANONICAL_IPV4 = Pattern
            .compile(IPV4_OCTET + "\\." + IPV4_OCTET + "\\." + IPV4_OCTET + "\\." + IPV4_OCTET);
    private static final String ROOT_PATH = "/";
    /** A fixed scheme and authority a path is parsed behind; never dialled, never compared. */
    private static final String DECODING_BASE = "path://decode";
    /** The highest TCP port; {@link URI} parses a higher number, a browser refuses the URL. */
    private static final int HIGHEST_PORT = 65_535;
    private static final String SCHEME_HTTP = "http";
    private static final String SCHEME_HTTPS = "https";

    /** Where a refused {@code oidc.allowed_egress_hosts} entry is reported. */
    private static final String OIDC_ALLOWED_EGRESS_HOSTS_POINTER = "/oidc/allowed_egress_hosts";

    /** What the operator does about a blank {@code oidc.allowed_egress_hosts} entry. */
    private static final String ALLOWED_EGRESS_HOSTS_BLANK_REMEDY =
            "remove it, or omit oidc.allowed_egress_hosts to keep the secure default, which exempts no host";
    private static final String OIDC_BACK_CHANNEL_ALLOW_INSECURE_HTTP_POINTER =
            "/oidc/back_channel_allow_insecure_http";
    private static final String HTTP_SCHEME = "http";

    /**
     * The engine's fixed refusal reasons of {@link BackChannelOriginValidator#refusal}, keyed by the
     * engine's text, each mapped to the gateway's reason for the same defect. The engine's verdict
     * decides whether and why a value is refused; only the words are the gateway's.
     */
    private static final Map<String, String> BACK_CHANNEL_ORIGIN_REASONS = Map.of(
            "backChannelOrigin must not be blank when provided", "is declared but blank",
            "backChannelOrigin must be a valid absolute URL", "is not a well-formed URI",
            "backChannelOrigin must be an absolute http(s) URL with a host",
            "must be an absolute http or https URI naming a host",
            "backChannelOrigin must not carry user-info",
            "must not carry user-info; credentials never belong in an origin",
            "backChannelOrigin must not carry a query", "must not carry a query ('?')",
            "backChannelOrigin must not carry a fragment", "must not carry a fragment ('#')",
            "backChannelOrigin must be an origin without a path",
            "must not carry a path; an origin is scheme, host and port only");

    /**
     * The remedy every shape refusal of {@code oidc.back_channel_origin} closes with. Fixed text, so
     * the boot log never echoes the configured value.
     */
    private static final String BACK_CHANNEL_ORIGIN_REMEDY =
            " — declare an origin of the form scheme://host[:port] (optionally followed by a single '/'), "
                    + "or remove oidc.back_channel_origin to dial the issuer's own origin";

    /**
     * The fixed detail of the refusal of an {@code http} {@code oidc.back_channel_origin} without the
     * explicit cleartext opt-in.
     */
    private static final String BACK_CHANNEL_HTTP_WITHOUT_OPT_IN_DETAIL =
            "oidc.back_channel_origin uses the http scheme but oidc.back_channel_allow_insecure_http is not true; "
                    + "a cleartext back channel carries the client credential and every token, so it is admitted "
                    + "only by the explicit opt-in — declare an https origin, or set "
                    + "oidc.back_channel_allow_insecure_http: true";

    /**
     * The fixed detail of the refusal of the cleartext opt-in when no {@code oidc.back_channel_origin}
     * is declared.
     */
    private static final String BACK_CHANNEL_OPT_IN_WITHOUT_ORIGIN_DETAIL =
            "oidc.back_channel_allow_insecure_http is true but no oidc.back_channel_origin is declared; the "
                    + "opt-in admits an http back-channel origin and has nothing to admit — remove "
                    + "oidc.back_channel_allow_insecure_http, or declare the http origin it is meant for";

    /**
     * The fixed detail of the refusal of the cleartext opt-in when the declared
     * {@code oidc.back_channel_origin} is {@code https}.
     */
    private static final String BACK_CHANNEL_OPT_IN_WITH_HTTPS_DETAIL =
            "oidc.back_channel_allow_insecure_http is true but oidc.back_channel_origin uses the https scheme; "
                    + "the opt-in would widen the whole OIDC client to cleartext for nothing — remove "
                    + "oidc.back_channel_allow_insecure_http";

    /**
     * The fixed detail of the refusal of {@code oidc.client_secret} together with
     * {@code oidc.client_authentication.key_file}. Fixed text, so the boot log echoes neither the
     * secret nor the configured path. It says "at most one", not "exactly one": a document declaring
     * neither is valid and authenticates with a generated key.
     */
    private static final String CLIENT_SECRET_WITH_KEY_FILE_DETAIL =
            "oidc.client_secret and oidc.client_authentication.key_file are both declared; the two select "
                    + "different client authentications — client_secret selects client_secret_basic, "
                    + "client_authentication.key_file selects private_key_jwt — so at most one of them may be "
                    + "configured: remove oidc.client_secret to authenticate with the key, or remove "
                    + "oidc.client_authentication.key_file to authenticate with the secret";

    /**
     * The fixed detail of the refusal of a declared {@code oidc.client_secret} that resolves to a
     * blank value. Fixed text, so the boot log never echoes a configured scalar.
     */
    private static final String CLIENT_SECRET_BLANK_DETAIL =
            "oidc.client_secret is declared but resolves to a blank value; a declared client secret selects "
                    + "client_secret_basic and must carry a value — set the variable it references, or remove "
                    + "oidc.client_secret to authenticate with private_key_jwt";

    /**
     * The reason and remedy shared by both refusals of one signing key serving two purposes: this
     * class's refusal of one file named by both key-file fields, and the runtime producer's refusal of
     * one key provided in two files. Stated once, so the two messages cannot drift apart. Fixed text
     * that names no path and no key id.
     */
    public static final String SIGNING_KEY_SEPARATION_REASON =
            "the key that signs the client assertion must not also sign the DPoP proofs, because FAPI 2.0 "
                    + "section 6.8 requires every key to serve one purpose — point "
                    + "oidc.sender_constraint.key_file at a file holding a different key, or remove it to use a "
                    + "DPoP key generated at startup";

    /**
     * The fixed detail of the refusal of one file named by both signing-key fields. Fixed text, so the
     * boot log echoes neither configured path.
     */
    private static final String SIGNING_KEY_FILES_NOT_DISTINCT_DETAIL =
            "oidc.client_authentication.key_file and oidc.sender_constraint.key_file name the same file; "
                    + SIGNING_KEY_SEPARATION_REASON;

    /**
     * Rule: the client-authentication mode must be unambiguous and usable.
     * <p>
     * The presence of {@code oidc.client_secret} selects {@code client_secret_basic}; its absence
     * selects {@code private_key_jwt}, signed with the key {@code oidc.client_authentication.key_file}
     * names or with a generated one. The mode is read through
     * {@link OidcConfig#usesClientSecret()}, the predicate the runtime producer reads as well, so
     * validation and runtime cannot resolve it differently. Two documents are refused:
     * <ul>
     *   <li><strong>Both keys declared.</strong> The two select different client authentications, and
     *       preferring one would be a silent choice between two credentials. One error is collected
     *       at {@code /oidc/client_secret}; it names both keys and neither value.</li>
     *   <li><strong>A blank secret.</strong> A variable set to the empty string resolves to an empty
     *       secret. It is a present key the token engine cannot use, so it is refused here instead of
     *       surfacing as the engine's own exception while the runtime is assembled.</li>
     * </ul>
     * A document with only the secret, only the key file, or neither is admitted. The rule holds for
     * a gateway whose BFF runtime is inert as well, because it is a property of the document. Both
     * detail texts are fixed, so neither the secret nor the configured path reaches the boot log.
     * Every violation collects into the shared list; the rule never fails fast (ADR-0009).
     *
     * @param gateway the bound gateway document, whose {@code oidc} block is judged
     * @param errors  the shared violation list every refusal is appended to
     */
    public static void validateClientAuthentication(GatewayConfig gateway, List<ConfigError> errors) {
        OidcConfig oidc = gateway.oidc();
        if (oidc == null || !oidc.usesClientSecret()) {
            return;
        }
        String clientSecret = oidc.clientSecret();
        if (clientSecret != null && clientSecret.isBlank()) {
            errors.add(new ConfigError(GATEWAY_FILE, OIDC_CLIENT_SECRET_POINTER, CLIENT_SECRET_BLANK_DETAIL));
        }
        OidcConfig.ClientAuthenticationSettings clientAuthentication = oidc.clientAuthentication();
        if (clientAuthentication != null && clientAuthentication.keyFile() != null) {
            errors.add(new ConfigError(GATEWAY_FILE, OIDC_CLIENT_SECRET_POINTER,
                    CLIENT_SECRET_WITH_KEY_FILE_DETAIL));
        }
    }

    /**
     * Rule: the client-authentication key and the DPoP proof key must be two keys.
     * <p>
     * FAPI 2.0 section 6.8 requires a key to serve one purpose. In the key-based mode
     * ({@link OidcConfig#usesClientSecret()} is {@code false}) the gateway signs its
     * {@code private_key_jwt} client assertion with the key {@code oidc.client_authentication.key_file}
     * names and its DPoP proofs with the key {@code oidc.sender_constraint.key_file} names; when both
     * name the same file, one error is collected at {@code /oidc/sender_constraint/key_file}. Its
     * detail is fixed text that names both keys and neither path. When both files exist, the file
     * system decides whether they are one file ({@link Files#isSameFile}), so a symbolic or hard link
     * to the other key file is refused and a {@code ..} segment behind a symbolic link is judged by the
     * file it reaches, not by its spelling; an I/O failure while deciding refuses nothing. When either
     * file does not exist — as on the machine running the offline check — a pair is refused only when
     * its spelling proves one file: equal after {@link Path#normalize()}, with no {@code ..} element in
     * either path. So {@code keys/./a.pem} and {@code keys/a.pem} are one file, while
     * {@code keys/x/../a.pem} and {@code keys/a.pem} are left to the runtime's comparison of the two
     * keys, because {@code x} may be a symbolic link.
     * <p>
     * What the rule leaves alone, and why:
     * <ul>
     *   <li><strong>Client-secret mode.</strong> The client-authentication key file is not read
     *       there, and {@link #validateClientAuthentication} already refuses declaring it together
     *       with a secret.</li>
     *   <li><strong>Only one key file declared, or neither.</strong> A generated key is fresh per
     *       boot and therefore never equal to a provided one.</li>
     *   <li><strong>A path that does not parse.</strong> It is left to the runtime's own refusal of
     *       an unusable key file, so one defect is reported once.</li>
     *   <li><strong>A pair equal only once a {@code ..} is collapsed, while a file is missing.</strong>
     *       The spelling does not prove one file there; the runtime producer judges the pair by the
     *       keys it reads.</li>
     *   <li><strong>The same key in two different files</strong> — a copy. Telling that apart
     *       needs the key material, which this pre-boot rule never reads; the runtime producer
     *       refuses that case once both keys are read.</li>
     * </ul>
     * The rule never fails fast (ADR-0009).
     *
     * @param gateway the bound gateway document, whose {@code oidc} block is judged
     * @param errors  the shared violation list every refusal is appended to
     */
    public static void validateSigningKeyFilesDistinct(GatewayConfig gateway, List<ConfigError> errors) {
        OidcConfig oidc = gateway.oidc();
        if (oidc == null || oidc.usesClientSecret()) {
            return;
        }
        OidcConfig.ClientAuthenticationSettings clientAuthentication = oidc.clientAuthentication();
        OidcConfig.SenderConstraintSettings senderConstraint = oidc.senderConstraint();
        if (clientAuthentication == null || senderConstraint == null) {
            return;
        }
        String clientKeyFileValue = clientAuthentication.keyFile();
        String dpopKeyFileValue = senderConstraint.keyFile();
        if (clientKeyFileValue == null || dpopKeyFileValue == null) {
            return;
        }
        Optional<Path> clientKeyFile = parsedPath(clientKeyFileValue);
        Optional<Path> dpopKeyFile = parsedPath(dpopKeyFileValue);
        if (clientKeyFile.isPresent() && dpopKeyFile.isPresent()
                && nameSameFile(clientKeyFile.get(), dpopKeyFile.get())) {
            errors.add(new ConfigError(GATEWAY_FILE, OIDC_SENDER_CONSTRAINT_KEY_FILE_POINTER,
                    SIGNING_KEY_FILES_NOT_DISTINCT_DETAIL));
        }
    }

    /**
     * A configured key-file path, or empty when the value does not parse as a path on this platform.
     *
     * @param keyFile the configured key-file path, never {@code null}
     * @return the parsed path, or empty when it does not parse
     */
    private static Optional<Path> parsedPath(String keyFile) {
        try {
            return Optional.of(Path.of(keyFile));
        } catch (InvalidPathException _) {
            return Optional.empty();
        }
    }

    /**
     * Whether two configured key-file paths provably locate one file.
     * <p>
     * When both files exist the file system decides, through {@link Files#isSameFile}, so a symbolic or
     * hard link to the other key file is a match. A failure to decide is not a refusal — the boot-time
     * comparison of the two keys remains the backstop.
     * <p>
     * When either file is missing — the offline check runs on a machine without the deployment's key
     * files — the paths are compared by their spelling, and only where the spelling alone proves one
     * file: the paths must be equal after {@link Path#normalize()}, and neither may contain a {@code ..}
     * element. Normalizing away {@code .} elements and redundant separators never changes the file a path
     * locates; collapsing a {@code ..} does whenever the element before it is a symbolic link, so an
     * equality that rests on that collapse is no proof. Such a pair is left to the boot-time comparison
     * of the two keys.
     * <p>
     * The check is one-sided: every pair it refuses is one the boot refuses too, but a pair it passes
     * can still be refused at boot. Two paths that meet only through a {@code ..} element, or through a
     * symbolic link, pass where the key files are absent; at boot both files exist, so this rule refuses
     * them through {@link Files#isSameFile}. The same key held in two distinct files is caught only once
     * the key material is read.
     *
     * @param clientKeyFile the client-authentication key-file path
     * @param dpopKeyFile   the sender-constraint key-file path
     * @return {@code true} when the two paths provably locate one file
     */
    private static boolean nameSameFile(Path clientKeyFile, Path dpopKeyFile) {
        if (Files.exists(clientKeyFile) && Files.exists(dpopKeyFile)) {
            try {
                return Files.isSameFile(clientKeyFile, dpopKeyFile);
            } catch (IOException _) {
                return false;
            }
        }
        return !containsParentElement(clientKeyFile) && !containsParentElement(dpopKeyFile)
                && clientKeyFile.normalize().equals(dpopKeyFile.normalize());
    }

    /**
     * Whether a path contains a {@code ..} name element.
     *
     * @param path the path to inspect
     * @return {@code true} when one of its name elements is {@code ..}
     */
    private static boolean containsParentElement(Path path) {
        for (Path element : path) {
            if ("..".equals(element.toString())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Rule: a declared {@code oidc.login.default_return_url} must be same-origin with
     * {@code oidc.redirect_uri}.
     * <p>
     * The value is where a browser is sent whenever no usable return target was supplied, so a
     * cross-origin value would make every such redirect an open redirect to a foreign
     * origin. The check reuses {@link PendingAuthorizationRecord#sameOrigin}, the single predicate
     * the runtime applies to a request-supplied return target, so the boot review and the request
     * path can never disagree about what counts as same-origin: a gateway-relative path is admitted,
     * an absolute URL only on the {@code redirect_uri} origin, and a scheme-relative, backslash, blank
     * or unparseable value is refused. With no {@code redirect_uri} there is no origin to compare an
     * absolute value against, so only a gateway-relative path is admitted. A matrix parameter
     * ({@code ;}) in the path is admitted only where the gateway-wide security profile is
     * {@code lenient}, as on a request. The value is echoed
     * through {@link RuleSupport#renderForMessage}, so it cannot forge boot log lines (CWE-117).
     * <p>
     * An omitted key is judged by the {@code /} the runtime puts in its place
     * ({@link #refuseReservedDefault}). An admitted value must also name no reserved OIDC path
     * ({@link #landingPath}). The
     * login-initiation endpoint sends a browser that already holds a session to this value, so a value
     * naming the login path redirects that browser to the login path for ever; naming the callback,
     * the logout or any other reserved path lands every such browser on an endpoint that is no page of
     * the application.
     *
     * @param gateway the bound gateway document, whose {@code oidc} block is judged
     * @param errors  the shared violation list every refusal is appended to
     */
    public static void validateDefaultReturnUrl(GatewayConfig gateway, List<ConfigError> errors) {
        OidcConfig oidc = gateway.oidc();
        if (oidc == null) {
            return;
        }
        OidcConfig.Login login = oidc.login();
        String declared = login == null ? null : login.defaultReturnUrl();
        if (declared == null) {
            refuseReservedDefault(oidc, OIDC_LOGIN_DEFAULT_RETURN_URL_POINTER, "oidc login default_return_url",
                    false, errors);
            return;
        }
        String redirectUri = oidc.redirectUri();
        PathParameterPolicy pathParameters = RouteTableBuilder.pathParameterPolicy(gateway);
        boolean admitted;
        if (redirectUri == null) {
            // No origin to compare an absolute value against: only a gateway-relative path passes, and
            // sameOrigin decides such a path without ever reading the origin argument.
            admitted = declared.startsWith("/") && PendingAuthorizationRecord.sameOrigin(declared, "/", pathParameters);
        } else {
            admitted = PendingAuthorizationRecord.sameOrigin(declared, redirectUri, pathParameters);
        }
        if (!admitted) {
            errors.add(new ConfigError(GATEWAY_FILE, OIDC_LOGIN_DEFAULT_RETURN_URL_POINTER,
                    ("oidc login default_return_url '%s' is not same-origin with redirect_uri; it is the "
                            + "fallback redirect target, so it must be a gateway path starting with a single "
                            + "'/' or an absolute URL on the redirect_uri origin")
                            .formatted(renderForMessage(declared))));
            return;
        }
        Optional<String> path = landingPath(declared);
        if (path.isEmpty()) {
            errors.add(new ConfigError(GATEWAY_FILE, OIDC_LOGIN_DEFAULT_RETURN_URL_POINTER,
                    ("oidc login default_return_url '%s' carries a path that cannot be percent-decoded, so it "
                            + "cannot be compared with the reserved OIDC paths; write the path without the "
                            + "offending character")
                            .formatted(renderForMessage(declared))));
            return;
        }
        ReservedPathRegistry.reservedKind(oidc, path.get()).ifPresent(endpoint -> errors.add(new ConfigError(
                GATEWAY_FILE, OIDC_LOGIN_DEFAULT_RETURN_URL_POINTER,
                ("oidc login default_return_url '%s' names the reserved path of %s; it is where a browser is "
                        + "sent after a login, so it must be a page of the application — a value naming the "
                        + "login path redirects a browser that holds a session to itself without end")
                        .formatted(renderForMessage(declared), ReservedPathRules.reservedPathKey(endpoint)))));
    }

    /**
     * Rule: a declared {@code oidc.logout.final_redirect} must be a usable landing target that does
     * not lead back into the logout.
     * <p>
     * The value is written into the {@code Location} header of every logout that ends at the gateway:
     * the return leg, a logout without a session, and a logout the identity provider takes no part in.
     * It is the application's landing page and may lie on another origin, so it is not held to the
     * {@code redirect_uri} origin. What is refused:
     * <ul>
     *   <li>a value that is neither a gateway path starting with a single {@code /} nor an absolute
     *       {@code http} or {@code https} URL naming a host — a blank value, a scheme-relative
     *       {@code //host}, any other scheme, a value carrying user information, a backslash, a
     *       control character or whitespace, and a value that does not parse;</li>
     *   <li>a gateway path the shared {@code Location} review refuses, judged as a request-supplied
     *       return target is ({@link PendingAuthorizationRecord#sameOrigin});</li>
     *   <li>a value on the gateway's own host — a gateway path, or an absolute URL naming the host of
     *       {@code redirect_uri}, whatever its scheme and port, because the reserved paths are matched
     *       by host — whose path the shared review refuses or that cannot be percent-decoded;</li>
     *   <li>a value on the gateway's own host that names a reserved OIDC path other than the login
     *       path ({@link #landingPath}). Naming the logout path sends a browser without a
     *       session from the logout path to the logout path for ever; the callback, the logout return
     *       leg and the other reserved paths are no page to land on. The login path is admitted: a
     *       logout that leads straight to a new login is a deliberate choice.</li>
     * </ul>
     * An omitted key is judged by the {@code /} the runtime puts in its place, where a logout path
     * is configured to redirect there ({@link #refuseReservedDefault}). The value is echoed through
     * {@link RuleSupport#renderForMessage}, so it cannot forge boot log lines (CWE-117).
     *
     * @param gateway the bound gateway document, whose {@code oidc} block is judged
     * @param errors  the shared violation list every refusal is appended to
     */
    public static void validateLogoutFinalRedirect(GatewayConfig gateway, List<ConfigError> errors) {
        OidcConfig oidc = gateway.oidc();
        if (oidc == null) {
            return;
        }
        OidcConfig.Logout logout = oidc.logout();
        String declared = logout == null ? null : logout.finalRedirect();
        if (declared == null) {
            if (logout != null && logout.path() != null) {
                refuseReservedDefault(oidc, OIDC_LOGOUT_FINAL_REDIRECT_POINTER, "oidc logout final_redirect",
                        true, errors);
            }
            return;
        }
        PathParameterPolicy pathParameters = RouteTableBuilder.pathParameterPolicy(gateway);
        boolean onGatewayHost = onGatewayHost(declared, oidc.redirectUri());
        Optional<String> path = landingPath(declared);
        if (!isUsableLanding(declared, pathParameters)
                || onGatewayHost && (path.isEmpty() || !pathAdmitted(declared, pathParameters))) {
            errors.add(new ConfigError(GATEWAY_FILE, OIDC_LOGOUT_FINAL_REDIRECT_POINTER,
                    ("oidc logout final_redirect '%s' is not a usable landing target; it is written into the "
                            + "Location header after a logout, so it must be a gateway path starting with a "
                            + "single '/' or an absolute http or https URL, and on the gateway's own host its "
                            + "path must be one the gateway serves as written")
                            .formatted(renderForMessage(declared))));
            return;
        }
        if (!onGatewayHost) {
            return;
        }
        ReservedPathRegistry.reservedKind(oidc, path.orElseThrow())
                .filter(endpoint -> endpoint != ReservedEndpoint.LOGIN)
                .ifPresent(endpoint -> errors.add(new ConfigError(GATEWAY_FILE, OIDC_LOGOUT_FINAL_REDIRECT_POINTER,
                        ("oidc logout final_redirect '%s' names the reserved path of %s; it is where a browser "
                                + "lands after a logout, so it must be a page of the application or the login "
                                + "path — a value naming the logout path redirects a browser without a "
                                + "session to itself without end")
                                .formatted(renderForMessage(declared),
                                        ReservedPathRules.reservedPathKey(endpoint)))));
    }

    /**
     * Refuses the default of an omitted landing key when it names a reserved path. The runtime sends
     * the browser to {@code /} where the key is omitted, so a reserved path configured as {@code /}
     * makes the default the loop a declared value is refused for.
     *
     * @param oidc         the {@code oidc} block whose reserved paths are read
     * @param pointer      the pointer of the omitted key
     * @param key          the key as the message names it
     * @param loginAllowed whether the login path is a landing target for this key
     * @param errors       the shared violation list the refusal is appended to
     */
    private static void refuseReservedDefault(OidcConfig oidc, String pointer, String key, boolean loginAllowed,
            List<ConfigError> errors) {
        ReservedPathRegistry.reservedKind(oidc, ROOT_PATH)
                .filter(endpoint -> !loginAllowed || endpoint != ReservedEndpoint.LOGIN)
                .ifPresent(endpoint -> errors.add(new ConfigError(GATEWAY_FILE, pointer,
                        ("%s is omitted, so its default '/' is in effect, and '/' is the reserved path of %s; "
                                + "declare a %s that is a page of the application")
                                .formatted(key, ReservedPathRules.reservedPathKey(endpoint), key))));
    }

    /**
     * Whether {@code target} is a landing target a browser can follow: a gateway path the shared
     * review admits, or an absolute {@code http}/{@code https} URL that names a host, carries no
     * user information, names no port above 65535, which {@link URI} parses and a browser does not,
     * and names no host a browser rewrites ({@link #isNumericAlias}). A raw backslash, control
     * character or whitespace is refused in either form, because a browser rewrites or strips them
     * before it resolves the {@code Location}.
     */
    private static boolean isUsableLanding(String target, PathParameterPolicy pathParameters) {
        if (target.isBlank() || target.indexOf('\\') >= 0
                || target.chars().anyMatch(c -> Character.isISOControl(c) || Character.isWhitespace(c))) {
            return false;
        }
        if (target.startsWith(ROOT_PATH)) {
            // sameOrigin decides a gateway path without reading the origin argument.
            return PendingAuthorizationRecord.sameOrigin(target, ROOT_PATH, pathParameters);
        }
        try {
            URI parsed = URI.create(target);
            String scheme = parsed.getScheme();
            return (SCHEME_HTTP.equalsIgnoreCase(scheme) || SCHEME_HTTPS.equalsIgnoreCase(scheme))
                    && parsed.getHost() != null && parsed.getRawUserInfo() == null
                    && parsed.getPort() <= HIGHEST_PORT && !isNumericAlias(parsed.getHost());
        } catch (IllegalArgumentException _) {
            return false;
        }
    }

    /**
     * Whether {@code host} is a number a browser reads as an IPv4 address and rewrites. A browser
     * takes a host whose last label is a number — decimal, octal or {@code 0x} hexadecimal — for an
     * IPv4 address in any of its short forms and normalises it: {@code 2130706433}, {@code 127.1} and
     * {@code 0x7f.0.0.1} all become {@code 127.0.0.1}. Compared as written, such a host is another
     * host than the gateway's and would pass as one. Only the dotted quad of four decimal numbers
     * without a leading zero is the same host before and after, so every other numeric form is
     * refused. An IPv6 literal is not a numeric alias. A dotted quad with a trailing dot does not
     * come this far: {@link URI} reads no host from it, and the value is refused for that.
     */
    private static boolean isNumericAlias(String host) {
        if (host.startsWith("[")) {
            return false;
        }
        String written = host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
        String lastLabel = written.substring(written.lastIndexOf('.') + 1);
        return NUMERIC_LABEL.matcher(lastLabel).matches() && !CANONICAL_IPV4.matcher(written).matches();
    }

    /**
     * Whether a landing target lies on the gateway's own host: a gateway path always does, an absolute
     * URL when it names the host of {@code redirect_uri}. The scheme and the port are not compared,
     * because the edge matches a reserved path by host: {@code http://} on the gateway's host, or
     * another published port of it, reaches the same reserved endpoint. The two hosts are compared
     * as a browser resolves them, not as they are written ({@link #comparableHost}). Without a
     * {@code redirect_uri} there is no host an absolute URL could share.
     */
    private static boolean onGatewayHost(String target, @Nullable String redirectUri) {
        if (target.startsWith(ROOT_PATH)) {
            return true;
        }
        if (redirectUri == null) {
            return false;
        }
        Optional<String> landingHost = comparableHost(target);
        return landingHost.isPresent() && landingHost.equals(comparableHost(redirectUri));
    }

    /**
     * The host of an absolute URL in the one form two spellings of the same host share. A host name
     * is lower-cased and loses a trailing dot, which names the same host. An IP literal is reduced to
     * its address within its family: {@code [0:0:0:0:0:0:0:1]} and {@code [::1]} are one host to a
     * browser. An IPv4-mapped IPv6 literal stays an IPv6 host and is not the IPv4 address it maps: a
     * browser keeps the two apart, and the edge matches a reserved path by the host as the request
     * names it. A numeric host other than the dotted quad
     * never reaches this method as a landing target ({@link #isNumericAlias}).
     *
     * @param url an absolute URL
     * @return the comparable host, empty when the URL does not parse or names no host
     */
    private static Optional<String> comparableHost(String url) {
        String host;
        try {
            host = URI.create(url).getHost();
        } catch (IllegalArgumentException _) {
            return Optional.empty();
        }
        if (host == null) {
            return Optional.empty();
        }
        if (host.startsWith("[") || CANONICAL_IPV4.matcher(host).matches()) {
            return addressOf(host);
        }
        String lowered = host.toLowerCase(Locale.ROOT);
        return Optional.of(lowered.endsWith(".") ? lowered.substring(0, lowered.length() - 1) : lowered);
    }

    /**
     * The address of an IP literal as its family and hexadecimal digits; a literal is parsed, never
     * looked up. The family is that of the literal as written, because {@link InetAddress} reads an
     * IPv4-mapped IPv6 literal as the IPv4 address.
     */
    private static Optional<String> addressOf(String ipLiteral) {
        String family = ipLiteral.startsWith("[") ? "ip6:" : "ip4:";
        try {
            return Optional.of(family + HexFormat.of().formatHex(InetAddress.getByName(ipLiteral).getAddress()));
        } catch (UnknownHostException _) {
            return Optional.empty();
        }
    }

    /**
     * Whether the shared {@code Location} review admits the path of a landing target, judged as the
     * path of a request-supplied return target is. A gateway path was judged by
     * {@link #isUsableLanding} already; for an absolute URL this is where a dot segment, an encoded
     * separator and a path starting with {@code //} are refused.
     */
    private static boolean pathAdmitted(String target, PathParameterPolicy pathParameters) {
        return rawLandingPath(target)
                .filter(path -> PendingAuthorizationRecord.sameOrigin(path, ROOT_PATH, pathParameters))
                .isPresent();
    }

    /**
     * The path of a landing target as the edge would match it: the query and the fragment discarded,
     * percent-decoded, and with every run of {@code /} folded to one — so {@code /login},
     * {@code /login?next=x}, {@code /log%69n} and {@code /auth//login} all name one path. The query and
     * the fragment are cut off before the path is decoded, so a character in them that
     * {@link URI} does not parse cannot keep the path from being read.
     *
     * @param target a landing target, a gateway path or an absolute URL
     * @return the decoded path, empty when the target or its path does not parse — a caller refuses
     *         such a target, since a path that cannot be read cannot be compared
     */
    private static Optional<String> landingPath(String target) {
        return rawLandingPath(target).flatMap(OidcClientRules::decoded)
                .map(path -> SLASH_RUN.matcher(path).replaceAll(ROOT_PATH));
    }

    /** The still-encoded path of a landing target, {@code /} for an absolute URL without one. */
    private static Optional<String> rawLandingPath(String target) {
        if (target.startsWith(ROOT_PATH)) {
            return Optional.of(LocationPathReview.pathPortion(target));
        }
        try {
            String raw = URI.create(target).getRawPath();
            return Optional.of(raw == null || raw.isEmpty() ? ROOT_PATH : raw);
        } catch (IllegalArgumentException _) {
            return Optional.empty();
        }
    }

    /**
     * Percent-decodes a path that starts with {@code /}. It is parsed behind a fixed authority, so a
     * path starting with {@code //} is read as a path and not as an authority.
     */
    private static Optional<String> decoded(String rawPath) {
        try {
            return Optional.ofNullable(URI.create(DECODING_BASE + rawPath).getPath());
        } catch (IllegalArgumentException _) {
            return Optional.empty();
        }
    }

    /**
     * Rule: the back-channel origin and its cleartext opt-in.
     * <p>
     * {@code oidc.back_channel_origin} names where the gateway dials its server-to-server calls to the
     * identity provider; {@code oidc.issuer} stays the identity. The token engine re-targets only the
     * endpoints the issuer advertises on its own origin, and the value comes from configuration alone,
     * so no private-address rule applies — naming an internal address is the purpose of the key. What
     * is held here is the shape and the transport:
     * <ul>
     *   <li><strong>Shape.</strong> A declared origin must be an absolute {@code http} or {@code https}
     *       URI with a host, carrying no user-info, no query, no fragment and no path other than a
     *       single trailing {@code /}. A blank value is refused as such. The verdict is the engine's own
     *       ({@link BackChannelOriginValidator#refusal}), the check its configuration builder raises
     *       while the runtime is assembled, run at boot validation so it arrives on the key's own
     *       pointer instead of as the engine's exception; only the wording is the gateway's.</li>
     *   <li><strong>Cleartext.</strong> An {@code http} origin is refused unless
     *       {@code oidc.back_channel_allow_insecure_http} is {@code true}: the back channel carries the
     *       client credential and every token, and the opt-in widens the whole OIDC client to cleartext,
     *       not just this origin.</li>
     *   <li><strong>An inert opt-in.</strong> {@code oidc.back_channel_allow_insecure_http: true} with no
     *       origin, or with an {@code https} origin, has nothing to opt in for and is refused rather
     *       than left in place, where it would still widen the client.</li>
     * </ul>
     * An absent origin with no opt-in passes: the issuer's own origin is then dialled for everything. A
     * value that fails the shape check is not judged against the opt-in as well, so one defect is
     * reported once. Every refusal is reported on its key's own JSON pointer in fixed text that never
     * echoes the configured value, and collects into the shared list; the rule never fails fast
     * (ADR-0009).
     *
     * @param gateway the bound gateway document, whose {@code oidc} block is judged
     * @param errors  the shared violation list every refusal is appended to
     */
    public static void validateBackChannelOrigin(GatewayConfig gateway, List<ConfigError> errors) {
        OidcConfig oidc = gateway.oidc();
        if (oidc == null) {
            return;
        }
        boolean optIn = Boolean.TRUE.equals(oidc.backChannelAllowInsecureHttp());
        String origin = oidc.backChannelOrigin();
        if (origin == null) {
            if (optIn) {
                errors.add(new ConfigError(GATEWAY_FILE, OIDC_BACK_CHANNEL_ALLOW_INSECURE_HTTP_POINTER,
                        BACK_CHANNEL_OPT_IN_WITHOUT_ORIGIN_DETAIL));
            }
            return;
        }
        Optional<String> shapeRefusal = BackChannelOriginValidator.refusal(origin);
        if (shapeRefusal.isPresent()) {
            errors.add(new ConfigError(GATEWAY_FILE, OIDC_BACK_CHANNEL_ORIGIN_POINTER,
                    "oidc.back_channel_origin " + backChannelOriginReason(shapeRefusal.get())
                            + BACK_CHANNEL_ORIGIN_REMEDY));
            return;
        }
        // The shape check admitted the value, so it parses and its scheme is http or https.
        boolean cleartext = HTTP_SCHEME.equalsIgnoreCase(URI.create(origin).getScheme());
        if (cleartext && !optIn) {
            errors.add(new ConfigError(GATEWAY_FILE, OIDC_BACK_CHANNEL_ORIGIN_POINTER,
                    BACK_CHANNEL_HTTP_WITHOUT_OPT_IN_DETAIL));
        } else if (!cleartext && optIn) {
            errors.add(new ConfigError(GATEWAY_FILE, OIDC_BACK_CHANNEL_ALLOW_INSECURE_HTTP_POINTER,
                    BACK_CHANNEL_OPT_IN_WITH_HTTPS_DETAIL));
        }
    }

    /**
     * Rule: every {@code oidc.allowed_egress_hosts} entry must name a bare host.
     * <p>
     * The list is handed to token-sheriff's egress guard, which exempts exactly the host an entry names
     * from the refusal of loopback and private addresses and matches it host-exact, so each entry is
     * held to the guard's own shape check ({@link EgressHostValidator#refusal}), worded by
     * {@link RuleSupport#egressEntryRefusalReason}: a blank entry names no host, and an entry carrying a
     * port, URL syntax or any other character no host carries names a host the guard never compares
     * against. Either leaves the operator believing an identity provider is reachable that every dial
     * then refuses at runtime, so it is refused at boot instead, with a message that names the key.
     * <p>
     * An absent block, an absent key and an empty list are admitted: they leave the secure default in
     * force. The entry is echoed through {@link RuleSupport#renderForMessage}, so a hostile value cannot
     * forge boot log lines (CWE-117), and every offending entry is collected rather than failing on the
     * first, per ADR-0009.
     *
     * @param gateway the bound gateway document, whose {@code oidc} block is judged
     * @param errors  the shared violation list every refusal is appended to
     */
    public static void validateAllowedEgressHosts(GatewayConfig gateway, List<ConfigError> errors) {
        OidcConfig oidc = gateway.oidc();
        if (oidc == null) {
            return;
        }
        for (String entry : oidc.allowedEgressHosts()) {
            EgressHostValidator.refusal(entry)
                    .ifPresent(refusal -> errors.add(new ConfigError(GATEWAY_FILE, OIDC_ALLOWED_EGRESS_HOSTS_POINTER,
                            "oidc.allowed_egress_hosts entry '%s' is refused: %s".formatted(renderForMessage(entry),
                                    RuleSupport.egressEntryRefusalReason(entry, refusal,
                                            ALLOWED_EGRESS_HOSTS_BLANK_REMEDY)))));
        }
    }

    /**
     * Words the token engine's refusal of a declared {@code oidc.back_channel_origin} in the gateway's
     * field naming, phrased to follow the key name. The engine names its own builder property
     * ({@code backChannelOrigin}); each of its fixed reasons is translated here to the reason the
     * operator contract has always stated, and a reason this table does not know is reported as the
     * engine wrote it, so a reworded engine reason degrades to an accurate message rather than to none.
     * No reason, translated or not, echoes the configured value.
     *
     * @param engineRefusal the engine's fixed refusal reason
     * @return the reason to report after the key name
     */
    private static String backChannelOriginReason(String engineRefusal) {
        return BACK_CHANNEL_ORIGIN_REASONS.getOrDefault(engineRefusal, "is refused: " + engineRefusal);
    }
}
