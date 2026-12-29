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

import static org.junit.jupiter.api.Assertions.*;

import java.util.Set;


import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link ConnectionHeaders}: the gateway-owned connection-header policy for both
 * directions — the response set both client-facing paths read (the proxy relay and the asset
 * envelope), and the request set every forward mode is bounded by.
 * <p>
 * Both membership assertions are deliberately exhaustive rather than sampled. The response set is a
 * protocol fact, not a tuning knob: RFC 9113 §8.2.2 makes a response carrying one of these
 * malformed, and an HTTP/2 client discards the stream outright, so a name silently dropped from the
 * set does not degrade a response — it deletes it (issue #172). The request set carries the same
 * weight in the other direction: it is what makes the permissive forward-all baseline safe, so a
 * name quietly dropped from it becomes a credential reaching an upstream. An exhaustive expectation
 * is what makes either edit fail here instead of in production.
 * <p>
 * The two sets are asserted <em>independently</em>, never one derived from the other. Their current
 * superset relation is an observation about two hand-maintained lists; deriving one expectation
 * from the other here would encode that coincidence as a rule and would stop noticing the day a
 * name is added to one direction only.
 */
class ConnectionHeadersTest {

    @Test
    @DisplayName("Should carry exactly the RFC 9113 connection-specific set plus the hop and framing names")
    void shouldCarryTheExactSet() {
        assertEquals(
                ConnectionHeaders.RESPONSE_STRIP, Set.of(
                        // RFC 9113 §8.2.2 — a response carrying any of these is malformed over HTTP/2.
                        "connection", "proxy-connection", "keep-alive", "transfer-encoding", "upgrade", "te",
                        // RFC 7230 §6.1 — hop-by-hop, describing the hop the gateway terminates.
                        "trailer", "proxy-authenticate", "proxy-authorization",
                        // Framing: a claim about the source's body, which neither relay writes verbatim.
                        "content-length"),
                "the strip set is a protocol fact — a name removed here silently reopens issue #172");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Connection", "CONNECTION", "connection", "Transfer-Encoding", "TE"})
    @DisplayName("Should match a connection-specific name whatever case the source sent it in")
    void shouldMatchCaseInsensitively(String name) {
        assertTrue(ConnectionHeaders.isConnectionSpecific(name),
                () -> name + " must be recognised — an origin sends header names in its own casing");
    }

    @ParameterizedTest
    @ValueSource(strings = {":status", ":authority", ":path"})
    @DisplayName("Should reject any HTTP/2 pseudo-header, which is malformed in a normal header block")
    void shouldRejectPseudoHeaders(String name) {
        assertTrue(ConnectionHeaders.isConnectionSpecific(name),
                () -> name + " is a pseudo-header the gateway may never re-emit as a real field");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Content-Type", "Cache-Control", "ETag", "Server", "Set-Cookie", "Location"})
    @DisplayName("Should pass an end-to-end header through — the policy strips connection state only")
    void shouldPassEndToEndHeaders(String name) {
        assertFalse(ConnectionHeaders.isConnectionSpecific(name),
                () -> name + " describes the message, not the connection, and must survive the strip");
    }

    @Test
    @DisplayName("Should reject a null header name rather than silently treating it as forwardable")
    void shouldRejectNullName() {
        assertThrows(NullPointerException.class, () -> ConnectionHeaders.isConnectionSpecific(null));
    }

    @Test
    @DisplayName("Should carry exactly the 86 request-direction never-forward names")
    void shouldCarryTheExactRequestSet() {
        assertEquals(
                ConnectionHeaders.REQUEST_STRIP, Set.of(
                        // Credentials the gateway terminates or mediates. Cookie is not one: the
                        // route's cookies policy rebuilds it in stage 5, withholding the gateway's
                        // own cookies under every mode.
                        "authorization",
                        // Hop-by-hop / connection-specific: the hop the gateway terminates.
                        "connection", "keep-alive", "proxy-connection", "te", "trailer",
                        "transfer-encoding", "upgrade", "proxy-authenticate", "proxy-authorization",
                        // The h2c upgrade's settings payload (RFC 7540 §3.2.1), bound by RFC 9113
                        // §3.2 to the one connection the Upgrade names — never relayed.
                        "http2-settings",
                        // Framing the dispatch path re-establishes.
                        "content-length",
                        // Names the gateway itself owns, consumes, or regenerates.
                        "host", "origin", "referer", "date",
                        // Spoofable provenance claims only the gateway is entitled to make: the
                        // underscore spellings a CGI-style backend folds onto the canonical name,
                        // and the vendor client-IP aliases such a backend may trust directly.
                        "x_forwarded_for", "x_forwarded_host", "x_forwarded_proto",
                        "x_forwarded_port", "x_forwarded_prefix",
                        "x-real-ip", "x-client-ip", "true-client-ip", "cf-connecting-ip",
                        // The provenance and URL-override class: names a backend may read as the
                        // client's address, the scheme / host / server it was reached through, or
                        // the URL to serve in place of the request line.
                        "x-forwarded-server", "x-forwarded-ssl", "front-end-https", "x-url-scheme",
                        "x-forwarded-scheme", "x-forwarded-protocol", "x-forwarded-uri",
                        "x-forwarded-path", "x-original-url", "x-rewrite-url", "x-original-host",
                        "x-host", "x-original-forwarded-for", "x-cluster-client-ip",
                        "fastly-client-ip",
                        // The identity and method-override class: names a backend may read as the
                        // authenticated user, as a verified client certificate, or as the method
                        // to run in place of the request line's.
                        "x-forwarded-user", "x-forwarded-email", "x-forwarded-groups",
                        "x-forwarded-preferred-username", "x-remote-user", "remote-user",
                        "x-webauth-user", "x-auth-request-user", "x-auth-request-email",
                        "x-auth-request-groups", "x-auth-request-preferred-username",
                        "x-auth-request-access-token", "x-forwarded-access-token",
                        "x-authenticated-user", "x-authenticated-userid", "x-user",
                        "remote-groups", "remote-name", "remote-email", "x-remote-group",
                        "x-webauth-groups", "x-webauth-email", "x-webauth-role",
                        "x-forwarded-client-cert", "x-client-cert", "ssl-client-cert", "x-ssl-cert",
                        "x-ssl-client-cert", "x-ssl-client-verify", "x-ssl-client-dn",
                        "x-ssl-client-s-dn", "x-ssl-client-i-dn", "x-client-dn",
                        "client-cert", "client-cert-chain", "x-forwarded-tls-client-cert",
                        "x-forwarded-tls-client-cert-info", "ssl-client-verify",
                        "ssl-client-subject-dn", "ssl-client-issuer-dn", "ssl-client-s-dn",
                        "ssl-client-i-dn",
                        "x-http-method-override", "x-http-method", "x-method-override",
                        "x-original-method"),
                "the request-direction set is what bounds the forward-all baseline — a name removed"
                        + " here silently starts relaying it to every upstream");
    }

    @Test
    @DisplayName("Should keep the two direction sets independently enumerated, not derived")
    void shouldKeepTheTwoSetsIndependent() {
        assertEquals(10, ConnectionHeaders.RESPONSE_STRIP.size(),
                "the response set stays at its 10 names; the provenance-variant widening is"
                        + " request-direction only and must not propagate here — a response"
                        + " carrying X-Real-IP is the source's business, not the gateway's");
        assertEquals(86, ConnectionHeaders.REQUEST_STRIP.size(), "the request set carries 86 names");
        assertTrue(ConnectionHeaders.REQUEST_STRIP.containsAll(ConnectionHeaders.RESPONSE_STRIP),
                "the request set currently contains every response name — asserted as the OBSERVATION"
                        + " it is, with both sets pinned exhaustively above, so a name added to one"
                        + " direction alone breaks that set's own expectation rather than being"
                        + " silently derived into the other");
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUTHORIZATION", "authorization", "Authorization", "Host", "TE", "Proxy-Authenticate"})
    @DisplayName("Should withhold a request-direction name whatever case the client sent it in")
    void shouldMatchRequestNamesCaseInsensitively(String name) {
        assertTrue(ConnectionHeaders.isRequestStripped(name),
                () -> name + " must be recognised — a client sends header names in its own casing, and"
                        + " a case-sensitive check would be bypassable by changing one letter");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "HTTP2-Settings", "http2-settings", "HTTP2-SETTINGS",
            "HTTP2_Settings", "http2_settings", "HTTP2_SETTINGS"})
    @DisplayName("Should withhold HTTP2-Settings in every case and '-'/'_' spelling")
    void shouldWithholdTheH2cUpgradeSettings(String name) {
        assertTrue(ConnectionHeaders.isRequestStripped(name),
                () -> name + " carries the settings of an h2c upgrade the gateway never relays; RFC 9113"
                        + " §3.2 binds it to the single connection the Upgrade names, so a client-sent"
                        + " copy is a connection-specific claim the upstream must never see — and a"
                        + " CGI-folding backend reads the underscore spelling as the same variable");
    }

    @Test
    @DisplayName("Should keep HTTP2-Settings request-direction only — it never appears on a response")
    void shouldNotWidenTheResponseSetWithTheH2cUpgradeSettings() {
        assertFalse(ConnectionHeaders.isConnectionSpecific("HTTP2-Settings"),
                "HTTP2-Settings is a request header of the h2c upgrade; the response set is the"
                        + " RFC 9113 §8.2.2 protocol fact and stays independently enumerated");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Cookie", "COOKIE", "cookie"})
    @DisplayName("Should leave Cookie out of the never-forward set — the route's cookie policy governs it")
    void shouldNotWithholdCookieWholesale(String name) {
        assertFalse(ConnectionHeaders.isRequestStripped(name),
                () -> name + " is rebuilt per route by stage 5: the gateway's own cookies are withheld"
                        + " under every mode and the browser's others cross as far as the route's"
                        + " cookies block admits them, so a blanket strip here would make every"
                        + " cookies mode but none unreachable");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Content-Type", "Accept", "X-Api-Version", "If-None-Match", "User-Agent"})
    @DisplayName("Should pass a client header the gateway does not own")
    void shouldPassNonGatewayOwnedRequestHeaders(String name) {
        assertFalse(ConnectionHeaders.isRequestStripped(name),
                () -> name + " is the client's to send and the route's mode to govern, not a"
                        + " gateway-owned name");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "X_Forwarded_For", "x_forwarded_for", "X_FORWARDED_FOR",
            "X_Forwarded_Host", "X_Forwarded_Proto", "X_Forwarded_Port", "X_Forwarded_Prefix",
            "X-Real-IP", "x-real-ip", "X-Client-IP", "True-Client-IP", "CF-Connecting-IP"})
    @DisplayName("Should withhold a spoofable provenance variant a CGI-folding backend would trust")
    void shouldWithholdProvenanceVariants(String name) {
        assertTrue(ConnectionHeaders.isRequestStripped(name),
                () -> name + " is a claim about the connection's provenance that only the gateway is"
                        + " entitled to make. Under the old allow-list-only forward model it was"
                        + " dropped incidentally; under forward-all it is an ordinary client header,"
                        + " and a backend folding '-' and '_' into one CGI variable reads it as the"
                        + " canonical name");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "X-Forwarded-For", "X-Forwarded-Host", "X-Forwarded-Proto", "X-Forwarded-Port",
            "X-Forwarded-Prefix", "Forwarded"})
    @DisplayName("Should leave the CANONICAL forwarding names out of this set — they are regenerated, not stripped")
    void shouldNotClaimTheCanonicalForwardingNames(String name) {
        assertFalse(ConnectionHeaders.isRequestStripped(name),
                () -> name + " is a name the gateway REGENERATES, so it belongs to the forwarding set"
                        + " in ForwardPolicyStage — which is read both as the client-copy skip and as"
                        + " the untrusted-peer resolver mask. Duplicating it here would create two"
                        + " lists that can disagree; this assertion is what keeps the placement"
                        + " decision (variants here, canonical names there) from eroding");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "X_Real_IP", "X-Real_IP", "X_Real-IP",
            "X_Client_IP", "X-Client_IP", "X_Client-IP",
            "True_Client_IP", "True-Client_IP", "True_Client-IP",
            "CF_Connecting_IP", "CF-Connecting_IP", "CF_Connecting-IP",
            "Content_Length", "Transfer_Encoding", "Keep_Alive",
            "Proxy_Connection", "Proxy_Authorization", "Proxy_Authenticate"})
    @DisplayName("Should withhold every '-'/'_' spelling of a gateway-owned name, not just the canonical one")
    void shouldWithholdEverySeparatorSpelling(String name) {
        assertTrue(ConnectionHeaders.isRequestStripped(name),
                () -> name + " folds onto a gateway-owned name for any backend that maps header"
                        + " names to CGI-style variables (CGI/FastCGI/WSGI/Rack all fold '-' and"
                        + " '_' onto one underscore), so a client spelling it this way reaches the"
                        + " very variable the canonical name feeds. A name with two separators has"
                        + " FOUR spellings; enumerating them one fix at a time is the Traefik"
                        + " forwarded-header fix-chain, which is why the membership test folds the"
                        + " separator instead of the literal listing every variant");
    }

    @ParameterizedTest
    @ValueSource(strings = {"X_Api_Version", "X-Api_Version", "Content_Type", "Accept_Encoding", "User_Agent"})
    @DisplayName("Should not let separator folding over-strip a header the gateway does not own")
    void shouldNotOverStripOnSeparatorFolding(String name) {
        assertFalse(ConnectionHeaders.isRequestStripped(name),
                () -> name + " folds onto a name that is NOT gateway-owned, so folding must widen the"
                        + " match across spellings of the owned names only — never across names");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "X-Forwarded-Server", "X_Forwarded_Server", "X-Forwarded-Ssl", "X_Forwarded_Ssl",
            "Front-End-Https", "Front_End_Https", "X-Url-Scheme", "X_Url_Scheme",
            "X-Forwarded-Scheme", "X_Forwarded_Scheme", "X-Forwarded-Protocol", "X_Forwarded_Protocol",
            "X-Forwarded-Uri", "X_Forwarded_Uri", "X-Forwarded-Path", "X_Forwarded_Path",
            "X-Original-URL", "X_Original_URL", "X-Rewrite-URL", "X_Rewrite_URL",
            "X-Original-Host", "X_Original_Host", "X-Host", "X_Host",
            "X-Original-Forwarded-For", "X_Original_Forwarded_For",
            "X-Cluster-Client-IP", "X_Cluster_Client_IP", "Fastly-Client-IP", "Fastly_Client_IP"})
    @DisplayName("Should withhold every name of the provenance and URL-override class, canonical and underscore spelling")
    void shouldWithholdTheProvenanceOverrideClass(String name) {
        assertTrue(ConnectionHeaders.isRequestStripped(name),
                () -> name + " lets a client forge the gateway's provenance or rewrite the upstream's"
                        + " view of the URL; under forward-all it would otherwise cross from every peer,"
                        + " and a CGI-folding backend reads the underscore spelling as the same variable");
    }

    @Test
    @DisplayName("Should carry exactly Authorization and the two client-claim classes as re-admittable")
    void shouldCarryTheExactReadmittableSet() {
        assertEquals(
                ConnectionHeaders.REQUEST_READMITTABLE, Set.of(
                        "authorization",
                        "x-forwarded-server", "x-forwarded-ssl", "front-end-https", "x-url-scheme",
                        "x-forwarded-scheme", "x-forwarded-protocol", "x-forwarded-uri",
                        "x-forwarded-path", "x-original-url", "x-rewrite-url", "x-original-host",
                        "x-host", "x-original-forwarded-for", "x-cluster-client-ip",
                        "fastly-client-ip",
                        "x-forwarded-user", "x-forwarded-email", "x-forwarded-groups",
                        "x-forwarded-preferred-username", "x-remote-user", "remote-user",
                        "x-webauth-user", "x-auth-request-user", "x-auth-request-email",
                        "x-auth-request-groups", "x-auth-request-preferred-username",
                        "x-auth-request-access-token", "x-forwarded-access-token",
                        "x-authenticated-user", "x-authenticated-userid", "x-user",
                        "remote-groups", "remote-name", "remote-email", "x-remote-group",
                        "x-webauth-groups", "x-webauth-email", "x-webauth-role",
                        "x-forwarded-client-cert", "x-client-cert", "ssl-client-cert", "x-ssl-cert",
                        "x-ssl-client-cert", "x-ssl-client-verify", "x-ssl-client-dn",
                        "x-ssl-client-s-dn", "x-ssl-client-i-dn", "x-client-dn",
                        "client-cert", "client-cert-chain", "x-forwarded-tls-client-cert",
                        "x-forwarded-tls-client-cert-info", "ssl-client-verify",
                        "ssl-client-subject-dn", "ssl-client-issuer-dn", "ssl-client-s-dn",
                        "ssl-client-i-dn",
                        "x-http-method-override", "x-http-method", "x-method-override",
                        "x-original-method"),
                "the re-admittable subset decides which withheld names a headers_allow entry can bring"
                        + " back — a name added here silently becomes forwardable on request");
    }

    @Test
    @DisplayName("Should keep the re-admittable set a subset of the never-forward set")
    void shouldKeepTheReadmittableSetInsideTheRequestSet() {
        assertTrue(ConnectionHeaders.REQUEST_STRIP.containsAll(ConnectionHeaders.REQUEST_READMITTABLE),
                "a re-admittable name must be withheld by default; a member outside REQUEST_STRIP would"
                        + " already cross under forward-all and its re-admission would mean nothing");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Authorization", "AUTHORIZATION", "X-Forwarded-Server", "x_forwarded_server",
            "X-Forwarded_Server", "X-Original-URL", "x_original_url", "Fastly_Client-IP", "X-Host"})
    @DisplayName("Should recognise every case and '-'/'_' spelling of a re-admittable member")
    void shouldRecogniseEverySpellingOfAReadmittableMember(String name) {
        assertTrue(ConnectionHeaders.isRequestReadmittable(name),
                () -> name + " is a spelling of a re-admittable member, so a headers_allow entry naming it"
                        + " in any spelling is accepted as re-admitting that member");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "X-Real-IP", "X-Client-IP", "True-Client-IP", "CF-Connecting-IP",
            "X_Forwarded_For", "X_Forwarded_Host",
            "X-ProxyScheme", "X-ProxyHost", "X-ProxyPort", "X-ProxyContextPath",
            "Host", "Connection", "Proxy-Authorization", "HTTP2-Settings", "Content-Type"})
    @DisplayName("Should not offer re-admission for the vendor client-IP aliases, the X-Proxy names or any other name")
    void shouldNotReadmitAnyOtherName(String name) {
        assertFalse(ConnectionHeaders.isRequestReadmittable(name),
                () -> name + " is not a re-admittable member: a vendor client-IP alias or an underscore"
                        + " spelling of a regenerated name stays withheld under every mode, an X-Proxy"
                        + " resolver input is never copied at all, and a hop or gateway-owned name has"
                        + " no meaning to the upstream");
    }

    @Test
    @DisplayName("Should fold a header name to lower case and '-' separators, through Locale.ROOT")
    void shouldFoldSeparatorsAndCase() {
        assertEquals("x-forwarded-for", ConnectionHeaders.separatorFolded("X_Forwarded-For"));
        assertEquals("if-none-match", ConnectionHeaders.separatorFolded("IF_NONE_MATCH"));
        assertEquals("accept", ConnectionHeaders.separatorFolded("Accept"),
                "a name with no separator folds to its lower-cased self");
    }

    @Test
    @DisplayName("Should reject a null request-header name rather than treating it as forwardable")
    void shouldRejectNullRequestName() {
        assertThrows(NullPointerException.class, () -> ConnectionHeaders.isRequestStripped(null));
        assertThrows(NullPointerException.class, () -> ConnectionHeaders.separatorFolded(null));
        assertThrows(NullPointerException.class, () -> ConnectionHeaders.isRequestReadmittable(null));
    }
}
