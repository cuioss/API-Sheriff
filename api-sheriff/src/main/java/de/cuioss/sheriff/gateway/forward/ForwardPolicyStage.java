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
package de.cuioss.sheriff.gateway.forward;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Stream;

import de.cuioss.http.forwarded.ForwardedHeaderResolver;
import de.cuioss.http.forwarded.ResolvedForwarding;
import de.cuioss.http.security.validation.HeaderNameFold;
import de.cuioss.sheriff.gateway.config.model.CookieAllow;
import de.cuioss.sheriff.gateway.config.model.CookiesConfig;
import de.cuioss.sheriff.gateway.config.model.ForwardConfig;
import de.cuioss.sheriff.gateway.config.model.HttpMethod;
import de.cuioss.sheriff.gateway.http.ConnectionHeaders;
import de.cuioss.sheriff.gateway.http.GatewayCookies;
import de.cuioss.sheriff.gateway.pipeline.PipelineRequest;
import de.cuioss.sheriff.gateway.pipeline.QueryParameter;
import org.jspecify.annotations.Nullable;

/**
 * Stage 5 — the zero-trust forward policy, run after authentication and before upstream dispatch.
 * <p>
 * The stage computes exactly what crosses to the upstream <em>within a route the request is already
 * authorised for</em>. Deny-by-default lives at the URL layer, not here: a request matching no route
 * reaches no upstream at all.
 * <ul>
 *   <li><strong>Three forward modes, per dimension.</strong> Headers and query parameters each
 *       resolve one of three postures independently: a <em>positive-list</em> when
 *       {@code headers_allow} / {@code query_allow} is declared (only the named entries cross), a
 *       <em>negative-list</em> when {@code headers_deny} / {@code query_deny} is declared
 *       (everything crosses except the named entries), and <em>forward-all</em> when neither is
 *       declared. A declared-empty list is not the same as an absent one: {@code query_allow: []}
 *       is a positive-list admitting nothing, while an absent {@code query_allow} is forward-all.
 *       Declaring both lists for one dimension is refused at boot.</li>
 *   <li><strong>{@code headers_deny} matches every spelling of a name.</strong> A deny entry and a
 *       client-sent name are compared {@linkplain ConnectionHeaders#separatorFolded separator-folded}
 *       — lower case, {@code _} read as {@code -} — so {@code headers_deny: [X-Debug]} withholds
 *       {@code X_Debug} and {@code x_debug} as well: a CGI-folding backend reads all of them as one
 *       {@code HTTP_X_DEBUG}. The same comparison decides whether a deny entry beats the protocol
 *       set.</li>
 *   <li><strong>Query lists match the decoded name; the raw pair crosses.</strong> The query
 *       arrives in its raw, still-percent-encoded wire form and crosses byte-for-byte as the security
 *       filter validated it (ADR-0047), but {@code query_allow} / {@code query_deny} compare the
 *       percent-decoded name. That is the fail-closed direction: the upstream decodes
 *       {@code %74oken} to {@code token}, so comparing raw spellings would let a percent-encoded
 *       name evade a deny entry. A name with no well-formed decoding crosses only under
 *       forward-all. The lists judge {@code &}-split pairs only, so a raw {@code ;} inside a pair
 *       stays part of that pair here; the edge renders it as {@code %3B} on every route, so a
 *       {@code ;}-splitting upstream cannot read a second, unjudged parameter out of it.</li>
 *   <li><strong>The gateway-owned never-forward set.</strong> Whatever mode a route resolves, the
 *       {@link ConnectionHeaders#REQUEST_STRIP} names are withheld from the upstream, for every
 *       peer — this is what makes the forward-all baseline safe. The
 *       {@link ConnectionHeaders#REQUEST_READMITTABLE} members — {@code Authorization}, the
 *       provenance and URL-override class and the identity and method-override class — are
 *       re-admitted only under a positive-list naming the
 *       member (membership compared separator-folded; the client header is then looked up under the
 *       entry's own spelling, case-insensitively), and only the named member crosses; forward-all and a
 *       negative-list never re-admit one. {@code TE} crosses only as the {@code trailers}
 *       token.</li>
 *   <li><strong>A repeated header crosses whole.</strong> A client may send a field on several
 *       lines (RFC 9110 section 5.3). Every line of a copied header crosses, joined in order by
 *       {@code ", "} into the one line the section defines as equivalent — never the first line
 *       alone, which would cut a list-valued field such as {@code Accept} short. The exception is a
 *       header of which the gateway itself judges one value ({@link JudgedHeaders}) —
 *       {@code Authorization}, {@code Sec-Fetch-Site}, {@code Sec-Fetch-Mode},
 *       {@code Sec-Fetch-Dest}, and every header some route of the table matches on in
 *       {@code match.headers}: it crosses as the judged first line alone, on every route, and another
 *       {@code -}/{@code _} spelling of its name does not cross.</li>
 *   <li><strong>A header the client's {@code Connection} field nominates does not cross.</strong>
 *       Each token of the request's {@code Connection} names a field meant for the hop the gateway
 *       terminates (RFC 9110 section 7.6.1), so the client's copy of that field is removed. Only
 *       what the client sent is removed: the nomination is read before {@code set_headers}, the
 *       regenerated forwarding headers and the mediated bearer are applied, so a client cannot use
 *       it to strip a header the gateway adds, and a re-admitted member of the never-forward set
 *       is not removed either.</li>
 *   <li><strong>The {@code Cookie} header is rebuilt, never copied.</strong> No forward mode copies
 *       the client's {@code Cookie}: the header is governed by the route's {@code cookies} block
 *       alone, and {@link #admittedCookiePairs} decides which of its pairs cross. The gateway's own
 *       cookies ({@link GatewayCookies}) are dropped under every mode; then {@code none} sends no
 *       {@code Cookie}, a list keeps only the pairs whose exact name it lists, and {@code all} keeps
 *       the rest. The kept pairs are rejoined with {@code "; "} in their inbound order, duplicates
 *       included, and the header is omitted when nothing is kept.</li>
 *   <li><strong>The gateway-understood protocol set.</strong> The {@link #PROTOCOL_HEADERS} names
 *       cross on their own, so an operator never has to enumerate HTTP mechanics to make a backend
 *       work. Under forward-all the set is redundant; under a positive-list it is where it earns its
 *       keep. A {@code headers_deny} entry naming one of them still wins — the set is applied only
 *       to names the mode copy did not already refuse.</li>
 *   <li><strong>Regenerated forwarding headers.</strong> Inbound {@code X-Forwarded-*} /
 *       {@code Forwarded} headers are NEVER propagated — they are regenerated through the shared
 *       {@link ForwardedHeaderResolver}, emitting {@code X-Forwarded-*} always and RFC 7239
 *       {@code Forwarded} additionally when {@code emit: both}. When the immediate TCP peer is not a
 *       {@linkplain TcpPeerGate#isTrustedPeer(String) trusted proxy}, inbound forwarding headers are
 *       ignored (a spoofed chain from an untrusted peer never influences the regenerated set). The
 *       client copy skips this set on <em>every</em> mode, forward-all included — a regenerated
 *       header is never copied from the client. The four {@code X-Proxy*} headers the resolver also
 *       reads ({@code X-ProxyScheme}, {@code X-ProxyHost}, {@code X-ProxyPort},
 *       {@code X-ProxyContextPath}) are treated the same way — see {@link #RESOLVER_INPUT_HEADERS}:
 *       masked from the resolver for an untrusted peer and never copied from the client, under any
 *       mode. The provenance names the resolver does <em>not</em> read — the vendor client-IP
 *       aliases and the provenance and URL-override class — are withheld by the never-forward set
 *       above instead, for trusted and untrusted peers alike.</li>
 *   <li><strong>Static set headers.</strong> {@code set_headers} are merged after the client copy
 *       and the protocol set, so an operator's explicit value is never silently overridden by the
 *       inbound request. A client header whose name is another {@code -}/{@code _} spelling of a
 *       {@code set_headers} name is removed first: an upstream that reads the two characters as one
 *       would otherwise see the client's value beside, or instead of, the operator's.</li>
 *   <li><strong>Mediated bearer.</strong> Stage 4 records the mediated bearer on the request in
 *       two cases. On a {@code require: session} route and on the session branch of a
 *       {@code session_fallback} route it records the session's access token, and only when the
 *       route's effective {@code token_relay} is {@code true}; with {@code token_relay: false} it
 *       records none. On the bearer branch of a {@code session_fallback} route it records the
 *       validated client token, independent of {@code token_relay}. When one is recorded it is
 *       rendered here as the outbound {@code Authorization: Bearer} <em>last</em>, so it wins over
 *       any inbound {@code Authorization} a mode happened to forward and over a static
 *       {@code Authorization} in {@code set_headers}. A plain {@code require: bearer} route resolves
 *       none.</li>
 *   <li><strong>Conditional requests.</strong> The two {@link #CONDITIONAL_HEADERS} validators whose
 *       answer is a {@code 304} — {@code If-None-Match} and {@code If-Modified-Since} — are the
 *       protocol set's gated tier. On the {@link #NOT_MODIFIED_METHODS} ({@code GET} and
 *       {@code HEAD}) they cross only when the route enables {@code not_modified}, which is the same
 *       flag the response direction reads before relaying {@code ETag} / {@code Last-Modified}. The
 *       gate holds in <em>every</em> forward mode: with the flag off a validator on a {@code GET} or
 *       {@code HEAD} is withheld under forward-all, under a negative-list that does not name it, and
 *       under a positive-list that names it in {@code headers_allow}. Gating both halves on one
 *       flag, in every mode, is what stops the gateway asking a question whose answer it then
 *       discards. On every other method no {@code 304} can answer them, so they cross with the
 *       unconditional tier whatever the flag says: {@code If-None-Match} is there a write
 *       precondition answered {@code 412} — a create-only {@code PUT} carrying
 *       {@code If-None-Match: *} keeps its guard — and {@code If-Modified-Since}, defined only for
 *       {@code GET} and {@code HEAD}, is ignored by the origin. The other three
 *       RFC 9110 §13 validators — {@code If-Match}, {@code If-Unmodified-Since} and
 *       {@code If-Range} — are not gated on any method: withholding them would not discard an
 *       answer but change what the request means. {@code set_headers} is operator configuration
 *       rather than client input and is not gated.</li>
 * </ul>
 * <p>
 * <strong>The application order is pinned, and it encodes a precedence rule.</strong>
 * {@link #process} runs: the mode copy, the never-forward strip and — on a {@code GET} or
 * {@code HEAD} when {@code not_modified} is off — the withholding of the conditional validators,
 * then the rebuilt {@code Cookie},
 * then the protocol set, then the removal of the client's copy of every header its {@code Connection}
 * field nominates, then the removal of every other spelling of a judged header and of a
 * {@code set_headers} name, then {@code set_headers}, then the regenerated forwarding headers, then the
 * mediated bearer. Two sentences explain every step of it — <em>operator configuration beats client input</em>, so
 * {@code set_headers} is merged after everything sourced from the request; and <em>gateway-owned
 * transport truth beats operator configuration</em>, so regeneration and the mediated bearer are
 * merged after {@code set_headers}, with the mediated bearer last.
 * <p>
 * The outbound header map is keyed case-insensitively, matching RFC 9110 field-name semantics: a
 * later stage replaces an earlier stage's value for the same field however either spelled it. Without
 * that, an inbound lower-cased {@code content-type} and an operator's {@code Content-Type} would both
 * reach the upstream and the precedence rule above would not hold.
 * <p>
 * The stage is framework-agnostic: the immediate peer address is supplied on the
 * {@link PipelineRequest} by the edge.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class ForwardPolicyStage {

    static final String EMIT_BOTH = "both";
    private static final String FORWARDED_HEADER = "Forwarded";
    private static final String TE = "te";
    /** The one {@code TE} value RFC 9110 admits end-to-end; every other value is hop-scoped. */
    private static final String TRAILERS = "trailers";
    /** The request cookie header — governed by the route's {@code cookies} block, never by a mode. */
    private static final String COOKIE = "Cookie";
    /** The request header whose tokens nominate hop-by-hop fields (RFC 9110 section 7.6.1). */
    private static final String CONNECTION = "Connection";
    /** The separator that joins the lines of a repeated header into one (RFC 9110 section 5.3). */
    private static final String FIELD_LINE_SEPARATOR = ", ";
    /** The separator the rebuilt {@code Cookie} header joins its kept pairs with (RFC 6265 §5.4). */
    private static final String COOKIE_PAIR_SEPARATOR = "; ";

    /**
     * Every header the {@link ForwardedHeaderResolver} reads, in its
     * {@linkplain ConnectionHeaders#separatorFolded separator-folded} spelling: the six names the
     * gateway regenerates — {@code X-Forwarded-For}, {@code -Host}, {@code -Proto}, {@code -Port},
     * {@code -Prefix} and RFC 7239 {@code Forwarded} — and the four {@code X-Proxy*} names the
     * resolver also takes the scheme, host, port and context path from: {@code X-ProxyScheme},
     * {@code X-ProxyHost}, {@code X-ProxyPort} and {@code X-ProxyContextPath}.
     * <p>
     * The gateway emits no {@code X-Proxy*} header, but the resolver reads them, so a client that
     * could reach the resolver with one could steer the regenerated {@code X-Forwarded-*} set. They
     * are therefore treated exactly like the six regenerated names: never copied from the client by
     * any forward mode, and masked from the resolver for a peer that is not a trusted proxy.
     * <p>
     * The list is written out because cui-http keeps the names in a package-private type, but it is
     * not trusted by hand: {@code ForwardPolicyStageTest.ResolverInputDrift} asks the resolver which
     * names it reads and fails when this set and those reads differ in either direction.
     */
    static final Set<String> RESOLVER_INPUT_HEADERS = Set.of(
            "x-forwarded-for", "x-forwarded-host", "x-forwarded-proto", "x-forwarded-port",
            "x-forwarded-prefix", "forwarded",
            "x-proxyscheme", "x-proxyhost", "x-proxyport", "x-proxycontextpath");

    /**
     * Whether {@code name} is a spelling of a header the {@link ForwardedHeaderResolver} reads — one
     * of the {@link #RESOLVER_INPUT_HEADERS}, the regenerated {@code X-Forwarded-*} / {@code Forwarded}
     * names and the {@code X-Proxy*} inputs. Tested on the
     * {@linkplain ConnectionHeaders#separatorFolded separator-folded} name, so the client copy skips
     * {@code X-Forwarded_For}, {@code X_Forwarded-For} and {@code X_ProxyHost} exactly as it skips the
     * canonical {@code X-Forwarded-For} and {@code X-ProxyHost}.
     * <p>
     * The folding is what closes the {@code -}/{@code _} equivalence class here rather than
     * enumerating its members: a CGI-folding backend resolves all four spellings of a two-separator
     * name to one variable, so a mixed spelling that crossed would let a client's claim land on the
     * same variable as the gateway's regenerated one. {@link ConnectionHeaders#REQUEST_STRIP} closes
     * the same class for the provenance names the resolver does <em>not</em> read; between the two,
     * every spelling of every provenance name the gateway knows of reaches one of the two sets.
     */
    private static boolean isResolverInputName(String name) {
        return RESOLVER_INPUT_HEADERS.contains(ConnectionHeaders.separatorFolded(name));
    }

    /**
     * The protocol-set tier that crosses whatever the route configures — content negotiation, range
     * requests, and the three RFC 9110 §13 preconditions whose meaning the gateway must not change:
     * {@code If-Match} and {@code If-Unmodified-Since}, which make a write conditional, and
     * {@code If-Range}, which travels with {@code Range}. These are the mechanics every backend speaks
     * and no operator should have to enumerate. Why the three preconditions sit here rather than in
     * the gated tier is explained on {@link #CONDITIONAL_HEADERS}.
     */
    static final List<String> UNCONDITIONAL_PROTOCOL_HEADERS = List.of(
            "Accept", "Accept-Encoding", "Accept-Language", "Content-Type", "Range", "If-Range",
            "If-Match", "If-Unmodified-Since");

    /**
     * The protocol-set tier gated by {@code not_modified} — the two RFC 9110 §13 validators whose
     * answer is a {@code 304 Not Modified}: {@code If-None-Match} and {@code If-Modified-Since}. They
     * ride the toggle because their answers ({@code ETag} / {@code Last-Modified}, and the
     * {@code 304}) are gated by the same flag in the response direction: forwarding a validator whose
     * response counterpart is then stripped would make the gateway ask a question it discards the
     * answer to.
     * <p>
     * The request half and the response half are one decision in every forward mode. With the toggle
     * off the validators on a {@link #NOT_MODIFIED_METHODS} request are withheld from the client
     * copy whatever the mode — forward-all, a negative-list, or a positive-list that names one in
     * {@code headers_allow} — so the request direction can never carry a validator the response
     * direction would then answer without its {@code ETag} / {@code Last-Modified}.
     * <p>
     * <strong>The gate is method-aware.</strong> RFC 9110 §13.1.2 and §13.1.3 give these two a
     * {@code 304} answer only on {@code GET} and {@code HEAD}. On any other method a failed
     * {@code If-None-Match} is answered {@code 412}, because there it is a write precondition —
     * {@code If-None-Match: *} is how a {@code PUT} says "create, never overwrite" — and
     * {@code If-Modified-Since} is ignored, because RFC 9110 §13.1.3 defines it only for {@code GET}
     * and {@code HEAD}. No {@code 304} can come back from such a request, so there is no discarded
     * answer to prevent; the validators cross on those methods exactly as the unconditional tier does.
     * <p>
     * The other three RFC 9110 §13 validators are deliberately <em>not</em> in this tier; they sit in
     * the unconditional tier and cross whatever the toggle says, because withholding them would not
     * discard an answer — it would change what the request means. A withheld {@code If-Match} or
     * {@code If-Unmodified-Since} turns a conditional write into an unconditional one, so the
     * {@code 412} that guards against a lost update never fires. A withheld {@code If-Range} leaves
     * {@code Range} on its own, so an origin whose representation has changed answers a resumed
     * download with a {@code 206} slice of the newer version instead of the full {@code 200}.
     */
    static final List<String> CONDITIONAL_HEADERS = List.of("If-None-Match", "If-Modified-Since");

    /**
     * The methods on which a failed {@link #CONDITIONAL_HEADERS} validator is answered
     * {@code 304 Not Modified} (RFC 9110 §13.1.2, §13.1.3) — the only methods whose validators the
     * {@code not_modified} gate withholds. On every other method the validators are write
     * preconditions and cross whatever the toggle says.
     */
    static final Set<HttpMethod> NOT_MODIFIED_METHODS = Set.of(HttpMethod.GET, HttpMethod.HEAD);

    /**
     * The gateway-understood protocol headers, both tiers together — the names that cross without an
     * operator entry.
     * <p>
     * Membership answers <em>"does the gateway know what this header means?"</em>, not "is it
     * technically necessary". The latter rule would admit {@code Authorization}, which
     * {@link ConnectionHeaders#REQUEST_STRIP} withholds, and {@code Cookie}, which crosses only as
     * the route's {@code cookies} policy rebuilds it — never on its own. {@code User-Agent}
     * is deliberately out on the same test: widely expected, required for nothing, and a backend that
     * genuinely needs it can name it.
     * <p>
     * The set is disjoint from {@link ConnectionHeaders#REQUEST_STRIP} by construction, which is why
     * applying it after the strip re-admits nothing the gateway owns. It is a fixed constant with no
     * configuration surface: an operator who wants one of these withheld denies it by name.
     */
    static final List<String> PROTOCOL_HEADERS = Stream.concat(
            UNCONDITIONAL_PROTOCOL_HEADERS.stream(), CONDITIONAL_HEADERS.stream()).toList();

    /**
     * The {@link #CONDITIONAL_HEADERS} in the lower-cased spelling
     * {@link ConnectionHeaders#separatorFolded} produces — the lookup {@link #withholdConditionalHeaders}
     * tests a client-sent name against once it has been folded. Derived from the one list rather than
     * written beside it, so the two cannot disagree.
     */
    private static final Set<String> FOLDED_CONDITIONAL_HEADERS = Set.copyOf(CONDITIONAL_HEADERS.stream()
            .map(ConnectionHeaders::separatorFolded).toList());

    private final ForwardedHeaderResolver resolver;
    private final TcpPeerGate peerGate;
    private final boolean emitForwarded;
    private final GatewayCookies gatewayCookies;
    private final JudgedHeaders judgedHeaders;

    /**
     * @param resolver       the shared, boot-wired forwarded-header resolver
     * @param peerGate       the immediate-TCP-peer trust gate (ADR-0003)
     * @param emitMode       the {@code forwarded.emit} mode ({@code x-forwarded} or {@code both})
     * @param gatewayCookies the gateway's own cookies, withheld from every upstream under every
     *                       {@code cookies} mode
     * @param judgedHeaders  the headers the gateway judges one line of, built from the whole route table
     */
    public ForwardPolicyStage(ForwardedHeaderResolver resolver, TcpPeerGate peerGate, String emitMode,
            GatewayCookies gatewayCookies, JudgedHeaders judgedHeaders) {
        this.resolver = Objects.requireNonNull(resolver, "resolver");
        this.peerGate = Objects.requireNonNull(peerGate, "peerGate");
        this.emitForwarded = EMIT_BOTH.equals(Objects.requireNonNull(emitMode, "emitMode"));
        this.gatewayCookies = Objects.requireNonNull(gatewayCookies, "gatewayCookies");
        this.judgedHeaders = Objects.requireNonNull(judgedHeaders, "judgedHeaders");
    }

    /**
     * Computes the upstream header and query projection for an already-authorised route, applying
     * the route's per-dimension forward mode and its cookie policy in the pinned order documented on
     * the class.
     *
     * @param request            the in-flight request context
     * @param forwardConfig      the selected route's {@code forward} block
     * @param cookies            the selected route's resolved {@code cookies} block
     * @param notModifiedEnabled whether the route honours conditional requests; decides whether the
     *                           {@link #CONDITIONAL_HEADERS} cross on a {@link #NOT_MODIFIED_METHODS}
     *                           request
     * @return the forwarded headers and query parameters that cross to the upstream
     */
    public Result process(PipelineRequest request, ForwardConfig forwardConfig, CookiesConfig cookies,
            boolean notModifiedEnabled) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(forwardConfig, "forwardConfig");
        Objects.requireNonNull(cookies, "cookies");

        Set<String> denied = separatorFoldedDenyList(forwardConfig.headersDeny());
        boolean validatorsCross = notModifiedEnabled || !NOT_MODIFIED_METHODS.contains(request.method());
        Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        copyHeadersByMode(request, forwardConfig, denied, headers);
        applyRequestStrip(forwardConfig, headers);
        if (!validatorsCross) {
            withholdConditionalHeaders(headers);
        }
        applyCookiePolicy(request, cookies, headers);
        applyProtocolHeaders(request, denied, validatorsCross, headers);
        removeConnectionNominated(request, headers);
        removeOtherSpellings(forwardConfig.setHeaders().keySet(), headers);
        headers.putAll(forwardConfig.setHeaders());
        applyRegeneratedForwarding(request, headers);
        applyMediatedBearer(request, headers);

        return new Result(Map.copyOf(headers), copyQueryByMode(request, forwardConfig));
    }

    /**
     * Applies the stage-4 mediated bearer, when one was recorded, as the outbound
     * {@code Authorization} header, last, so it deterministically wins over any inbound
     * {@code Authorization} an allowlist happened to forward. Stage 4 records the session's access
     * token on a {@code require: session} route and on the session branch of a
     * {@code session_fallback} route only when the effective {@code token_relay} is {@code true}, and
     * the validated client token on the bearer branch of a {@code session_fallback} route independent
     * of {@code token_relay}. A pure-proxy route, a plain {@code require: bearer} route and a session
     * path with {@code token_relay: false} resolve no mediated bearer, so this is a no-op there.
     */
    private static void applyMediatedBearer(PipelineRequest request, Map<String, String> headers) {
        request.mediatedBearer().ifPresent(token -> headers.put("Authorization", "Bearer " + token));
    }

    /**
     * Copies the client request headers according to the route's header forward mode: a declared
     * {@code headers_allow} selects the positive-list, otherwise the copy iterates the inbound
     * headers and withholds the {@code headers_deny} names (an absent deny list denying nothing —
     * the forward-all baseline).
     * <p>
     * The {@link #RESOLVER_INPUT_HEADERS} skip is applied on every mode, positive-list included, and
     * on the {@linkplain #isResolverInputName separator-folded} name: neither a regenerated header nor
     * an {@code X-Proxy*} input of the resolver may ever be copied from the client under any spelling,
     * so neither forward-all, a {@code headers_allow} naming one, nor an {@code X-Forwarded_For} is a
     * way to smuggle one in. {@code Cookie} is skipped on every mode as
     * well: {@link #applyCookiePolicy} rebuilds it from the route's {@code cookies} block, so a mode
     * copy of the client's header would bypass that block.
     */
    private void copyHeadersByMode(PipelineRequest request, ForwardConfig forwardConfig,
            Set<String> denied, Map<String, String> headers) {
        List<String> allow = forwardConfig.headersAllow();
        if (allow != null) {
            copyPositiveListHeaders(request, allow, headers);
            return;
        }
        copyInboundHeadersExcept(request, denied, headers);
    }

    private void copyPositiveListHeaders(PipelineRequest request, List<String> allow,
            Map<String, String> headers) {
        for (String name : allow) {
            if (isSkippedByModeCopy(name)) {
                continue;
            }
            forwardedValue(name, request.headerValues(name)).ifPresent(value -> headers.put(name, value));
        }
    }

    /**
     * The one field line a repeated client header crosses as: every line the client sent, in order,
     * joined by {@code ", "} — the combination RFC 9110 section 5.3 defines as equivalent to the
     * separate lines. A header sent once crosses as it is.
     *
     * <p>
     * A header the gateway judges one line of is the exception: it crosses as that first line alone
     * ({@link JudgedHeaders#crossing}).
     *
     * @param name   the header's name
     * @param values every line of that client header, in arrival order
     * @return the value to forward, empty when the client sent no line of that header
     */
    private Optional<String> forwardedValue(String name, List<String> values) {
        if (values.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(String.join(FIELD_LINE_SEPARATOR, judgedHeaders.crossing(name, values)));
    }

    /**
     * Removes the client's copy of every header its {@code Connection} field nominates: such a field
     * is addressed to the hop the gateway terminates (RFC 9110 section 7.6.1). Every line of
     * {@code Connection} is read, each split on commas; a token is compared with the copied names
     * case-insensitively.
     * <p>
     * A re-admittable member of the never-forward set is left alone: it is in the copy only because the
     * route's positive-list re-admitted it, as a header a trusted component in front of the gateway sets, and
     * a client must not be able to delete that component's statement by naming it.
     * <p>
     * This is the rule of the stage for every caller. At the edge the framing gate runs first and
     * refuses, with {@code 400}, a request whose {@code Connection} field names {@code Authorization},
     * {@code Forwarded} or one of the four {@code X-Forwarded-For/-Host/-Proto/-Port} headers
     * ({@code FramingGate}), so a nomination of those never reaches this method there; a nomination of
     * any other re-admitted name does.
     * <p>
     * Runs after everything copied from the client — the mode copy, the rebuilt {@code Cookie}, the
     * protocol set — and before everything the gateway adds, so no nomination reaches
     * {@code set_headers}, a regenerated forwarding header or the mediated bearer.
     */
    private static void removeConnectionNominated(PipelineRequest request, Map<String, String> headers) {
        for (String line : request.headerValues(CONNECTION)) {
            for (String token : line.split(",")) {
                String nominated = token.strip();
                if (!nominated.isEmpty() && !ConnectionHeaders.isRequestReadmittable(nominated)) {
                    headers.remove(nominated);
                }
            }
        }
    }

    /**
     * Removes the client headers an upstream that reads {@code _} and {@code -} as one character
     * would take for a header the gateway answers for: another spelling of a judged header, which the
     * gateway did not judge, and another spelling of a {@code set_headers} name, whose value is the
     * operator's. The name itself stays: a judged header crosses as its judged line, and a
     * {@code set_headers} value overwrites the client's.
     *
     * @param setHeaderNames the names the route's {@code set_headers} declares
     * @param headers        everything copied from the client, before {@code set_headers} is merged
     */
    private void removeOtherSpellings(Set<String> setHeaderNames, Map<String, String> headers) {
        headers.keySet().removeIf(name -> judgedHeaders.isOtherSpelling(name)
                || HeaderNameFold.isOtherSpellingOfAny(setHeaderNames, name));
    }

    /**
     * The negative-list and forward-all copy — one implementation, because forward-all is exactly a
     * negative-list denying nothing. Each inbound name is tested
     * {@linkplain ConnectionHeaders#separatorFolded separator-folded} against the already-folded
     * {@code denied} set, so membership is the case-insensitive comparison RFC 9110 field names
     * require <em>and</em> closes the {@code -}/{@code _} spellings a CGI-folding backend merges.
     */
    private void copyInboundHeadersExcept(PipelineRequest request, Set<String> denied,
            Map<String, String> headers) {
        for (Map.Entry<String, List<String>> entry : request.headers().entrySet()) {
            String name = entry.getKey();
            List<String> values = entry.getValue();
            if (values.isEmpty() || isSkippedByModeCopy(name) || isDenied(name, denied)) {
                continue;
            }
            forwardedValue(name, values).ifPresent(value -> headers.put(name, value));
        }
    }

    /**
     * Whether the mode copy skips {@code name} whatever the route's header mode, positive-list
     * included: a {@linkplain #isResolverInputName resolver input} — a regenerated forwarding name or
     * an {@code X-Proxy*} input — under any spelling, or the {@code Cookie} header the cookie policy
     * rebuilds.
     */
    private static boolean isSkippedByModeCopy(String name) {
        return isResolverInputName(name) || COOKIE.equalsIgnoreCase(name);
    }

    /**
     * Rebuilds the outbound {@code Cookie} header from the pairs the route's {@code cookies} block
     * admits — see {@link #admittedCookiePairs} — joined by {@code "; "} in their inbound order. When
     * no pair is admitted the header is omitted rather than sent empty.
     */
    private void applyCookiePolicy(PipelineRequest request, CookiesConfig cookies, Map<String, String> headers) {
        List<String> admitted = admittedCookiePairs(request, cookies);
        if (!admitted.isEmpty()) {
            headers.put(COOKIE, String.join(COOKIE_PAIR_SEPARATOR, admitted));
        }
    }

    /**
     * The cookie pairs of the request that cross to the upstream under {@code policy}, in their
     * inbound order — the one reading of the request {@code Cookie} header.
     * <p>
     * Stage 5 rebuilds the outbound header from exactly this list, and the same-origin guard asks it
     * whether a request carries a forwardable cookie at all; because both read the header here, the
     * guard and the rebuild can never disagree about what the upstream receives.
     * <ol>
     *   <li><strong>The first {@code Cookie} value is read.</strong> RFC 6265 §5.4 has a user agent
     *       send one {@code Cookie} header; on HTTP/1.1 a repeated {@code Cookie} is read by its first
     *       value — unlike a copied header, whose lines cross joined, because {@code Cookie} pairs are
     *       separated by {@code ;} and a comma-join would not be a cookie string. An HTTP/2 request whose
     *       cookies arrive as separate fields reaches this method already joined into that one
     *       value by the transport.</li>
     *   <li><strong>The value is split into pairs on {@code ;}.</strong> Spaces and horizontal tabs
     *       around each pair are removed; an empty pair is discarded. A pair's name is the text before
     *       its first {@code =}, trimmed the same way; a pair without {@code =} is a nameless crumb.</li>
     *   <li><strong>The gateway's own cookies are dropped under every mode</strong>, read by
     *       {@link GatewayCookies#matchesPair} — so a nameless crumb whose value names a gateway cookie
     *       is dropped too.</li>
     *   <li><strong>The policy decides the rest.</strong> {@code none} admits nothing; a list admits
     *       the pairs whose exact, case-sensitive name it lists — a nameless crumb is never listed;
     *       {@code all} admits every remaining pair.</li>
     * </ol>
     * Duplicates are kept: two pairs of one name both cross, in the order they arrived. Each kept
     * pair crosses as its trimmed inbound text, unchanged.
     *
     * @param request the in-flight request context
     * @param policy  the selected route's resolved {@code cookies} block
     * @return the admitted pairs in inbound order; empty when the request carries no {@code Cookie}
     *         header, or when nothing in it would be forwarded
     */
    public List<String> admittedCookiePairs(PipelineRequest request, CookiesConfig policy) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(policy, "policy");
        if (!policy.forwardsAny()) {
            return List.of();
        }
        Optional<String> header = request.firstHeader(COOKIE);
        if (header.isEmpty()) {
            return List.of();
        }
        CookieAllow allow = policy.allow();
        List<String> admitted = new ArrayList<>();
        for (String crumb : header.get().split(";", -1)) {
            String pair = GatewayCookies.trimBlanks(crumb);
            if (!pair.isEmpty() && admitsPair(pair, allow)) {
                admitted.add(pair);
            }
        }
        return List.copyOf(admitted);
    }

    /**
     * Whether one trimmed, non-empty cookie pair crosses under {@code allow} — steps 3 and 4 of
     * {@link #admittedCookiePairs}. A pair's name is the text before its first {@code =}, trimmed; a
     * pair without {@code =} is a nameless crumb. A gateway cookie never crosses, a nameless crumb
     * crosses only under {@code all}, and any other pair crosses when the mode admits its name.
     *
     * @param pair  the trimmed, non-empty pair
     * @param allow the route's {@code cookies.allow} mode
     * @return {@code true} when the pair is forwarded
     */
    private boolean admitsPair(String pair, CookieAllow allow) {
        int separator = pair.indexOf('=');
        String name = separator < 0 ? "" : GatewayCookies.trimBlanks(pair.substring(0, separator));
        String value = separator < 0 ? pair : GatewayCookies.trimBlanks(pair.substring(separator + 1));
        if (gatewayCookies.matchesPair(name, value)) {
            return false;
        }
        return name.isEmpty() ? allow instanceof CookieAllow.All : allow.admits(name);
    }

    /**
     * Withholds the gateway-owned {@link ConnectionHeaders#REQUEST_STRIP} names from the copied
     * client headers. Applied on <em>every</em> mode, after the mode copy, and for every peer:
     * no forward mode re-admits a member, with the two carve-outs below.
     * <p>
     * The strip runs before {@code set_headers} is merged, so an operator's explicit static header
     * is never removed by it: this gate governs <em>client input</em>, and operator configuration is
     * not client input.
     * <p>
     * Two behaviours ride on top of membership, which is why they are decided here rather than in
     * the set literal:
     * <ul>
     *   <li><strong>A {@link ConnectionHeaders#REQUEST_READMITTABLE} member crosses only when the
     *       route's positive-list names it</strong> — {@code Authorization}, the provenance and
     *       URL-override class and the identity and method-override class alike, compared
     *       {@linkplain ConnectionHeaders#separatorFolded separator-folded}. Only the named member is
     *       re-admitted; every other withheld name stays withheld on the same route. Under a
     *       negative-list or forward-all the route declares no {@code headers_allow}, so nothing is
     *       re-admitted there — a permissive baseline must leak neither an inbound credential nor a
     *       client's provenance claim. A re-admitted {@code Authorization} is still overwritten by
     *       {@link #applyMediatedBearer}, which runs last.</li>
     *   <li><strong>{@code te} crosses only when its value is exactly the {@code trailers} token.</strong>
     *       RFC 9110 admits that one value; any other ({@code gzip}, or {@code trailers} alongside
     *       another transfer coding) is a transfer-coding negotiation for the hop the gateway
     *       terminates and is withheld.</li>
     * </ul>
     */
    private static void applyRequestStrip(ForwardConfig forwardConfig, Map<String, String> headers) {
        Set<String> readmitted = readmittedNames(forwardConfig.headersAllow());
        headers.entrySet().removeIf(entry -> isWithheldFromUpstream(entry.getKey(), entry.getValue(),
                readmitted));
    }

    /**
     * Whether a copied client header is withheld from the upstream.
     *
     * @param name       the copied header name
     * @param value      the copied header value
     * @param readmitted the {@linkplain #readmittedNames separator-folded re-admitted names} of the
     *                   route's positive-list; empty under forward-all and a negative-list
     */
    private static boolean isWithheldFromUpstream(String name, String value, Set<String> readmitted) {
        if (!ConnectionHeaders.isRequestStripped(name)) {
            return false;
        }
        if (readmitted.contains(ConnectionHeaders.separatorFolded(name))) {
            return false;
        }
        if (TE.equalsIgnoreCase(name)) {
            return !TRAILERS.equalsIgnoreCase(value.strip());
        }
        return true;
    }

    /**
     * Withholds the {@link #CONDITIONAL_HEADERS} validators from the copied client headers of a
     * {@link #NOT_MODIFIED_METHODS} request on a route that does not enable {@code not_modified}.
     * Applied on <em>every</em> mode, after the mode copy
     * and the never-forward strip: forward-all copies them, a negative-list that does not name them
     * copies them, and a positive-list that names them in {@code headers_allow} copies them — none of
     * those copies survives this step.
     * <p>
     * Membership is tested on the {@linkplain ConnectionHeaders#separatorFolded separator-folded}
     * name, so every case <em>and</em> every {@code -}/{@code _} spelling the client used is withheld:
     * a CGI-folding backend resolves {@code If_None_Match} to the same {@code HTTP_IF_NONE_MATCH} as
     * the canonical name, and a spelling that crossed would carry the very precondition this gate
     * withholds. It runs before {@code set_headers} is merged, so an operator's static validator is
     * untouched: this gate governs <em>client input</em>, exactly like {@link #applyRequestStrip}.
     */
    private static void withholdConditionalHeaders(Map<String, String> headers) {
        headers.keySet().removeIf(
                name -> FOLDED_CONDITIONAL_HEADERS.contains(ConnectionHeaders.separatorFolded(name)));
    }

    /**
     * The {@link ConnectionHeaders#REQUEST_READMITTABLE} members the route's positive-list names, in
     * their {@linkplain ConnectionHeaders#separatorFolded separator-folded} spelling. A {@code null}
     * list means the route declares no positive-list at all (negative-list or forward-all), where
     * the re-admission never applies, so the result is empty; an entry that is not a re-admittable
     * member re-admits nothing.
     */
    private static Set<String> readmittedNames(@Nullable List<String> headersAllow) {
        if (headersAllow == null) {
            return Set.of();
        }
        Set<String> readmitted = new LinkedHashSet<>();
        for (String name : headersAllow) {
            if (ConnectionHeaders.isRequestReadmittable(name)) {
                readmitted.add(ConnectionHeaders.separatorFolded(name));
            }
        }
        return readmitted;
    }

    /**
     * The declared {@code headers_deny} names in their
     * {@linkplain ConnectionHeaders#separatorFolded separator-folded} spelling, or the empty set when
     * the list is absent — the forward-all baseline, which denies nothing. Folding the entries as
     * well as the inbound names makes the comparison symmetric: {@code X_Debug} in the list withholds
     * {@code X-Debug} exactly as {@code X-Debug} in the list withholds {@code X_Debug}.
     * <p>
     * Computed once per request and shared by every consumer of the deny list in {@link #process} —
     * the mode copy and the protocol set — so the two always judge a name against the same set.
     */
    private static Set<String> separatorFoldedDenyList(@Nullable List<String> names) {
        if (names == null || names.isEmpty()) {
            return Set.of();
        }
        Set<String> folded = new LinkedHashSet<>();
        for (String name : names) {
            folded.add(ConnectionHeaders.separatorFolded(name));
        }
        return folded;
    }

    /**
     * Whether {@code name} is a spelling of a {@code headers_deny} entry.
     *
     * @param name   the header name as the client or the protocol set spells it
     * @param denied the {@linkplain #separatorFoldedDenyList separator-folded} deny set
     */
    private static boolean isDenied(String name, Set<String> denied) {
        return !denied.isEmpty() && denied.contains(ConnectionHeaders.separatorFolded(name));
    }

    /**
     * Admits the {@link #PROTOCOL_HEADERS} the client actually sent, so a route never has to
     * enumerate HTTP mechanics to work. The unconditional tier always applies; the
     * {@link #CONDITIONAL_HEADERS} tier applies when {@code validatorsCross} — the route enables
     * {@code not_modified}, or the method is not one of the {@link #NOT_MODIFIED_METHODS}.
     * <p>
     * <strong>A negative-list entry beats the set.</strong> The set is applied only to names the mode
     * copy did not already refuse — compared separator-folded, the same test the mode copy applies —
     * so a route that denies {@code Content-Type} by name gets it withheld rather than re-admitted
     * here. A <em>positive</em>-list is deliberately not consulted:
     * crossing without being named is the whole point of the set, and a route that wants one of these
     * withheld says so with a deny entry.
     * <p>
     * The names are read from the request rather than from the already-copied map because a
     * positive-list route never copied them in the first place. That bypasses
     * {@link #applyRequestStrip}, which is safe only because the two sets are disjoint — see
     * {@link #PROTOCOL_HEADERS}.
     */
    private void applyProtocolHeaders(PipelineRequest request, Set<String> denied,
            boolean validatorsCross, Map<String, String> headers) {
        admitProtocolTier(request, denied, UNCONDITIONAL_PROTOCOL_HEADERS, headers);
        if (validatorsCross) {
            admitProtocolTier(request, denied, CONDITIONAL_HEADERS, headers);
        }
    }

    private void admitProtocolTier(PipelineRequest request, Set<String> denied, List<String> tier,
            Map<String, String> headers) {
        for (String name : tier) {
            if (isDenied(name, denied)) {
                continue;
            }
            forwardedValue(name, request.headerValues(name)).ifPresent(value -> headers.put(name, value));
        }
    }

    /**
     * Feeds the forwarded-header family through the resolver and merges the regenerated result.
     * <p>
     * The accessor hands the resolver <strong>every</strong> instance of a repeated header, not just
     * the first: a proxy appends to the chain by adding another {@code X-Forwarded-For} header just
     * as legitimately as by extending the comma-separated value, so a single-valued view would hide
     * the appended hops and let the resolver walk a truncated chain.
     * <p>
     * An untrusted TCP peer sees the empty list for every {@linkplain #RESOLVER_INPUT_HEADERS resolver
     * input} — the regenerated names and the {@code X-ProxyScheme}, {@code X-ProxyHost},
     * {@code X-ProxyPort} and {@code X-ProxyContextPath} inputs alike, under any spelling — the
     * absent-header signal, so a client that reaches the gateway directly cannot seed the chain it is
     * about to be attributed by, nor the scheme, host, port or prefix the resolver derives.
     * <p>
     * The trust decision is {@link TcpPeerGate}'s alone: the resolver is handed the masked lookup
     * through {@code resolve(lookup)} and never the peer address, so it applies no trusted-proxy
     * judgement of its own.
     */
    private void applyRegeneratedForwarding(PipelineRequest request, Map<String, String> headers) {
        boolean peerTrusted = peerGate.isTrustedPeer(request.peerAddress());
        Function<String, List<String>> lookup = name -> {
            if (!peerTrusted && isResolverInputName(name)) {
                return List.of();
            }
            return request.headerValues(name);
        };
        ResolvedForwarding resolved = resolver.resolve(lookup);
        headers.putAll(resolved.toXForwardedHeaders());
        if (emitForwarded) {
            resolved.toForwardedHeader().ifPresent(value -> headers.put(FORWARDED_HEADER, value));
        }
    }

    /**
     * Copies the client query parameters according to the route's query forward mode: a declared
     * {@code query_allow} selects the positive-list, otherwise every inbound parameter crosses
     * except the {@code query_deny} names (an absent deny list denying nothing — the forward-all
     * baseline).
     * <p>
     * <strong>Match on the decoded name, forward the raw pair.</strong> The request carries its
     * query in the raw, still-percent-encoded wire form (ADR-0047), and that raw pair is what crosses
     * — unchanged, so the upstream receives exactly what the security filter validated. The
     * {@code query_allow} / {@code query_deny} entries, however, are compared with the
     * <em>percent-decoded</em> name ({@code +} read as a space, form semantics). Matching the raw
     * spelling would be fail-open: the upstream decodes {@code %74oken} to {@code token}, so a deny
     * of {@code token} that compared raw names would let {@code %74oken=x} through. A name that is
     * not a well-formed UTF-8 percent-encoding has no decoded name to compare; it is withheld under
     * both lists (it can be neither admitted by a positive-list nor proven absent from a negative
     * one) and crosses only under forward-all.
     * <p>
     * <strong>Pair by pair, never grouped.</strong> The inbound query is an ordered sequence of raw
     * pairs, and the filter walks it pair by pair, keeping each surviving pair where it stood. It never
     * groups by name, so interleaved repeated names ({@code a=1&b=2&a=3}) cross in exactly the order
     * the security filter validated them.
     * <p>
     * Parameter-name matching is <strong>case-sensitive</strong> on both modes, unlike the header
     * copy. Query-parameter names are case-sensitive in HTTP and the positive-list has always
     * matched them exactly; making only the deny side case-insensitive would let a route's two
     * lists disagree about what a name is.
     */
    private static List<QueryParameter> copyQueryByMode(PipelineRequest request, ForwardConfig forwardConfig) {
        List<String> allow = forwardConfig.queryAllow();
        List<String> deny = forwardConfig.queryDeny();
        Set<String> allowed = allow == null ? null : Set.copyOf(allow);
        Set<String> denied = deny == null ? Set.of() : Set.copyOf(deny);
        List<QueryParameter> query = new ArrayList<>();
        for (QueryParameter parameter : request.queryParameters()) {
            if (crosses(parameter.name(), allowed, denied)) {
                query.add(parameter);
            }
        }
        return query;
    }

    /**
     * Whether a raw query-parameter name crosses under the route's query forward mode, compared on
     * its percent-decoded form.
     *
     * @param rawName the raw, still-encoded parameter name
     * @param allowed the positive-list, or {@code null} when the route declares none
     * @param denied  the negative-list, empty under forward-all
     */
    private static boolean crosses(String rawName, @Nullable Set<String> allowed, Set<String> denied) {
        if (allowed == null && denied.isEmpty()) {
            return true;
        }
        Optional<String> decoded = decodeQueryName(rawName);
        if (decoded.isEmpty()) {
            return false;
        }
        return allowed != null ? allowed.contains(decoded.get()) : !denied.contains(decoded.get());
    }

    /**
     * Percent-decodes a raw query-parameter name with form semantics ({@code +} is a space) and a
     * strict UTF-8 decode: a truncated escape, an escape that is not two ASCII hex digits, or a byte
     * sequence that is not valid UTF-8, yields no decoded name rather than a replacement-character
     * approximation.
     *
     * @param rawName the raw, still-encoded parameter name
     * @return the decoded name, or empty when {@code rawName} is not a well-formed encoding
     */
    private static Optional<String> decodeQueryName(String rawName) {
        return percentDecodeFormBytes(rawName).flatMap(ForwardPolicyStage::decodeStrictUtf8);
    }

    /**
     * The byte sequence a raw query-parameter name encodes, with form semantics ({@code +} is a
     * space).
     *
     * @param rawName the raw, still-encoded parameter name
     * @return the encoded bytes, or empty when {@code rawName} carries a truncated escape, an escape
     *         that is not two ASCII hex digits, or a raw non-ASCII character
     */
    private static Optional<ByteBuffer> percentDecodeFormBytes(String rawName) {
        byte[] bytes = new byte[rawName.length()];
        int length = 0;
        int index = 0;
        while (index < rawName.length()) {
            char character = rawName.charAt(index);
            if (character == '%') {
                int escaped = escapedByte(rawName, index);
                if (escaped < 0) {
                    return Optional.empty();
                }
                bytes[length++] = (byte) escaped;
                index += 3;
            } else if (character < 0x80) {
                // Form semantics: '+' is a space; every other ASCII character stands for itself.
                bytes[length++] = character == '+' ? (byte) ' ' : (byte) character;
                index++;
            } else {
                // A raw non-ASCII character is not a wire-form query byte; there is no decoding to trust.
                return Optional.empty();
            }
        }
        return Optional.of(ByteBuffer.wrap(bytes, 0, length));
    }

    /**
     * The byte value of the percent-escape starting at {@code percentIndex}.
     * <p>
     * Only the ASCII hex digits {@code 0-9}, {@code A-F} and {@code a-f} form an escape — see
     * {@link #asciiHexDigit(char)}. An escape spelled with any other digit ({@code %} followed by the
     * full-width U+FF17 U+FF14, for example) yields no byte, so the name carrying it has no decoded
     * form and is withheld under both lists.
     *
     * @param rawName      the raw, still-encoded parameter name
     * @param percentIndex the index of the {@code %}
     * @return the escaped byte as {@code 0..255}, or {@code -1} when the escape is truncated or not
     *         two ASCII hex digits
     */
    private static int escapedByte(String rawName, int percentIndex) {
        if (percentIndex + 2 >= rawName.length()) {
            return -1;
        }
        int high = asciiHexDigit(rawName.charAt(percentIndex + 1));
        int low = asciiHexDigit(rawName.charAt(percentIndex + 2));
        return high < 0 || low < 0 ? -1 : (high << 4) | low;
    }

    /**
     * The value of one ASCII hex digit.
     * <p>
     * Deliberately not {@link Character#digit(char, int)}: that method also admits the non-ASCII
     * Unicode digits (the full-width digits U+FF10 to U+FF19 and the other {@code Nd} digits, plus the
     * full-width Latin letters). With it, {@code %} followed by the full-width U+FF17 U+FF14 and then
     * {@code oken} would decode here to {@code token} and be admitted by {@code query_allow: [token]},
     * although that escape is no escape at all under RFC 3986 — the list would judge a name the raw
     * pair does not spell (CWE-20). RFC 3986 defines {@code HEXDIG} as ASCII only.
     *
     * @param character the candidate digit
     * @return {@code 0..15} for {@code 0-9}, {@code A-F} or {@code a-f}; {@code -1} for every other
     *         character
     */
    private static int asciiHexDigit(char character) {
        if (character >= '0' && character <= '9') {
            return character - '0';
        }
        if (character >= 'A' && character <= 'F') {
            return character - 'A' + 10;
        }
        if (character >= 'a' && character <= 'f') {
            return character - 'a' + 10;
        }
        return -1;
    }

    /**
     * Decodes bytes as strict UTF-8: a malformed or unmappable sequence yields no string rather than a
     * replacement-character approximation.
     *
     * @param bytes the bytes to decode
     * @return the decoded string, or empty when {@code bytes} is not valid UTF-8
     */
    private static Optional<String> decodeStrictUtf8(ByteBuffer bytes) {
        try {
            return Optional.of(StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(bytes)
                    .toString());
        } catch (CharacterCodingException _) {
            return Optional.empty();
        }
    }

    /**
     * The computed upstream request projection: the mode-filtered, regenerated headers and the
     * mode-filtered query parameters that cross to the upstream.
     *
     * @param headers the outbound header set, merged in the stage's pinned order (mode-filtered
     *                client headers, the policy-rebuilt {@code Cookie}, the gateway-understood
     *                protocol set, {@code set_headers}, the regenerated forwarding headers, and the
     *                mediated bearer)
     * @param query   the outbound query pairs (mode-filtered client pairs only) in their raw,
     *                still-encoded wire form, as an ordered sequence in inbound wire order —
     *                interleaved repeated names included; a {@code null} value is a bare pair
     */
    public record Result(Map<String, String> headers, List<QueryParameter> query) {

        /**
         * Canonical constructor defensively copying the collections; the query keeps its inbound
         * pair order.
         */
        public Result {
            headers = Map.copyOf(headers);
            query = List.copyOf(query);
        }
    }
}
