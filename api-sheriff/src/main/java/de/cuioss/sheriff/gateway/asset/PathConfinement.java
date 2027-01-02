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
package de.cuioss.sheriff.gateway.asset;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.Objects;
import java.util.Optional;


import de.cuioss.http.security.config.SecurityConfiguration;
import de.cuioss.http.security.core.UrlSecurityFailureType;
import de.cuioss.http.security.data.CanonicalPath;
import de.cuioss.http.security.exceptions.UrlSecurityException;
import de.cuioss.http.security.monitoring.SecurityEventCounter;
import de.cuioss.http.security.pipeline.PipelineFactory;
import de.cuioss.http.security.pipeline.URLPathValidationPipeline;
import de.cuioss.sheriff.gateway.http.PathParameterPolicy;
import de.cuioss.sheriff.gateway.http.PathSlashes;
import org.jspecify.annotations.Nullable;

/**
 * Canonicalize-and-confine for asset paths — the single boundary that turns an
 * untrusted request sub-path into a target proven to lie inside a configured root
 * (decision: ADR-0014, threat GW-asset-traversal).
 * <p>
 * Confinement is applied <strong>before any source is touched</strong> and is shared
 * by every {@link AssetSource}. It runs in two stages, both fail-closed:
 * <ol>
 *   <li><strong>Canonicalize</strong> the sub-path through the {@code cui-http}
 *       {@code URL_PATH} validation pipeline under the {@code strict} policy.</li>
 *   <li><strong>Confine</strong> the normalized path under the root: resolve it
 *       against the absolute, normalized root and confirm the result still starts
 *       with the root. Any {@code ..} segment that survives canonicalization and
 *       would escape the root is rejected here.</li>
 * </ol>
 * <p>
 * <strong>The sub-path is already decoded.</strong> The gateway decoded the request path once, before
 * route selection, and the confinement never decodes it again
 * ({@link URLPathValidationPipeline#validateDecodedPath}): a {@code %} is a literal percent sign and
 * a space is a space, so a file named {@code 100% done.js} can be served. Every refusal still
 * applies to what the decoded text holds: a {@code ..} segment, one with a path parameter
 * ({@code ..;x}) included, a backslash, a null byte, and a {@code %} followed by two hex digits, which
 * is the trace of a doubly encoded path.
 * <p>
 * <strong>One refusal follows the route: the path parameter.</strong> A {@code ;} in the path is
 * refused under {@link PathParameterPolicy#REFUSE} and admitted under
 * {@link PathParameterPolicy#ADMIT}. Everything else stays at {@code strict} under both. A parameter on a
 * dot segment ({@code .;x}, {@code ..;x}) is refused under both as well: a server that strips the
 * parameter before it resolves the path reads a dot segment there.
 * <p>
 * <strong>A path that the Unicode fold would change is refused.</strong> Under a {@code strict} or
 * {@code paranoid} gateway the sub-path arrives folded (NFKC) and the fold changes nothing. Under a
 * {@code lenient} one the route was selected on the unfolded path; serving the folded one would serve the
 * content of a narrower route, such as {@code /internal}, through the route enclosing it.
 * <p>
 * Rejecting the whole class — not one spelling — is deliberate: the confinement is
 * the sole gate, so a single missed encoding is a traversal. The adversarial test
 * corpus proves no member of the class escapes.
 * <p>
 * Instances are immutable and safe to share across threads.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class PathConfinement {

    /** A virtual root a remote sub-path is confined under; nothing is ever read from it. */
    private static final Path NAMESPACE_ROOT = Path.of("/asset-namespace");

    private final URLPathValidationPipeline pathValidator;
    private final SecurityEventCounter eventCounter;

    /**
     * Creates a confinement under one path-parameter policy, counting on the application's shared
     * security event counter.
     *
     * @param pathParameters whether a {@code ;} in the sub-path is admitted; every other refusal is
     *                       that of the {@code strict} policy either way
     * @param eventCounter   the security event counter every rejection of the canonicalization
     *                       pipeline is counted on. The gateway passes its one shared counter — the
     *                       one bound to the metrics registry — so a rejected asset path is counted
     *                       where an operator reads it
     */
    public PathConfinement(PathParameterPolicy pathParameters, SecurityEventCounter eventCounter) {
        Objects.requireNonNull(pathParameters, "pathParameters");
        this.pathValidator = PipelineFactory.createCanonicalUrlPathPipeline(
                SecurityConfiguration.strict().withPathParameters(pathParameters == PathParameterPolicy.ADMIT),
                Objects.requireNonNull(eventCounter, "eventCounter"));
        this.eventCounter = eventCounter;
    }

    /**
     * Creates a confinement that refuses a path parameter, with an event counter of its own, which
     * nothing else reads — for a test or another caller that does not report its rejections. The
     * gateway's asset routes do not use it: they share the confinements built on the gateway's
     * counter ({@link #PathConfinement(PathParameterPolicy, SecurityEventCounter)}).
     */
    public PathConfinement() {
        this(PathParameterPolicy.REFUSE, new SecurityEventCounter());
    }

    /**
     * Canonicalizes {@code requestSubPath} and confines it under {@code root}.
     *
     * @param root           the configured directory root; confinement guarantees the
     *                       returned path is inside it
     * @param requestSubPath the untrusted, already percent-decoded request sub-path (relative
     *                       to the asset mount); may be {@code null}
     * @return the confined, absolute, normalized path, or {@link Optional#empty()}
     *         when the input is rejected by the canonicalization pipeline or would
     *         escape {@code root}
     */
    public Optional<Path> confine(Path root, @Nullable String requestSubPath) {
        Objects.requireNonNull(root, "root");
        return canonicalize(requestSubPath).flatMap(canonical -> confineUnder(root, canonical.decoded()));
    }

    /**
     * Canonicalizes {@code requestSubPath} for a source that is no file tree: the sub-path passes the
     * same two stages as {@link #confine}, against the root of its own namespace, and comes back in
     * both of its forms.
     *
     * @param requestSubPath the untrusted, already percent-decoded request sub-path (relative to the
     *                       asset mount); may be {@code null}
     * @return the canonical sub-path, starting with {@code /}: the decoded form and the wire form to
     *         request; {@link Optional#empty()} when either stage rejects the input
     */
    public Optional<CanonicalPath> confineRemote(@Nullable String requestSubPath) {
        return canonicalize(requestSubPath)
                .filter(canonical -> confineUnder(NAMESPACE_ROOT, canonical.decoded()).isPresent());
    }

    private Optional<CanonicalPath> canonicalize(@Nullable String requestSubPath) {
        if (requestSubPath == null) {
            return Optional.empty();
        }
        try {
            return pathValidator.validateDecodedPath("/" + PathSlashes.stripLeading(requestSubPath))
                    .filter(_ -> isUnicodeNormalized(requestSubPath))
                    .filter(this::withoutParameterOnDotSegment);
        } catch (UrlSecurityException _) {
            return Optional.empty();
        }
    }

    /**
     * Refuses, and counts, a path the Unicode fold of the {@code strict} policy changes: the gateway selected
     * the route, and judged the request, on the path as it stands here.
     */
    private boolean isUnicodeNormalized(String subPath) {
        if (Normalizer.isNormalized(subPath, Normalizer.Form.NFKC)) {
            return true;
        }
        eventCounter.increment(UrlSecurityFailureType.UNICODE_NORMALIZATION_CHANGED);
        return false;
    }

    /** Refuses, and counts as a traversal, a path one of whose segments is {@code .} or {@code ..} up to its {@code ;}. */
    private boolean withoutParameterOnDotSegment(CanonicalPath canonical) {
        for (String segment : canonical.decoded().split("/")) {
            if (segment.startsWith(".;") || segment.startsWith("..;")) {
                eventCounter.increment(UrlSecurityFailureType.PATH_TRAVERSAL_DETECTED);
                return false;
            }
        }
        return true;
    }

    private static Optional<Path> confineUnder(Path root, String canonical) {
        Path confinedRoot = root.toAbsolutePath().normalize();
        try {
            Path resolved = confinedRoot.resolve(PathSlashes.stripLeading(canonical)).normalize();
            return resolved.startsWith(confinedRoot) ? Optional.of(resolved) : Optional.empty();
        } catch (InvalidPathException _) {
            return Optional.empty();
        }
    }
}
