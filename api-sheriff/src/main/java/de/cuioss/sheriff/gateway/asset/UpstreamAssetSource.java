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

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.file.Path;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLContext;

import de.cuioss.sheriff.gateway.config.model.AccessLevel;
import de.cuioss.sheriff.gateway.config.model.HttpMethod;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.http.PathSlashes;
import de.cuioss.sheriff.token.commons.transport.BoundedBodyHandler;
import de.cuioss.sheriff.token.commons.transport.BoundedBodyHandler.BoundedBody;
import de.cuioss.sheriff.token.commons.transport.BoundedBodyHandler.OverLimitPolicy;
import org.jspecify.annotations.Nullable;

/**
 * The secondary-origin {@link AssetSource} (decision: ADR-0014).
 * <p>
 * Serves assets from an upstream named by the same fixed topology the proxy action uses. The
 * fetch does <em>not</em> ride the proxy data plane: this class builds its own
 * {@code java.net.http.HttpClient} ({@link HttpUpstreamFetcher}), outside the proxy's pool, circuit
 * breaker and {@code egress_tls} block, with its own SSRF controls. The target is a
 * {@link ResolvedUpstream} decomposed at boot from a topology alias, so the host is
 * never attacker-controlled; the untrusted request remainder is confined by the shared
 * {@link PathConfinement} (over a synthetic base, rejecting traversal/encoding) BEFORE
 * the upstream is touched, and only appended to the resolved base path. The single
 * blocking fetch is delegated to an {@link UpstreamFetcher} seam whose
 * {@linkplain #httpFetcher(Duration, Duration, long) default} embodies the SSRF
 * controls: a scheme allowlist ({@code http}/{@code https}), {@code followRedirects}
 * set to {@code NEVER}, a connect timeout, a deadline for the whole exchange, and a bounded
 * response body.
 * <p>
 * <strong>What the origin may answer.</strong> A {@code 3xx}, a {@code 401} and a {@code 407} of
 * the origin are answered {@code 502}: the gateway follows no redirect and holds no credential for
 * the origin, so each is a fault of the origin leg, and relaying it would let the origin send the
 * user of the gateway's host to an address of its choosing, or make the browser ask for credentials
 * in the gateway's name. Every other status is relayed in the governed envelope, which also strips
 * {@code Location}, {@code Refresh} and {@code WWW-Authenticate} from whatever is relayed.
 * <p>
 * Every response is passed through {@link AssetResponseEnvelope}, so the gateway — not
 * the (possibly hostile) upstream — decides the response metadata: the content type is
 * taken from the fixed extension map (overriding the upstream's claim), {@code nosniff}
 * is set, an upstream {@code Set-Cookie} is stripped, and an
 * {@link AccessLevel#AUTHENTICATED} asset is forced to {@code no-store} even when the
 * upstream sent {@code Cache-Control: public}. The envelope also strips every header the
 * shared {@link de.cuioss.sheriff.gateway.http.ConnectionHeaders} policy names — this source
 * is the only one that proposes any, since {@code DirectoryAssetSource} has no connection to
 * describe — so the upstream's hop state never lands on the client's connection. Unless the route
 * sets {@code keep_identity_headers: true}, the envelope also removes the origin's
 * {@link de.cuioss.sheriff.gateway.http.UpstreamIdentityHeaders} ({@code Server},
 * {@code X-Powered-By}, …), the same set the proxy relay strips.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class UpstreamAssetSource implements AssetSource {

    /** The default upstream connect timeout. */
    public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(5);
    /**
     * The default upstream read timeout: the deadline of the whole exchange, from the request to the
     * last byte of the response body.
     */
    public static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(10);

    private static final int UNAUTHORIZED = 401;
    private static final int NOT_FOUND = 404;
    private static final int METHOD_NOT_ALLOWED = 405;
    private static final int PROXY_AUTHENTICATION_REQUIRED = 407;
    private static final int LOWEST_REDIRECT_STATUS = 300;
    private static final int PAYLOAD_TOO_LARGE = 413;
    private static final int BAD_GATEWAY = 502;
    private static final int GATEWAY_TIMEOUT = 504;
    private static final int LOWEST_ERROR_STATUS = 400;
    private static final byte[] EMPTY_BODY = new byte[0];
    /**
     * The synthetic confinement base: it never touches the filesystem, but gives the
     * shared {@link PathConfinement} a non-root anchor so a remainder that traverses
     * above it is rejected (a {@code "/"} anchor would confine nothing).
     */
    private static final Path CONFINEMENT_BASE = Path.of("/__sheriff_asset_base__");

    private final ResolvedUpstream upstream;
    private final AccessLevel access;
    private final PathConfinement confinement;
    private final UpstreamFetcher fetcher;
    private final long maxBytes;
    private final Map<String, String> operatorContentTypes;
    private final boolean keepIdentityHeaders;

    /**
     * Creates a source for a fixed-topology upstream and route access level, using the
     * {@linkplain #httpFetcher(Duration, Duration, long) SSRF-guarded HTTP fetcher} and the
     * default timeouts and size cap.
     *
     * @param upstream             the boot-resolved upstream target (mandatory)
     * @param access               the serving route's effective access level (mandatory)
     * @param confinement          the path confinement (mandatory); the gateway hands every source
     *                             the one instance that counts on its shared security event counter
     * @param operatorContentTypes the boot-resolved add-only content-type additions
     *                             (mandatory; empty when unconfigured)
     * @param keepIdentityHeaders  whether the serving route keeps the origin's
     *                             {@link de.cuioss.sheriff.gateway.http.UpstreamIdentityHeaders}
     *                             ({@code keep_identity_headers: true}); {@code false} strips them
     */
    public UpstreamAssetSource(ResolvedUpstream upstream, AccessLevel access, PathConfinement confinement,
            Map<String, String> operatorContentTypes, boolean keepIdentityHeaders) {
        this(upstream, access, confinement,
                httpFetcher(DEFAULT_CONNECT_TIMEOUT, DEFAULT_READ_TIMEOUT, AssetSource.DEFAULT_MAX_BYTES),
                AssetSource.DEFAULT_MAX_BYTES, operatorContentTypes, keepIdentityHeaders);
    }

    /**
     * Creates a source with an explicit confinement, fetch seam, and size cap.
     * <p>
     * <strong>The fetch-cap / serve-cap relation is enforced, not asserted.</strong> The two bounds
     * are separate parameters — a supplied {@code fetcher} is already built, so this constructor
     * cannot read the cap inside it — and the mismatch that matters is a fetcher capped BELOW
     * {@code maxBytes}: it returns a body truncated at its own, lower limit, which is short enough
     * to pass any length check {@link #serve} could apply. Prose asking the caller to keep the caps
     * in agreement is not a defence against that, because the failure is silent by construction.
     * <p>
     * The seam therefore carries the fact rather than the obligation:
     * {@link UpstreamFetcher.Fetched#truncated()} reports whether the body is a prefix, and
     * {@link #serve} answers a truncated fetch with a {@code 413} refusal. A mismatched pair now
     * degrades to a visible refusal instead of a {@code 200} carrying a partial asset. Note what
     * this does and does not buy: it makes the truncation unservable, it does NOT make the two caps
     * agree — a fetcher capped below {@code maxBytes} still refuses assets this source would
     * otherwise serve.
     * <p>
     * The production path keeps the caps aligned anyway: the {@linkplain
     * #UpstreamAssetSource(ResolvedUpstream, AccessLevel, PathConfinement, Map, boolean) short constructor} passes
     * {@link AssetSource#DEFAULT_MAX_BYTES} to both, so both derive from the one shared seam.
     *
     * @param upstream             the boot-resolved upstream target (mandatory)
     * @param access               the serving route's effective access level (mandatory)
     * @param confinement          the shared path confinement (mandatory)
     * @param fetcher              the upstream fetch seam (mandatory); a seam whose own cap is
     *                             lower than {@code maxBytes} yields refusals rather than truncated
     *                             bodies — see the relation above
     * @param maxBytes             the maximum served-asset size in bytes
     * @param operatorContentTypes the boot-resolved add-only content-type additions
     *                             (mandatory; empty when unconfigured). Resolved once at
     *                             boot and read-only thereafter — no per-request lookup
     *                             and no shared mutable state.
     * @param keepIdentityHeaders  whether the serving route keeps the origin's
     *                             {@link de.cuioss.sheriff.gateway.http.UpstreamIdentityHeaders}
     *                             ({@code keep_identity_headers: true}); {@code false} strips them
     */
    public UpstreamAssetSource(ResolvedUpstream upstream, AccessLevel access, PathConfinement confinement,
            UpstreamFetcher fetcher, long maxBytes, Map<String, String> operatorContentTypes,
            boolean keepIdentityHeaders) {
        this.upstream = Objects.requireNonNull(upstream, "upstream");
        this.access = Objects.requireNonNull(access, "access");
        this.confinement = Objects.requireNonNull(confinement, "confinement");
        this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
        this.maxBytes = maxBytes;
        this.operatorContentTypes = Map.copyOf(
                Objects.requireNonNull(operatorContentTypes, "operatorContentTypes"));
        this.keepIdentityHeaders = keepIdentityHeaders;
    }

    /**
     * The fetch seam this source will use — the one supplied to the
     * {@linkplain #UpstreamAssetSource(ResolvedUpstream, AccessLevel, PathConfinement, UpstreamFetcher,
     * long, Map, boolean) explicit-seam constructor}, or the one the
     * {@linkplain #UpstreamAssetSource(ResolvedUpstream, AccessLevel, PathConfinement, Map, boolean) short
     * constructor} built.
     * <p>
     * It exists so the short constructor's wiring is verifiable: paired with
     * {@link HttpUpstreamFetcher}'s budget accessors it makes the timeouts that constructor actually
     * passed readable, where re-reading {@link #DEFAULT_CONNECT_TIMEOUT} and
     * {@link #DEFAULT_READ_TIMEOUT} from their own declarations would establish nothing about what
     * the constructor did with them. Package-private on purpose — this is a verification seam, not a
     * configuration surface.
     *
     * @return the fetch seam this source fetches through
     * @since 1.0
     */
    UpstreamFetcher fetcher() {
        return fetcher;
    }

    /**
     * Serves the confined upstream asset addressed by {@code remainder}.
     *
     * @param method    the request verb; only {@code GET} and {@code HEAD} are served
     * @param remainder the untrusted request path remainder after the route prefix
     * @return the governed {@link Served} response — {@code 405} for a non-read verb,
     *         {@code 404} for a confinement rejection, {@code 502} for a disallowed
     *         scheme, a fetch error, or an origin answering {@code 3xx}, {@code 401} or
     *         {@code 407}, {@code 504} on a timeout, {@code 413} for an
     *         oversized <em>or truncated</em> body, otherwise the governed upstream status
     */
    @Override
    public Served serve(HttpMethod method, String remainder) {
        Objects.requireNonNull(method, "method");
        if (!AssetResponseEnvelope.isAllowedMethod(method)) {
            return new Served(METHOD_NOT_ALLOWED, AssetResponseEnvelope.methodNotAllowedHeaders(), EMPTY_BODY);
        }
        if (!isAllowedScheme(upstream.scheme())) {
            return new Served(BAD_GATEWAY, Map.of(), EMPTY_BODY);
        }
        Optional<String> confined = confinedRemainder(remainder);
        if (confined.isEmpty()) {
            return new Served(NOT_FOUND, Map.of(), EMPTY_BODY);
        }
        URI target;
        try {
            target = upstreamUri(confined.get());
        } catch (URISyntaxException _) {
            return new Served(BAD_GATEWAY, Map.of(), EMPTY_BODY);
        }
        UpstreamFetcher.Fetched fetched;
        try {
            fetched = fetcher.fetch(target);
        } catch (UpstreamTimeoutException _) {
            return new Served(GATEWAY_TIMEOUT, Map.of(), EMPTY_BODY);
        } catch (IOException _) {
            return new Served(BAD_GATEWAY, Map.of(), EMPTY_BODY);
        }
        // An origin-leg fault is answered 502 whatever the size of its body: the body is never served,
        // so its length decides nothing, and a 413 would hide the redirect or challenge behind it.
        if (isOriginLegFault(fetched.status())) {
            return new Served(BAD_GATEWAY, Map.of(), EMPTY_BODY);
        }
        // Two independent refusals, both landing on 413 — consistent with the directory source's
        // over-cap answer. The length check catches a body that overruns THIS source's cap; the
        // truncation signal catches a fetch that stopped at its OWN, possibly lower, cap and
        // therefore returned a prefix. The prefix is short, so only the explicit signal can refuse
        // it — serving it would pass a partial asset off as the whole one.
        if (fetched.truncated() || fetched.body().length > maxBytes) {
            return new Served(PAYLOAD_TOO_LARGE, Map.of(), EMPTY_BODY);
        }
        Map<String, String> governed = AssetResponseEnvelope.governedHeaders(
                filenameOf(confined.get()), access, fetched.headers(), operatorContentTypes, keepIdentityHeaders);
        boolean serveBody = method == HttpMethod.GET && fetched.status() < LOWEST_ERROR_STATUS;
        byte[] body = serveBody ? fetched.body() : EMPTY_BODY;
        return new Served(fetched.status(), governed, body);
    }

    private Optional<String> confinedRemainder(String remainder) {
        return confinement.confine(CONFINEMENT_BASE, remainder)
                .map(confined -> "/" + CONFINEMENT_BASE.relativize(confined).toString().replace('\\', '/'));
    }

    /**
     * Joins the confined remainder onto the upstream base path. The base loses its whole trailing run
     * of slashes, exactly as the proxy dispatch strips the same base ({@link PathSlashes}), so one
     * topology alias reaches one upstream path whichever terminal action serves it.
     */
    private URI upstreamUri(String urlRemainder) throws URISyntaxException {
        String prefix = PathSlashes.stripTrailing(upstream.basePath());
        String path = "/".equals(urlRemainder) && prefix.isEmpty() ? "/" : prefix + urlRemainder;
        return new URI(upstream.scheme(), null, upstream.host(), upstream.port(), path, null, null);
    }

    private static String filenameOf(String urlRemainder) {
        int lastSlash = urlRemainder.lastIndexOf('/');
        return lastSlash < 0 ? urlRemainder : urlRemainder.substring(lastSlash + 1);
    }

    /**
     * Whether an origin status is a fault of the gateway's own leg to the origin rather than an
     * answer for the client: a redirect the fetch does not follow ({@code 3xx}), or a demand for
     * credentials the gateway does not hold ({@code 401}, {@code 407}).
     *
     * @param status the status the origin answered
     * @return {@code true} when the status is answered {@code 502}
     */
    private static boolean isOriginLegFault(int status) {
        return status >= LOWEST_REDIRECT_STATUS && status < LOWEST_ERROR_STATUS
                || status == UNAUTHORIZED
                || status == PROXY_AUTHENTICATION_REQUIRED;
    }

    private static boolean isAllowedScheme(String scheme) {
        return "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
    }

    /**
     * The SSRF-guarded default fetch seam: a blocking JDK HTTP client that never follows
     * redirects, honours a connect timeout and a deadline for the whole exchange, and reads a <strong>streamed</strong>,
     * mid-flight-abort-capped body — consistent with the proxy data plane's
     * {@code DispatchStage.ByteCappedBodyStream} (ADR-0006): the fetch never buffers the whole
     * upstream body before enforcing {@code maxBytes}. The body is read through the library's
     * {@link BoundedBodyHandler} in its {@link OverLimitPolicy#TRUNCATE truncating} mode, which
     * cancels the subscription as soon as the cap is crossed, keeps exactly the bytes up to the cap,
     * and flags the body as truncated — the flag {@link #serve} refuses with a {@code 413}.
     * <p>
     * The redirect-{@code NEVER} policy is the SSRF control that keeps a hostile upstream
     * from bouncing the fetch to an internal address; the fixed-topology target supplied
     * by {@link ResolvedUpstream} keeps the host itself off the attacker's control.
     * <p>
     * <strong>TLS posture is explicit, not inherited.</strong> The client is built with
     * {@code sslContext(SSLContext.getDefault())} — the JVM default trust store with the JDK's own
     * hostname verification, which is exactly what the builder would use with no context set, so
     * pinning it changes no behaviour. This asset-origin leg stays outside the {@code egress_tls}
     * block (ADR-0040): no gateway key relaxes its hostname check or names a trust profile for it.
     * The pin exists so the egress TLS posture fitness function ({@code EgressTlsPostureArchTest})
     * sees a posture call at this construction site instead of an implicit library default that an
     * upstream change could move.
     *
     * @param connectTimeout the connect timeout
     * @param readTimeout    the deadline of the whole exchange — the response head <em>and</em> its
     *                       body must have arrived within it
     * @param maxBytes       the response body cap in bytes
     * @return the SSRF-guarded fetch seam
     * @throws IllegalArgumentException when {@code maxBytes} is negative or above
     *                                  {@link BoundedBodyHandler#MAX_CEILING}
     */
    public static UpstreamFetcher httpFetcher(Duration connectTimeout, Duration readTimeout, long maxBytes) {
        return new HttpUpstreamFetcher(connectTimeout, readTimeout, maxBytes);
    }

    /**
     * The default fetch seam {@link #httpFetcher(Duration, Duration, long)} builds, as a named type
     * rather than a lambda.
     * <p>
     * The behaviour is the lambda's, unchanged. What the named type adds is that the budgets it was
     * constructed with stay readable afterwards: a lambda closing over two {@link Duration}s is
     * opaque, so nothing downstream could tell which values a caller passed, and an assertion about
     * a constructor's timeout wiring had no choice but to re-read the constants and establish
     * nothing. Package-private, with package-private accessors — a verification seam, not a
     * configuration surface.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    static final class HttpUpstreamFetcher implements UpstreamFetcher {

        /** The label the bounded body handler names this origin by in its over-limit message. */
        private static final String BODY_ORIGIN = "asset upstream";

        private final HttpClient client;
        private final Duration connectTimeout;
        private final Duration readTimeout;
        private final HttpResponse.BodyHandler<BoundedBody> bodyHandler;

        HttpUpstreamFetcher(Duration connectTimeout, Duration readTimeout, long maxBytes) {
            this.connectTimeout = Objects.requireNonNull(connectTimeout, "connectTimeout");
            this.readTimeout = Objects.requireNonNull(readTimeout, "readTimeout");
            this.bodyHandler = BoundedBodyHandler.ofBytes(maxBytes, OverLimitPolicy.TRUNCATE, BODY_ORIGIN);
            this.client = HttpClient.newBuilder()
                    .sslContext(defaultSslContext())
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .connectTimeout(connectTimeout)
                    .build();
        }

        /**
         * @return the connect budget this seam was built with
         */
        Duration connectTimeout() {
            return connectTimeout;
        }

        /**
         * @return the whole-exchange read budget this seam was built with
         */
        Duration readTimeout() {
            return readTimeout;
        }

        /**
         * Fetches the target within the read budget.
         * <p>
         * <strong>One deadline bounds the whole exchange, the body included, and it is this
         * method's own.</strong> An origin that sends its head and then stops would otherwise hold
         * this thread and the request's admission permit for as long as it likes. So the exchange
         * runs asynchronously and this method waits for it no longer than the budget; at the deadline
         * the exchange is cancelled, which closes its connection, and the fetch fails as a timeout.
         * <p>
         * The request carries no timeout of the JDK client ({@link HttpRequest.Builder#timeout})
         * beside it. Whether that timeout bounds a body that stalls after the head depends on the Java
         * version, and where it does, a second timer of the same length races this one: when it wins
         * inside the body, the exchange fails as a plain {@link IOException} of a short body and the
         * stall would be answered as a failed fetch on one run and as a timeout on the next.
         */
        @Override
        public Fetched fetch(URI target) throws IOException {
            HttpRequest request = HttpRequest.newBuilder(target).GET().build();
            CompletableFuture<HttpResponse<BoundedBody>> exchange = client.sendAsync(request, bodyHandler);
            HttpResponse<BoundedBody> response;
            try {
                response = exchange.get(readTimeout.toNanos(), TimeUnit.NANOSECONDS);
            } catch (TimeoutException timeout) {
                exchange.cancel(true);
                throw new UpstreamTimeoutException(timeout);
            } catch (ExecutionException failed) {
                throw fetchFailure(failed.getCause());
            } catch (InterruptedException interrupted) {
                exchange.cancel(true);
                Thread.currentThread().interrupt();
                throw new IOException("upstream fetch interrupted", interrupted);
            }
            // Crossing THIS seam's cap is what makes the body a prefix rather than the whole
            // response; the handler kept the bytes up to the cap and reports the crossing itself.
            BoundedBody body = response.body();
            Map<String, String> headers = new LinkedHashMap<>();
            response.headers().map().forEach((name, values) -> {
                if (!values.isEmpty()) {
                    // Every line of a repeated field, as the one line RFC 9110 section 5.3 defines as
                    // equivalent: a second Vary or Cache-Control line of the origin is not dropped.
                    headers.put(name, String.join(", ", values));
                }
            });
            return new UpstreamFetcher.Fetched(response.statusCode(), headers, body.bytes(), body.truncated());
        }

        /**
         * Maps the failure of an asynchronous exchange to the failure {@link #fetch} reports: a
         * timeout of the JDK client as an {@link UpstreamTimeoutException}, an {@link IOException} as
         * itself, anything else wrapped in one.
         */
        private static IOException fetchFailure(@Nullable Throwable cause) {
            if (cause instanceof HttpTimeoutException timeout) {
                return new UpstreamTimeoutException(timeout);
            }
            if (cause instanceof IOException transport) {
                return transport;
            }
            return new IOException("upstream fetch failed", cause);
        }

        /**
         * Resolves the JVM default {@link SSLContext} the asset-origin client is pinned to — the same
         * context {@link HttpClient.Builder} would fall back to when none is set, so pinning it changes
         * no behaviour and only makes the posture visible at the construction site.
         *
         * @return the JVM default TLS context
         * @throws IllegalStateException when the JVM offers no default TLS context — a construction-time
         *                               failure, since a client that cannot negotiate TLS must not be
         *                               built at all
         */
        private static SSLContext defaultSslContext() {
            try {
                return SSLContext.getDefault();
            } catch (NoSuchAlgorithmException unavailable) {
                throw new IllegalStateException(
                        "the JVM default TLS context is required for the asset-origin HTTP client", unavailable);
            }
        }
    }

    /**
     * The upstream fetch seam — a single blocking GET against a fixed-topology target,
     * governed for SSRF by its implementation.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    @FunctionalInterface
    public interface UpstreamFetcher {

        /**
         * Fetches the target, never following redirects.
         *
         * @param target the fully-resolved upstream URI
         * @return the raw upstream response
         * @throws IOException on a transport failure; an
         *                     {@link UpstreamTimeoutException} signals a timeout
         */
        Fetched fetch(URI target) throws IOException;

        /**
         * A raw upstream response, before gateway governance.
         *
         * @param status    the upstream HTTP status
         * @param headers   the upstream response headers (the lines of a repeated name joined by {@code ", "})
         * @param body      the upstream response body, possibly truncated at the seam's own cap
         * @param truncated {@code true} when the fetch stopped at its own body cap, so {@code body}
         *                  is a PREFIX of the upstream response rather than the whole of it. This is
         *                  the explicit overflow signal a caller needs: the body length alone cannot
         *                  carry it, because a seam capped below the caller's own limit returns a
         *                  short body that is indistinguishable from a complete one. A truncated
         *                  response is never servable content — {@link UpstreamAssetSource#serve}
         *                  refuses it rather than passing a silent prefix off as the asset.
         * @author API Sheriff Team
         * @since 1.0
         */
        record Fetched(int status, Map<String, String> headers, byte[] body, boolean truncated) {

            /**
             * Canonical constructor defensively copying the headers and body.
             */
            public Fetched {
                headers = Map.copyOf(Objects.requireNonNull(headers, "headers"));
                body = Objects.requireNonNull(body, "body").clone();
            }

            /**
             * @return a defensive copy of the upstream body
             */
            @Override
            public byte[] body() {
                return body.clone();
            }

            /**
             * Value equality over the status, headers, and body <em>content</em> — the
             * generated accessor would compare the {@code body} array by identity, so it
             * is overridden to use {@link Arrays#equals(byte[], byte[])}.
             *
             * @param other the object to compare against
             * @return {@code true} when {@code other} is a {@code Fetched} with the same
             *         status, headers, body bytes, and truncation signal
             */
            @Override
            public boolean equals(Object other) {
                if (this == other) {
                    return true;
                }
                return other instanceof Fetched(var otherStatus, var otherHeaders, var otherBody,
                        var otherTruncated)
                        && status == otherStatus
                        && truncated == otherTruncated
                        && headers.equals(otherHeaders)
                        && Arrays.equals(body, otherBody);
            }

            /**
             * Content-based hash consistent with {@link #equals(Object)} — the
             * {@code body} array contributes via {@link Arrays#hashCode(byte[])} rather
             * than identity.
             *
             * @return the content hash
             */
            @Override
            public int hashCode() {
                return Objects.hash(status, headers, Arrays.hashCode(body), truncated);
            }

            /**
             * Renders the status, headers, and truncation signal with only the body
             * <em>length</em> — the raw upstream body bytes are never dumped, since they may
             * carry sensitive content on this security-focused gateway.
             *
             * @return a body-content-free description of this upstream response
             */
            @Override
            public String toString() {
                return "Fetched[status=%d, headers=%s, body.length=%d, truncated=%b]"
                        .formatted(status, headers, body.length, truncated);
            }
        }
    }

    /**
     * Signals that the upstream fetch exceeded its read timeout.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    public static final class UpstreamTimeoutException extends IOException {

        private static final long serialVersionUID = 1L;

        /**
         * @param cause the underlying timeout
         */
        public UpstreamTimeoutException(Throwable cause) {
            super("upstream fetch timed out", cause);
        }
    }
}
