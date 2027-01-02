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
package de.cuioss.sheriff.gateway.config.model;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * A topology alias decomposed once, at boot, into its upstream URL components
 * (ADR-0004).
 * <p>
 * Decomposing the configured URL a single time — rather than re-parsing it on every
 * request — is the decompose-on-read contract: the hot path consumes the already
 * split scheme, host, port, and base path.
 * <p>
 * The base path is held in its wire form, percent-encoded, because every consumer puts it on a
 * request line or compares it with the raw path of an upstream {@code Location}. An escape the
 * operator wrote is kept; a character that cannot stand in a URI path — a space, a non-ASCII
 * letter, a {@code ?}, a {@code #}, a {@code %} that starts no escape — is percent-encoded here, once, at boot. A request
 * target built from it is therefore always a valid URI.
 *
 * @param scheme   the URL scheme (e.g. {@code https})
 * @param host     the upstream host
 * @param port     the upstream port; the scheme default when the URL omits it
 * @param basePath the percent-encoded base path prefix, empty when the URL carries none
 * @author API Sheriff Team
 * @since 1.0
 */
public record ResolvedUpstream(String scheme, String host, int port, String basePath) {

    private static final String PARSE_SCHEME = "http";
    private static final String PARSE_HOST = "h";
    /** A base path is parsed behind a fixed origin, so a leading {@code //} is a path and no authority. */
    private static final String PARSE_ORIGIN = PARSE_SCHEME + "://" + PARSE_HOST;
    /** A {@code %} that starts no escape. */
    private static final Pattern MALFORMED_ESCAPE = Pattern.compile("%(?![0-9A-Fa-f]{2})");
    /** An escape whose own {@code %} was encoded. */
    private static final Pattern QUOTED_ESCAPE = Pattern.compile("%25([0-9A-Fa-f]{2})");

    /**
     * Canonical constructor requiring {@code scheme} and {@code host} and normalizing
     * an absent {@code basePath} to the empty string and any other to its wire form.
     */
    public ResolvedUpstream {
        Objects.requireNonNull(scheme, "scheme");
        Objects.requireNonNull(host, "host");
        basePath = basePath == null ? "" : wireForm(basePath);
    }

    /**
     * Percent-encodes what cannot stand in a URI path and keeps every escape already there. When the value
     * holds a {@code %} that starts no escape, every {@code %} of it is read as a literal percent sign, since
     * no reading of a malformed escape is the right one. Two paths to be joined are therefore each encoded
     * before the join, never after it:
     * {@snippet :
     * String joined = ResolvedUpstream.wireForm("/a%20b") + "/" + ResolvedUpstream.wireForm("50% off");
     * // "/a%20b/50%25%20off"
     * }
     * Stateless and thread-safe.
     *
     * @param path a path, or a part of one, as the operator wrote it
     * @return the wire form, which this method leaves as it is
     * @since 1.0
     */
    public static String wireForm(String path) {
        String slash = path.startsWith("/") ? "" : "/";
        // The constructor encodes every '%', so a well-formed escape "%20" comes back as "%2520".
        String encoded = quoted(slash + path).substring(slash.length());
        return MALFORMED_ESCAPE.matcher(path).find() ? encoded : QUOTED_ESCAPE.matcher(encoded).replaceAll("%$1");
    }

    private static String quoted(String absolutePath) {
        try {
            return new URI(PARSE_SCHEME, PARSE_HOST, absolutePath, null).toASCIIString()
                    .substring(PARSE_ORIGIN.length());
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("The upstream base path cannot be written as a URI path", e);
        }
    }
}
