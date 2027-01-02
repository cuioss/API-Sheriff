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
package de.cuioss.sheriff.gateway.http;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;


import lombok.experimental.UtilityClass;

/**
 * The gateway-owned connection-header policy for <strong>both</strong> directions — the header
 * names the gateway never relays, enumerated once per direction.
 * <p>
 * {@link #RESPONSE_STRIP} is the response-direction set: names an upstream or backing source may
 * propose but the gateway must never place on the client's connection. {@link #REQUEST_STRIP} is
 * the request-direction set: names a client may send but the gateway never forwards upstream. The
 * request-direction set is what makes the permissive forward-all baseline safe — without it a
 * forward-all route would relay the client's own {@code Authorization} and its spoofable provenance
 * claims to every upstream. The gateway is the only provenance authority an upstream hears, for
 * every peer: a provenance name a trusted proxy sends is withheld exactly as one a direct client
 * sends, and what reaches the upstream about the connection is what the gateway regenerates. The
 * request-direction set has a named re-admittable subset, {@link #REQUEST_READMITTABLE}, whose
 * members a route passes on only by naming them in a positive-list.
 * <p>
 * The {@code Cookie} header is not a request-direction member: it is neither copied by any forward
 * mode nor withheld wholesale, but rebuilt per route — the gateway's own cookies
 * ({@link GatewayCookies}) are withheld under every mode, and the browser's other cookies cross only
 * as far as the route's {@code cookies} policy admits them.
 * <p>
 * <strong>Every path that answers a client reads the response set.</strong> The gateway has two:
 * the proxy data plane's streamed relay ({@code edge.relay.ResponseStage}) and the asset terminal
 * action's buffered envelope ({@code asset.AssetResponseEnvelope}). They apply the policy
 * differently — the proxy path re-establishes framing afterwards because it streams a body it
 * does not hold, the asset path lets the framework compute the length of the buffer it writes —
 * but the <em>set</em> is one rule about one protocol, so it is declared once. Two copies of it
 * is not a style objection: issue #172 was exactly a header the proxy path stripped and the asset
 * path did not, and a mirrored list would have let the next such name diverge just as quietly.
 * <p>
 * <strong>The two sets are independent enumerations, not one derived from the other.</strong>
 * {@code REQUEST_STRIP} does currently contain every {@code RESPONSE_STRIP} name, but that is an
 * <em>observation</em> about the two lists as they stand — not a derivation and not an invariant.
 * A name added to one direction does not join the other: the directions answer different
 * questions, so each list is maintained on its own terms and neither is computed from its sibling.
 * <p>
 * <strong>The response direction carries a second, independent gateway-owned set.</strong>
 * {@link UpstreamIdentityHeaders} names the headers that identify the upstream's server software or
 * framework ({@code Server}, {@code X-Powered-By}, …). The same response paths read it, but it is
 * deliberately <em>not</em> a {@link #RESPONSE_STRIP} member: those names are wrong on the client's
 * connection and no route may keep them, whereas an identity header is well-formed anywhere and is
 * removed only for what it discloses — which a route may opt out of with
 * {@code keep_identity_headers: true}.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@UtilityClass
public class ConnectionHeaders {

    private static final String AUTHORIZATION = "authorization";

    private static final String PARAM_HEADER_NAME = "headerName";

    /**
     * The provenance and URL-override class, all lower case — the client-sendable names a backend may
     * read as the client's address, as the scheme, host or server it was reached through, or as the
     * URL to serve in place of the request line. Declared once and folded into both
     * {@link #REQUEST_STRIP} (withheld by default) and {@link #REQUEST_READMITTABLE} (re-admittable by
     * a positive-list naming the member), so the two sets cannot disagree about the class.
     */
    private static final Set<String> PROVENANCE_OVERRIDE = Set.of(
            "x-forwarded-server", "x-forwarded-ssl", "front-end-https", "x-url-scheme",
            "x-forwarded-scheme", "x-forwarded-protocol", "x-forwarded-uri", "x-forwarded-path",
            "x-original-url", "x-rewrite-url", "x-original-host", "x-host",
            "x-original-forwarded-for", "x-cluster-client-ip", "fastly-client-ip");

    /**
     * The identity and method-override class, all lower case — the client-sendable names a backend
     * may read as the authenticated user, as the client certificate a front proxy verified, or as the
     * method to run in place of the request line's:
     * <ul>
     *   <li><em>asserted identity</em> — {@code x-forwarded-user}, {@code x-forwarded-email},
     *       {@code x-forwarded-groups}, {@code x-forwarded-preferred-username},
     *       {@code x-remote-user}, {@code remote-user}, {@code x-webauth-user} and the
     *       {@code x-auth-request-*} names of an authenticating proxy;</li>
     *   <li><em>client certificate</em> — {@code x-forwarded-client-cert}, {@code x-client-cert},
     *       {@code ssl-client-cert}, {@code x-ssl-cert} and the {@code x-ssl-client-*} names;</li>
     *   <li><em>method override</em> — {@code x-http-method-override}, {@code x-http-method} and
     *       {@code x-method-override}.</li>
     * </ul>
     * A backend that trusts such a header takes an anonymous caller's value for the verdict of a
     * component in front of it, and a framework that honours a method override runs a method the
     * route's {@code allowed_methods} never admitted. Declared once and folded into both
     * {@link #REQUEST_STRIP} (withheld by default) and {@link #REQUEST_READMITTABLE} (re-admittable
     * by a positive-list naming the member — the deployment where a trusted component in front of
     * the gateway sets the header and the upstream needs it).
     * <p>
     * Like the provenance class, the enumeration is bounded by knowledge: a name not listed is an
     * ordinary client header, which a route withholds with {@code headers_deny} or by declaring a
     * positive-list.
     */
    private static final Set<String> IDENTITY_OVERRIDE = Set.of(
            "x-forwarded-user", "x-forwarded-email", "x-forwarded-groups", "x-forwarded-preferred-username",
            "x-remote-user", "remote-user", "x-webauth-user",
            "x-auth-request-user", "x-auth-request-email", "x-auth-request-groups",
            "x-auth-request-preferred-username", "x-auth-request-access-token", "x-forwarded-access-token",
            "x-authenticated-user", "x-authenticated-userid", "x-user",
            "remote-groups", "remote-name", "remote-email", "x-remote-group",
            "x-webauth-groups", "x-webauth-email", "x-webauth-role",
            "x-forwarded-client-cert", "x-client-cert", "ssl-client-cert", "x-ssl-cert",
            "x-ssl-client-cert", "x-ssl-client-verify", "x-ssl-client-dn", "x-ssl-client-s-dn",
            "x-ssl-client-i-dn", "x-client-dn",
            "client-cert", "client-cert-chain", "x-forwarded-tls-client-cert", "x-forwarded-tls-client-cert-info",
            "ssl-client-verify", "ssl-client-subject-dn", "ssl-client-issuer-dn", "ssl-client-s-dn",
            "ssl-client-i-dn",
            "x-http-method-override", "x-http-method", "x-method-override", "x-original-method");
    /**
     * The connection-specific and framing response headers, all lower case.
     * <p>
     * The membership has two independent sources, and it matters which name comes from which:
     * <ul>
     *   <li><strong>RFC 9113 §8.2.2</strong> names {@code Connection}, {@code Proxy-Connection},
     *       {@code Keep-Alive}, {@code Transfer-Encoding} and {@code Upgrade} as connection-specific
     *       and declares any HTTP/2 message carrying one <em>malformed</em>. This is not advisory:
     *       the client discards the whole stream — the {@code PROTOCOL_ERROR} of issue #172, where
     *       an origin's routine {@code Connection: keep-alive} made a served asset arrive as nothing
     *       at all. {@code TE} is admitted by the RFC only with the value {@code trailers}; the
     *       gateway does not relay it in the response direction at all.</li>
     *   <li><strong>RFC 7230 §6.1</strong> adds the remaining hop-by-hop names ({@code Trailer},
     *       {@code Proxy-Authenticate}, {@code Proxy-Authorization}), which describe the hop the
     *       gateway terminates rather than the message it forwards.</li>
     *   <li><strong>{@code Content-Length}</strong> is framing, not hop-by-hop, and is stripped for
     *       a protocol-independent reason: it is a claim about the <em>source's</em> body, and
     *       neither relay writes that body verbatim in every case. Each path re-establishes the
     *       framing it can actually honour.</li>
     * </ul>
     */
    public static final Set<String> RESPONSE_STRIP = Set.of(
            "connection", "proxy-connection", "keep-alive", "proxy-authenticate",
            "proxy-authorization", "te", "trailer", "transfer-encoding", "upgrade",
            "content-length");

    /**
     * The request-direction never-forward set, all lower case — the header names a client may send
     * that the gateway never relays upstream, whatever forward mode the route resolves.
     * <p>
     * Membership answers one of six questions, and it matters which applies to which name:
     * <ul>
     *   <li><strong>Credentials the gateway terminates or mediates.</strong> {@code authorization}
     *       (superseded by the mediated bearer). {@code cookie} is deliberately absent: the gateway's
     *       own cookies — the BFF's sealed session cookie among them — are withheld by
     *       {@link GatewayCookies} under every forward mode, and the browser's other cookies by the
     *       route's {@code cookies} policy, both applied where stage 5 rebuilds the header.</li>
     *   <li><strong>Hop-by-hop and connection-specific names</strong> describing the hop the gateway
     *       terminates rather than the message it forwards: {@code connection}, {@code keep-alive},
     *       {@code proxy-connection}, {@code te}, {@code trailer}, {@code transfer-encoding},
     *       {@code upgrade}, {@code proxy-authenticate}, {@code proxy-authorization}, and
     *       {@code http2-settings} — the settings payload of the cleartext {@code h2c} upgrade
     *       (RFC 7540 §3.2.1), which RFC 9113 §3.2 binds to the single connection the
     *       {@code Upgrade} names; the gateway never relays that upgrade, so a client-sent copy is
     *       a connection-specific claim with no meaning to the upstream.</li>
     *   <li><strong>Framing the gateway re-establishes:</strong> {@code content-length} is a claim
     *       about the client's body, and the dispatch path frames what it actually sends.</li>
     *   <li><strong>Names the gateway itself owns or regenerates:</strong> {@code host} (the
     *       upstream authority is the gateway's to set), {@code origin} and {@code referer}
     *       (inbound provenance signals the gateway consumes for CORS/CSRF rather than relays), and
     *       {@code date} (the message the upstream receives is the gateway's, not the client's).</li>
     *   <li><strong>Spoofable provenance claims the gateway alone is entitled to make</strong> — the
     *       underscore spellings of the regenerated forwarding names ({@code x_forwarded_for},
     *       {@code x_forwarded_host}, {@code x_forwarded_proto}, {@code x_forwarded_port},
     *       {@code x_forwarded_prefix}), the vendor client-IP aliases ({@code x-real-ip},
     *       {@code x-client-ip}, {@code true-client-ip}, {@code cf-connecting-ip}), and the
     *       provenance and URL-override class: {@code x-forwarded-server}, {@code x-forwarded-ssl},
     *       {@code front-end-https}, {@code x-url-scheme}, {@code x-forwarded-scheme},
     *       {@code x-forwarded-protocol}, {@code x-forwarded-uri}, {@code x-forwarded-path},
     *       {@code x-original-url}, {@code x-rewrite-url}, {@code x-original-host}, {@code x-host},
     *       {@code x-original-forwarded-for}, {@code x-cluster-client-ip} and
     *       {@code fastly-client-ip} — names a backend may read as the client's address, as the
     *       scheme, host or server it was reached through, or as the URL it should serve in place of
     *       the request line. See the placement note below for why these live here rather than beside
     *       the canonical names.</li>
     *   <li><strong>Identity and method claims a component in front of the upstream is trusted to
     *       make</strong> — the {@linkplain #IDENTITY_OVERRIDE identity and method-override class}:
     *       the asserted-identity names ({@code x-forwarded-user}, {@code x-remote-user}, …), the
     *       client-certificate names ({@code x-forwarded-client-cert}, {@code x-ssl-client-cert}, …)
     *       and the method-override names ({@code x-http-method-override}, …). The gateway makes none
     *       of these claims itself, so a client-sent copy is the only one an upstream would see.</li>
     * </ul>
     * <p>
     * <strong>Why the provenance variants are here and not in the forwarding set.</strong> The
     * resolver-input set in {@code forward.ForwardPolicyStage} enumerates the names the forwarded-header
     * resolver <em>reads</em>: it is read both as a client-copy skip and as the mask that hides those
     * inputs from the resolver when the immediate peer is untrusted. The resolver reads
     * {@code X-Forwarded-For}; it does not read {@code X_Forwarded_For}, {@code X-Real-IP} or any
     * name of the provenance and URL-override class, so filing them there would assert a resolver
     * relationship that does not exist and widen the resolver mask with names it never asks for. What
     * is true of them is the question <em>this</em> set asks: they are claims about the connection's
     * provenance that only the gateway is entitled to make, so a client-sent copy is not relayed.
     * The resolver inputs stay where they are — the resolver genuinely reads them, and duplicating
     * them here would create two lists that can disagree.
     * <p>
     * The threat is a backend that reads such a name as a statement about the connection — and, for
     * an underscore spelling, reads it <em>as though</em> it were the canonical name: a framework
     * folding {@code -} and {@code _} into one CGI-style variable resolves {@code X_Forwarded_For} to
     * the same {@code HTTP_X_FORWARDED_FOR} the real header produces. Under the old allow-list-only
     * forward model such a name was dropped incidentally, because everything unlisted was; under the
     * forward-all baseline it is an ordinary client header, so withholding it has to be stated.
     * {@code Forwarded} contributes no separate entry: it carries no hyphen to fold, so its
     * underscore spelling is the canonical name itself, already held by the resolver-input set.
     * <p>
     * <strong>The gateway is the only provenance authority, for every peer.</strong> No member is
     * relayed on the strength of who sent it: a trusted proxy's copy is withheld exactly as a direct
     * client's is. What an upstream learns about the connection is what the gateway regenerates; no
     * peer supplies it in the gateway's place, and no forward mode relays a peer's claim about the
     * client address, the scheme, the host or the URL by default. The one way a member reaches an
     * upstream is a route naming it — see {@link #REQUEST_READMITTABLE}.
     * <p>
     * <strong>The enumeration is bounded by knowledge.</strong> The provenance names listed here are
     * the ones the gateway knows a backend or framework to honour; a name not listed is an ordinary
     * client header. A newly known provenance name joins this set, and the separator folding below
     * extends to it without further work.
     * <p>
     * <strong>The literal names one spelling each; {@link #separatorFolded} closes the rest of the
     * class.</strong> A name with two separators has four {@code -}/{@code _} spellings and a
     * CGI-folding backend resolves all four to one variable, so enumerating them would mean four
     * entries per name and a fix-chain the first time one was missed. {@link #isRequestStripped}
     * folds the separator before testing membership instead, which is why {@code x_real_ip},
     * {@code x-real_ip} and {@code x_real-ip} are all withheld though only {@code x-real-ip}
     * appears below — and why a name added here later inherits that closure for free.
     * <p>
     * <strong>Three names are deliberately lifted from {@link #RESPONSE_STRIP} rather than
     * inherited</strong> — each is here on its own request-direction reasoning:
     * <ul>
     *   <li>{@code proxy-connection} — RFC 9113 §8.2.2 connection-specific <em>and</em>
     *       client-sendable, so unlike most connection-specific names it genuinely arrives inbound.</li>
     *   <li>{@code proxy-authorization} — RFC 7230 §6.1 hop-by-hop, and a credential for the hop the
     *       gateway itself terminates; forwarding it would hand the upstream a secret addressed to
     *       the gateway.</li>
     *   <li>{@code proxy-authenticate} — a response-direction header with no legitimate
     *       request-direction use at all. Withholding it costs one string and denies a header-
     *       smuggling vector; admitting it would buy nothing.</li>
     * </ul>
     * <p>
     * <strong>Two behaviours ride on top of membership.</strong> {@code te} is withheld unless its
     * value is exactly the {@code trailers} token, and the members of {@link #REQUEST_READMITTABLE}
     * ({@code authorization}, the provenance and URL-override class and the identity and
     * method-override class) cross when — and only when —
     * a route's {@code headers_allow} names them. Both are value- or mode-dependent, so they are
     * applied by the request-direction application in {@code forward.ForwardPolicyStage}, not by a
     * test of this set.
     */
    @SuppressWarnings("java:S2386") // false positive: union(...) returns Set.copyOf(...), which is unmodifiable
    public static final Set<String> REQUEST_STRIP = union(Set.of(
            AUTHORIZATION, "connection", "content-length", "date", "host",
            "http2-settings", "keep-alive", "origin", "proxy-authenticate", "proxy-authorization",
            "proxy-connection", "referer", "te", "trailer", "transfer-encoding", "upgrade",
            "x_forwarded_for", "x_forwarded_host", "x_forwarded_proto", "x_forwarded_port",
            "x_forwarded_prefix", "x-real-ip", "x-client-ip", "true-client-ip",
            "cf-connecting-ip"), PROVENANCE_OVERRIDE, IDENTITY_OVERRIDE);

    /**
     * The re-admittable subset of {@link #REQUEST_STRIP}, all lower case: {@code authorization}, the
     * provenance and URL-override class and the identity and method-override class.
     * <p>
     * A member is still withheld under every forward mode by default. It crosses only when the
     * route resolves a positive-list whose {@code headers_allow} names it — membership compared
     * {@linkplain #separatorFolded separator-folded}, the client header then looked up under the entry's
     * own spelling — and only that named member does: there is no
     * global switch, and a negative-list or forward-all route never re-admits one, so a permissive
     * baseline relays neither an inbound credential nor a client's provenance claim. Naming the
     * member is an operator's statement that this upstream needs the client's own value of it.
     * <p>
     * Every other {@link #REQUEST_STRIP} member is never re-admitted: the hop-by-hop and framing
     * names, the names the gateway owns, the underscore spellings of the regenerated forwarding names
     * and the vendor client-IP aliases ({@code x-real-ip}, {@code x-client-ip},
     * {@code true-client-ip}, {@code cf-connecting-ip}). The resolver inputs in
     * {@code forward.ForwardPolicyStage} are not members of either set and are never copied from the
     * client at all.
     */
    @SuppressWarnings("java:S2386") // false positive: union(...) returns Set.copyOf(...), which is unmodifiable
    public static final Set<String> REQUEST_READMITTABLE = union(Set.of(AUTHORIZATION), PROVENANCE_OVERRIDE,
            IDENTITY_OVERRIDE);

    /**
     * The request headers the gateway judges on every request, all lower case: the credential it validates and
     * the fetch metadata its CSRF defence reads. Only the line it read crosses to an upstream
     * ({@code forward.JudgedHeaders}).
     */
    public static final Set<String> GATEWAY_JUDGED = Set.of(AUTHORIZATION, "sec-fetch-site", "sec-fetch-mode",
            "sec-fetch-dest");

    /**
     * The protocol headers every route forwards whatever it configures. Why each is a member is explained
     * where they are applied, in {@code forward.ForwardPolicyStage}.
     */
    public static final List<String> UNCONDITIONAL_PROTOCOL = List.of(
            "Accept", "Accept-Encoding", "Accept-Language", "Content-Type", "Range", "If-Range",
            "If-Match", "If-Unmodified-Since");

    /**
     * The protocol headers a route forwards unless its {@code not_modified} policy withholds them: the two
     * validators answered with a {@code 304}.
     */
    public static final List<String> CONDITIONAL = List.of("If-None-Match", "If-Modified-Since");

    /**
     * The request headers a route must not match on under another {@code -}/{@code _} spelling, all lower case:
     * {@link #GATEWAY_JUDGED}; the WebSocket subprotocol offer, which the relay passes on from the request
     * itself; and the protocol headers every route forwards ({@code forward.ForwardPolicyStage}). Of two
     * spellings the forward policy lets only the matched one cross, so a route that matches on
     * {@code Content_Type} would take the {@code Content-Type} from every request of the gateway; and an upstream
     * that folds the two characters would read a subprotocol offer the route did not look at.
     */
    @SuppressWarnings("java:S2386") // false positive: union(...) returns Set.copyOf(...), which is unmodifiable
    public static final Set<String> SINGLE_SPELLING = union(GATEWAY_JUDGED, Set.of("sec-websocket-protocol"),
            lowerCased(UNCONDITIONAL_PROTOCOL), lowerCased(CONDITIONAL));

    /**
     * Canonicalizes a client-sent header name to the spelling the gateway-owned sets are written
     * in: lower case, with every {@code _} folded to {@code -}.
     * <p>
     * <strong>This is the equivalence-class closure, and it is a rule rather than a list.</strong>
     * A backend that folds header names into CGI-style variables — anything speaking CGI, FastCGI,
     * WSGI or Rack — maps {@code -} and {@code _} onto the same underscore, so
     * {@code X-Forwarded-For}, {@code X_Forwarded_For}, {@code X-Forwarded_For} and
     * {@code X_Forwarded-For} all resolve to one {@code HTTP_X_FORWARDED_FOR}. A name with two
     * separators therefore has four spellings, and a name with three has eight. Enumerating them
     * is what the Traefik forwarded-header fix-chain did: each fix closed one spelling while a
     * sibling survived. Folding the separator before the membership test closes the whole class at
     * once, and keeps it closed for every name a later edit adds to either set — the gateway-owned
     * sets stay written in their canonical spelling and no variant has to be maintained beside them.
     * <p>
     * Case folds through {@link Locale#ROOT} rather than the default locale: a Turkish default
     * would map {@code I} to a dotless {@code ı} and quietly stop matching {@code authorization}.
     *
     * @param headerName the header name as the client spelled it; never {@code null}
     * @return the lower-cased, separator-folded name the gateway-owned sets are keyed by
     */
    public static String separatorFolded(String headerName) {
        Objects.requireNonNull(headerName, PARAM_HEADER_NAME);
        return headerName.toLowerCase(Locale.ROOT).replace('_', '-');
    }

    /**
     * Whether {@code headerName} is withheld from the upstream request regardless of the route's
     * forward mode.
     * <p>
     * Membership is tested twice: against the name lower-cased, and against its
     * {@linkplain #separatorFolded separator-folded} form. The first match is the ordinary
     * case-insensitive one RFC 9110 field names require; the second is what closes the
     * {@code -}/{@code _} equivalence class, so a client cannot reach a CGI-folding backend's
     * {@code HTTP_X_REAL_IP} by spelling the header {@code X_Real_IP}. The five explicitly
     * enumerated {@code x_forwarded_*} members are matched by the first test and are what withholds
     * them <em>here</em>; their hyphenated siblings are the regeneration skip's business, and the
     * folded test is what makes the mixed spellings between the two reach one of the two sets.
     * <p>
     * It answers only "is this name gateway-owned?" — the {@code TE: trailers} carve-out and the
     * positive-list re-admission of a {@link #REQUEST_READMITTABLE} member are value- and
     * mode-dependent and are applied by the caller, not decided here.
     *
     * @param headerName the client-sent request-header name; never {@code null}
     * @return {@code true} when the name, or its separator-folded form, is a {@link #REQUEST_STRIP}
     *         member
     */
    public static boolean isRequestStripped(String headerName) {
        Objects.requireNonNull(headerName, PARAM_HEADER_NAME);
        return REQUEST_STRIP.contains(headerName.toLowerCase(Locale.ROOT))
                || REQUEST_STRIP.contains(separatorFolded(headerName));
    }

    /**
     * Whether {@code headerName} is a spelling of a {@link #REQUEST_READMITTABLE} member — a
     * withheld name a route's positive-list may re-admit by naming it.
     * <p>
     * Membership is tested on the {@linkplain #separatorFolded separator-folded} name, so every case
     * and every {@code -}/{@code _} spelling of a member answers {@code true}. The answer says nothing
     * about whether the name crosses: that also needs a route whose positive-list names it, which the
     * caller decides — and the positive-list copy looks the client's header up under the
     * {@code headers_allow} entry's own spelling (case-insensitively), so a client header in a
     * different {@code -}/{@code _} spelling than the entry is still withheld.
     *
     * @param headerName a header name, as a client or a route's {@code headers_allow} spells it; never
     *                   {@code null}
     * @return {@code true} when the separator-folded name is a {@link #REQUEST_READMITTABLE} member
     */
    public static boolean isRequestReadmittable(String headerName) {
        Objects.requireNonNull(headerName, PARAM_HEADER_NAME);
        return REQUEST_READMITTABLE.contains(separatorFolded(headerName));
    }

    private static Set<String> lowerCased(List<String> names) {
        return names.stream().map(name -> name.toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
    }

    /**
     * The unmodifiable union of name sets, used to fold {@link #PROVENANCE_OVERRIDE} and
     * {@link #IDENTITY_OVERRIDE} into the two sets that share them.
     */
    @SafeVarargs
    private static Set<String> union(Set<String>... sets) {
        return Set.copyOf(Stream.of(sets).flatMap(Set::stream).toList());
    }

    /**
     * Whether {@code headerName} belongs to the source's own connection rather than to the message
     * the gateway relays.
     *
     * @param headerName the source-proposed response-header name; never {@code null}
     * @return {@code true} for a {@link #RESPONSE_STRIP} member (matched case-insensitively) or for
     *         an HTTP/2 pseudo-header — any name beginning with {@code ':'}, which a source reached
     *         over HTTP/2 reports among its response headers and which is malformed by definition
     *         inside a normal header block
     */
    public static boolean isConnectionSpecific(String headerName) {
        Objects.requireNonNull(headerName, PARAM_HEADER_NAME);
        return headerName.startsWith(":")
                || RESPONSE_STRIP.contains(headerName.toLowerCase(Locale.ROOT));
    }
}
