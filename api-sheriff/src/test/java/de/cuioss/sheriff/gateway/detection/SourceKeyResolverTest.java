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
package de.cuioss.sheriff.gateway.detection;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Locale;


import de.cuioss.test.generator.Generators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The key derivation of the detection substrate: which address a request is keyed on, how it is
 * canonicalized, and how the authority host is folded to the declared set. The address literals are
 * the contract, so they are written out.
 */
@EnableGeneratorController
@DisplayName("SourceKeyResolver — source canonicalization and host folding")
class SourceKeyResolverTest {

    private static final String DECLARED_HOST = "api.example.com";

    private final SourceKeyResolver resolver = new SourceKeyResolver(List.of("API.Example.com", "shop.example.com"));

    @Nested
    @DisplayName("the source")
    class Source {

        @Test
        @DisplayName("without a forwarded address the TCP peer is the source")
        void peerIsTheSource() {
            SourceKey key = resolver.resolve("192.0.2.10", null, DECLARED_HOST);

            assertEquals("192.0.2.10", key.source());
        }

        @Test
        @DisplayName("a handed-over forwarded address wins over the peer")
        void forwardedAddressWinsOverThePeer() {
            SourceKey key = resolver.resolve("10.0.0.1", "198.51.100.7", DECLARED_HOST);

            assertEquals("198.51.100.7", key.source());
        }

        @ParameterizedTest(name = "{0} -> {1}")
        @CsvSource({
                "2001:db8:1:2:3:4:5:6, 2001:db8:1:2::/64",
                "2001:db8:1:2:ffff:ffff:ffff:ffff, 2001:db8:1:2::/64",
                "[2001:DB8:0001:0002::1], 2001:db8:1:2::/64",
                "fe80::1%eth0, fe80:0:0:0::/64",
                "::1, 0:0:0:0::/64"
        })
        @DisplayName("an IPv6 address is reduced to its /64 prefix")
        void ipv6IsAggregatedToSlash64(String address, String expected) {
            assertEquals(expected, resolver.resolve(address, null, DECLARED_HOST).source());
        }

        @Test
        @DisplayName("two addresses of one /64 share a key, a neighbouring /64 does not")
        void oneSlash64SharesAKey() {
            SourceKey first = resolver.resolve("2001:db8:a:b::1", null, DECLARED_HOST);
            SourceKey second = resolver.resolve("2001:db8:a:b::ffff", null, DECLARED_HOST);
            SourceKey neighbour = resolver.resolve("2001:db8:a:c::1", null, DECLARED_HOST);

            assertAll("the /64 is the unit of keying",
                    () -> assertEquals(first, second),
                    () -> assertNotEquals(first, neighbour));
        }

        @Test
        @DisplayName("an IPv4 address and an IPv4-mapped IPv6 address are kept whole")
        void ipv4IsKeptWhole() {
            assertAll("IPv4 is not aggregated",
                    () -> assertEquals("203.0.113.9", resolver.resolve("203.0.113.9", null, null).source()),
                    () -> assertEquals("203.0.113.9", resolver.resolve("::ffff:203.0.113.9", null, null).source()),
                    () -> assertEquals("203.0.113.9", resolver.resolve(" 203.0.113.9 ", null, null).source()));
        }

        @Test
        @DisplayName("two IPv4 clients behind one NAT64 gateway share one source: the /96 lies inside one /64")
        void nat64ClientsShareOneSource() {
            // Arrange — 192.0.2.33 and 198.51.100.7 as the well-known NAT64 prefix embeds them (RFC 6052)
            String first = "64:ff9b::c000:221";
            String second = "64:ff9b::c633:6407";

            // Act
            String firstSource = resolver.resolve(first, null, null).source();
            String secondSource = resolver.resolve(second, null, null).source();

            // Assert
            assertAll("NAT64 is keyed as IPv6",
                    () -> assertEquals("64:ff9b:0:0::/64", firstSource),
                    () -> assertEquals(firstSource, secondSource));
        }

        @ParameterizedTest(name = "[{0}]")
        @NullAndEmptySource
        @ValueSource(strings = {"   ", "not-an-address", "localhost", "999.1.1.1", "[::1", "2001:db8::g"})
        @DisplayName("an absent, blank or unparseable address folds to the fixed unknown source")
        void unparseableFoldsToUnknown(String address) {
            assertEquals(SourceKey.UNKNOWN_SOURCE, resolver.resolve(address, null, DECLARED_HOST).source());
        }

        @ParameterizedTest(name = "[{0}]")
        @ValueSource(strings = {"not-an-address", "999.1.1.1", "unknown"})
        @DisplayName("an unparseable forwarded address folds to unknown and never falls back to the peer")
        void unparseableForwardedAddressNeverFallsBackToThePeer(String forwarded) {
            assertEquals(SourceKey.UNKNOWN_SOURCE, resolver.resolve("192.0.2.10", forwarded, DECLARED_HOST).source());
        }

        @Test
        @DisplayName("a host name is never resolved: it folds to unknown like any other non-literal")
        void hostNameIsNotResolved() {
            String name = Generators.letterStrings(5, 12).next().toLowerCase(Locale.ROOT) + ".example";

            assertEquals(SourceKey.UNKNOWN_SOURCE, SourceKeyResolver.canonicalSource(name));
        }
    }

    @Nested
    @DisplayName("the unresolvable forwarding chain")
    class UnresolvedForwarding {

        @Test
        @DisplayName("a trusted proxy's unresolvable chain is keyed on the proxy's own unresolved source")
        void unresolvableChainIsKeyedOnTheProxysUnresolvedSource() {
            SourceKey key = resolver.resolveUnresolvedForwarding("192.0.2.10", "API.EXAMPLE.COM");

            assertAll("a key of its own, never the shared unknown",
                    () -> assertEquals("unresolved-via-192.0.2.10", key.source()),
                    () -> assertNotEquals(SourceKey.UNKNOWN_SOURCE, key.source()),
                    () -> assertEquals(DECLARED_HOST, key.host(), "the host is folded as for any key"));
        }

        @Test
        @DisplayName("each proxy gets an unresolved source of its own, distinct from its own address")
        void unresolvedSourceIsPerProxy() {
            String first = SourceKeyResolver.unresolvedForwardingSource("192.0.2.10");
            String second = SourceKeyResolver.unresolvedForwardingSource("192.0.2.20");

            assertAll("one key per proxy",
                    () -> assertNotEquals(first, second),
                    () -> assertNotEquals("192.0.2.10", first, "never the proxy's own address"),
                    () -> assertEquals(SourceKey.UNKNOWN_SOURCE,
                            SourceKeyResolver.canonicalSource(first), "no address text starts with the prefix"));
        }

        @ParameterizedTest(name = "{0} -> {1}")
        @CsvSource({
                "2001:db8:a:b:1:2:3:4, unresolved-via-2001:db8:a:b::/64",
                "[2001:DB8:A:B::1], unresolved-via-2001:db8:a:b::/64",
                "::ffff:192.0.2.10, unresolved-via-192.0.2.10"
        })
        @DisplayName("the proxy's address is canonicalized as any source is")
        void proxyAddressIsCanonicalized(String proxy, String expected) {
            assertEquals(expected, SourceKeyResolver.unresolvedForwardingSource(proxy));
        }

        @Test
        @DisplayName("an unresolved source is never widened to a /48 aggregate")
        void unresolvedSourceIsNeverAggregated() {
            String source = SourceKeyResolver.unresolvedForwardingSource("2001:db8:a:b::1");

            assertEquals(source, SourceKeyResolver.aggregateSource(source));
        }

        @Test
        @DisplayName("the handed-over forwarded address alone decides a resolved key: no family is read here")
        void resolvedKeyIsTheHandedOverAddressOnly() {
            SourceKey resolved = resolver.resolve("192.0.2.10", "198.51.100.7", DECLARED_HOST);
            SourceKey unresolved = resolver.resolveUnresolvedForwarding("192.0.2.10", DECLARED_HOST);

            assertAll("the caller's judgement decides which key is written",
                    () -> assertEquals("198.51.100.7", resolved.source()),
                    () -> assertNotEquals(resolved, unresolved));
        }
    }

    @Nested
    @DisplayName("the /48 aggregate")
    class Aggregate {

        @ParameterizedTest(name = "{0} -> {1}")
        @CsvSource({
                "2001:db8:5:7::/64, 2001:db8:5::/48",
                "fe80:0:0:0::/64, fe80:0:0::/48",
                "0:0:0:0::/64, 0:0:0::/48",
                "ffff:ffff:ffff:ffff::/64, ffff:ffff:ffff::/48"
        })
        @DisplayName("a canonical /64 widens to its /48 by dropping the fourth hextet")
        void canonicalPrefixWidensToItsAggregate(String prefix, String expected) {
            assertEquals(expected, SourceKeyResolver.aggregateSource(prefix));
        }

        @Test
        @DisplayName("the /64s of one /48 share its aggregate, a neighbouring /48 does not")
        void oneSlash48SharesAnAggregate() {
            String first = SourceKeyResolver.aggregateSource(SourceKeyResolver.canonicalSource("2001:db8:a:b::1"));
            String second = SourceKeyResolver.aggregateSource(SourceKeyResolver.canonicalSource("2001:db8:a:ffff::1"));
            String neighbour = SourceKeyResolver.aggregateSource(SourceKeyResolver.canonicalSource("2001:db8:b:b::1"));

            assertAll("the /48 is the unit of aggregation",
                    () -> assertEquals("2001:db8:a::/48", first),
                    () -> assertEquals(first, second),
                    () -> assertNotEquals(first, neighbour));
        }

        @ParameterizedTest(name = "[{0}]")
        @ValueSource(strings = {"203.0.113.9", SourceKey.UNKNOWN_SOURCE, "2001:db8:5::/48", "2001:DB8:5:7::/64",
                "2001:db8:05:7::/64", "2001:db8:5:7:8::/64", "2001:db8:5:7::/56"})
        @DisplayName("an IPv4 address, unknown, an aggregate and any non-canonical text pass through unchanged")
        void otherTextsPassThrough(String source) {
            assertEquals(source, SourceKeyResolver.aggregateSource(source));
        }
    }

    @Nested
    @DisplayName("the host")
    class Host {

        @Test
        @DisplayName("a declared host is kept, lower-cased")
        void declaredHostIsKept() {
            assertAll("declared hosts compare case-insensitively",
                    () -> assertEquals(DECLARED_HOST, resolver.resolve("192.0.2.1", null, "API.EXAMPLE.COM").host()),
                    () -> assertEquals("shop.example.com",
                            resolver.resolve("192.0.2.1", null, "shop.example.com").host()));
        }

        @Test
        @DisplayName("an undeclared or absent host folds to *, so rotating Host cannot multiply keys")
        void undeclaredHostIsFolded() {
            String rotated = Generators.letterStrings(4, 10).next() + ".attacker.example";
            SourceKey first = resolver.resolve("192.0.2.1", null, rotated);
            SourceKey second = resolver.resolve("192.0.2.1", null, "other-" + rotated);

            assertAll("every undeclared host lands on one key",
                    () -> assertEquals(SourceKey.UNDECLARED_HOST, first.host()),
                    () -> assertEquals(first, second),
                    () -> assertEquals(SourceKey.UNDECLARED_HOST, resolver.resolve("192.0.2.1", null, null).host()));
        }

        @Test
        @DisplayName("with no declared host every host folds to *")
        void noDeclaredHostFoldsEverything() {
            SourceKeyResolver noHosts = new SourceKeyResolver(List.of());

            assertEquals(SourceKey.UNDECLARED_HOST, noHosts.foldHost(DECLARED_HOST));
        }
    }

    @Test
    @DisplayName("a key refuses an absent component")
    void keyRefusesNull() {
        assertAll("both components are mandatory",
                () -> assertThrows(NullPointerException.class, () -> new SourceKey(null, "*")),
                () -> assertThrows(NullPointerException.class, () -> new SourceKey("unknown", null)));
    }
}
