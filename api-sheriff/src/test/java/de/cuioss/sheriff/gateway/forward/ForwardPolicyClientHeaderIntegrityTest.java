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

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.Set;


import de.cuioss.http.forwarded.ForwardedHeaderResolver;
import de.cuioss.http.forwarded.ForwardedResolverConfig;
import de.cuioss.http.security.monitoring.SecurityEventCounter;
import de.cuioss.sheriff.gateway.config.model.CookiesConfig;
import de.cuioss.sheriff.gateway.config.model.ForwardConfig;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.HttpMethod;
import de.cuioss.sheriff.gateway.http.GatewayCookies;
import de.cuioss.sheriff.gateway.pipeline.PipelineRequest;
import de.cuioss.test.generator.Generators;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What the forward stage does with a client header beyond its name: a header sent on several lines
 * crosses whole (QR-053), and a header that asserts an identity or overrides the method does not
 * cross unless a route names it (QR-065).
 */
@DisplayName("ForwardPolicyStage — repeated headers and identity or method-override headers")
class ForwardPolicyClientHeaderIntegrityTest {

    private static final String UNTRUSTED_PEER = "203.0.113.9";
    private static final GatewayCookies GATEWAY_COOKIES = GatewayCookies.of(GatewayConfig.builder().version(1).build());

    private static ForwardPolicyStage stage() {
        ForwardedHeaderResolver resolver = new ForwardedHeaderResolver(
                ForwardedResolverConfig.builder().trustedProxies(Set.of()).build(), new SecurityEventCounter());
        return new ForwardPolicyStage(resolver, new TcpPeerGate(List.of()), "x-forwarded", GATEWAY_COOKIES,
                JudgedHeaders.of(List.of()));
    }

    private static PipelineRequest request(Map<String, List<String>> headers) {
        return PipelineRequest.builder()
                .method(HttpMethod.GET)
                .requestPath("/api/orders/42")
                .peerAddress(UNTRUSTED_PEER)
                .headers(headers)
                .build();
    }

    private static Map<String, String> forwarded(Map<String, List<String>> headers, ForwardConfig forward) {
        return stage().process(request(headers), forward, CookiesConfig.NONE, false).headers();
    }

    private static ForwardConfig forwardAll() {
        return ForwardConfig.builder().build();
    }

    private static ForwardConfig allow(String... names) {
        return ForwardConfig.builder().headersAllow(List.of(names)).build();
    }

    private static String valueOf(Map<String, String> headers, String name) {
        return headers.entrySet().stream().filter(entry -> entry.getKey().equalsIgnoreCase(name))
                .map(Map.Entry::getValue).findFirst().orElse(null);
    }

    @Nested
    @DisplayName("QR-053 — a header sent on several lines")
    class RepeatedHeader {

        @Test
        @DisplayName("forward-all carries every line of a repeated header, joined in order")
        void forwardAllCarriesEveryLine() {
            // Arrange
            String first = Generators.letterStrings(3, 8).next();
            String second = Generators.letterStrings(3, 8).next();

            // Act
            Map<String, String> headers = forwarded(Map.of("X-List", List.of(first, second)), forwardAll());

            // Assert
            assertEquals(first + ", " + second, valueOf(headers, "X-List"),
                    "a list-valued field must not be cut down to its first line");
        }

        @Test
        @DisplayName("a positive-list carries every line of a repeated header it names")
        void positiveListCarriesEveryLine() {
            Map<String, String> headers = forwarded(Map.of("X-List", List.of("a", "b", "c")), allow("X-List"));

            assertEquals("a, b, c", valueOf(headers, "X-List"));
        }

        @Test
        @DisplayName("the protocol set carries every line of a repeated Accept under a positive-list")
        void protocolSetCarriesEveryLine() {
            Map<String, String> headers = forwarded(
                    Map.of("Accept", List.of("text/html", "application/json")), allow("X-Other"));

            assertEquals("text/html, application/json", valueOf(headers, "Accept"),
                    "Accept is a list: the upstream must see every media range the client offered");
        }

        @Test
        @DisplayName("control: a header sent once crosses unchanged")
        void singleLineCrossesUnchanged() {
            String only = Generators.letterStrings(3, 12).next();

            Map<String, String> headers = forwarded(Map.of("X-List", List.of(only)), forwardAll());

            assertEquals(only, valueOf(headers, "X-List"));
        }

        @Test
        @DisplayName("a repeated Authorization crosses as the line the gateway validated, never joined")
        void repeatedAuthorizationCrossesAsItsFirstLine() {
            // Arrange — the gateway validates the first line; the second is a token it never saw
            Map<String, List<String>> client = Map.of(
                    "Authorization", List.of("Bearer validated", "Bearer unseen"), "X-List", List.of("a", "b"));

            // Act
            Map<String, String> headers = forwarded(client, allow("Authorization", "X-List"));

            // Assert
            assertAll("a route that re-admits Authorization",
                    () -> assertEquals("Bearer validated", valueOf(headers, "Authorization"),
                            "the upstream must be handed no credential the gateway did not judge"),
                    () -> assertEquals("a, b", valueOf(headers, "X-List"),
                            "control: a list-valued header beside it still crosses whole"));
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {"Sec-Fetch-Site", "Sec-Fetch-Mode", "Sec-Fetch-Dest", "sec-fetch-site"})
        @DisplayName("repeated fetch metadata crosses as the line the gateway judged")
        void repeatedFetchMetadataCrossesAsItsFirstLine(String name) {
            Map<String, String> headers = forwarded(Map.of(name, List.of("same-origin", "cross-site")), forwardAll());

            assertEquals("same-origin", valueOf(headers, name));
        }
    }

    @Nested
    @DisplayName("QR-099 — a header the client's Connection field nominates")
    class ConnectionNominated {

        @Test
        @DisplayName("forward-all withholds a nominated header, whatever its letter case and line")
        void forwardAllWithholdsANominatedHeader() {
            // Arrange — two Connection lines, one nominating two fields
            Map<String, List<String>> client = Map.of(
                    "Connection", List.of("keep-alive, x-hop-one", "X-HOP-TWO"),
                    "X-Hop-One", List.of("a"), "X-Hop-Two", List.of("b"), "X-End-To-End", List.of("c"));

            // Act
            Map<String, String> headers = forwarded(client, forwardAll());

            // Assert
            assertAll("fields addressed to the hop the gateway terminates",
                    () -> assertNull(valueOf(headers, "X-Hop-One")),
                    () -> assertNull(valueOf(headers, "X-Hop-Two")),
                    () -> assertNull(valueOf(headers, "Connection")),
                    () -> assertEquals("c", valueOf(headers, "X-End-To-End"),
                            "control: a field no Connection line nominates crosses"));
        }

        @Test
        @DisplayName("a positive-list naming a nominated header does not carry it")
        void positiveListDoesNotCarryANominatedHeader() {
            Map<String, List<String>> client = Map.of(
                    "Connection", List.of("X-Hop"), "X-Hop", List.of("a"), "X-Kept", List.of("b"));

            Map<String, String> headers = forwarded(client, allow("X-Hop", "X-Kept"));

            assertAll(
                    () -> assertNull(valueOf(headers, "X-Hop")),
                    () -> assertEquals("b", valueOf(headers, "X-Kept")));
        }

        @Test
        @DisplayName("a nomination removes no header the operator sets")
        void nominationDoesNotReachSetHeaders() {
            // Arrange — the client nominates the name of a set_headers entry and sends a value of its own
            Map<String, List<String>> client = Map.of(
                    "Connection", List.of("X-Static"), "X-Static", List.of("from-client"));
            ForwardConfig forward = ForwardConfig.builder().setHeaders(Map.of("X-Static", "fixed")).build();

            // Act
            Map<String, String> headers = forwarded(client, forward);

            // Assert
            assertEquals("fixed", valueOf(headers, "X-Static"),
                    "a client can neither remove nor replace a header the operator sets");
        }

        @Test
        @DisplayName("a nominated TE does not cross, although the protocol set would carry its trailers token")
        void nominatedTeDoesNotCross() {
            // Arrange — what a conforming HTTP/1.1 client sends: TE is named in Connection
            Map<String, List<String>> nominating = Map.of("Connection", List.of("TE"), "TE", List.of("trailers"));
            Map<String, List<String>> plain = Map.of("TE", List.of("trailers"));

            // Act
            Map<String, String> nominated = forwarded(nominating, forwardAll());
            Map<String, String> control = forwarded(plain, forwardAll());

            // Assert
            assertAll("TE under forward-all",
                    () -> assertNull(valueOf(nominated, "TE"), "TE is a field of the hop the gateway terminates"),
                    () -> assertEquals("trailers", valueOf(control, "TE"),
                            "control: without the nomination the trailers token crosses"));
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {"X-Forwarded-User", "x-forwarded-user", "X_Forwarded_User", "Authorization"})
        @DisplayName("the stage leaves a re-admitted never-forward header that a nomination names")
        void stageKeepsAReadmittedHeaderANominationNames(String nominated) {
            // Arrange — a trusted component in front of the gateway sets the headers; the client names one.
            // This is the stage alone: at the edge the framing gate refuses a nominated Authorization first.
            Map<String, List<String>> client = Map.of(
                    "Connection", List.of(nominated + ", X-Hop"), "X-Forwarded-User", List.of("alice"),
                    "Authorization", List.of("Bearer t"), "X-Hop", List.of("a"));

            // Act
            Map<String, String> headers = forwarded(client,
                    allow("X-Forwarded-User", "Authorization", "X-Hop"));

            // Assert
            assertAll("a route that re-admits trust headers",
                    () -> assertEquals("alice", valueOf(headers, "X-Forwarded-User")),
                    () -> assertEquals("Bearer t", valueOf(headers, "Authorization")),
                    () -> assertNull(valueOf(headers, "X-Hop"),
                            "control: an ordinary nominated header is still removed"));
        }
    }

    @Nested
    @DisplayName("QR-035 — another spelling of a set_headers name")
    class OtherSpellingOfASetHeader {

        private static ForwardConfig setting(String name, ForwardConfig forward) {
            return ForwardConfig.builder().headersAllow(forward.headersAllow()).setHeaders(Map.of(name, "operator"))
                    .build();
        }

        @ParameterizedTest(name = "set_headers {0}, client sends {1}")
        @CsvSource({
                "X-Tenant-Id,X_Tenant_Id",
                "X-Tenant-Id,x-tenant_id",
                "X-Tenant-Id,X_TENANT-ID",
                "X_Tenant_Id,X-Tenant-Id",
                "Content-Type,Content_Type"})
        @DisplayName("does not cross beside the operator's value")
        void otherSpellingDoesNotCross(String managed, String sent) {
            // Arrange
            Map<String, List<String>> client = Map.of(sent, List.of("client"), "X-Tenant-Ident", List.of("other"));

            // Act
            Map<String, String> underForwardAll = forwarded(client, setting(managed, forwardAll()));
            Map<String, String> underPositiveList = forwarded(client,
                    setting(managed, allow(sent, "X-Tenant-Ident")));

            // Assert
            assertAll("an upstream that reads '_' and '-' as one character sees the operator's value alone",
                    () -> assertEquals("operator", valueOf(underForwardAll, managed)),
                    () -> assertNull(valueOf(underForwardAll, sent), underForwardAll.toString()),
                    () -> assertEquals("operator", valueOf(underPositiveList, managed)),
                    () -> assertNull(valueOf(underPositiveList, sent), underPositiveList.toString()),
                    () -> assertEquals("other", valueOf(underForwardAll, "X-Tenant-Ident"),
                            "control: another name crosses"));
        }

        @Test
        @DisplayName("control: without a set_headers entry the spelling crosses as the client sent it")
        void spellingCrossesWhereTheNameIsNotManaged() {
            Map<String, String> headers = forwarded(Map.of("X_Tenant_Id", List.of("client")),
                    setting("X-Other", forwardAll()));

            assertEquals("client", valueOf(headers, "X_Tenant_Id"));
        }
    }

    @Nested
    @DisplayName("QR-065 — headers that assert an identity or override the method")
    class IdentityAndMethodOverride {

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {
                "X-Forwarded-User", "X-Remote-User", "X-Forwarded-Client-Cert", "X-SSL-Client-Cert",
                "X-SSL-Client-Verify", "X-SSL-Client-S-DN", "X-HTTP-Method-Override", "X_Remote_User",
                "x-http-method-override", "X-Auth-Request-User", "Remote-User", "Client-Cert",
                "X-Forwarded-Tls-Client-Cert", "ssl-client-subject-dn", "SSL_CLIENT_S_DN",
                "X-Auth-Request-Access-Token", "Remote-Groups", "X-WebAuth-Role", "X-Original-Method"})
        @DisplayName("forward-all withholds the header while an ordinary header crosses")
        void forwardAllWithholdsTheHeader(String name) {
            // Arrange — an anonymous caller claims an identity, a client certificate or another method
            Map<String, List<String>> client = Map.of(name, List.of("admin"), "X-Api-Version", List.of("v2"));

            // Act
            Map<String, String> headers = forwarded(client, forwardAll());

            // Assert
            assertAll("a forward-all route",
                    () -> assertNull(valueOf(headers, name),
                            () -> name + " must not reach an upstream that may trust it: " + headers),
                    () -> assertEquals("v2", valueOf(headers, "X-Api-Version"),
                            "control: forward-all still copies a header the gateway has no opinion about"));
        }

        @Test
        @DisplayName("a negative-list that does not name the header withholds it all the same")
        void negativeListWithholdsTheHeader() {
            Map<String, String> headers = forwarded(Map.of("X-Remote-User", List.of("admin")),
                    ForwardConfig.builder().headersDeny(List.of("X-Unrelated")).build());

            assertNull(valueOf(headers, "X-Remote-User"));
        }

        @Test
        @DisplayName("control: a positive-list naming the header re-admits exactly that one")
        void positiveListNamingTheHeaderReadmitsIt() {
            // Arrange — the deployment where a component in front of the gateway sets the header
            Map<String, List<String>> client = Map.of(
                    "X-Forwarded-User", List.of("alice"), "X-Remote-User", List.of("mallory"));

            // Act
            Map<String, String> headers = forwarded(client, allow("X-Forwarded-User"));

            // Assert
            assertAll("a route that names one identity header",
                    () -> assertEquals("alice", valueOf(headers, "X-Forwarded-User"), "the named member crosses"),
                    () -> assertNull(valueOf(headers, "X-Remote-User"), "an unnamed member stays withheld"));
        }
    }
}
