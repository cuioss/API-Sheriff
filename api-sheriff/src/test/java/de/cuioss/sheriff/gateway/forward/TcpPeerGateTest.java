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

import java.util.ArrayList;
import java.util.List;


import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("TcpPeerGate — immediate-TCP-peer trust gate (ADR-0003)")
class TcpPeerGateTest {

    @Nested
    @DisplayName("IPv4 CIDR membership")
    class IPv4Membership {

        @ParameterizedTest
        @CsvSource({
                "127.0.0.0/8,127.0.0.1",
                "127.0.0.0/8,127.255.255.254",
                "10.0.0.0/8,10.9.9.9",
                "192.168.1.0/24,192.168.1.0",
                "192.168.1.0/24,192.168.1.255",
                "203.0.113.5/32,203.0.113.5",
                "10.0.0.0/9,10.127.255.255",
                "172.16.0.0/12,172.31.0.1"
        })
        @DisplayName("trusts a peer inside the configured range")
        void trustsPeerInsideRange(String cidr, String peer) {
            TcpPeerGate gate = new TcpPeerGate(List.of(cidr));

            assertTrue(gate.isTrustedPeer(peer), peer + " must be trusted inside " + cidr);
        }

        @ParameterizedTest
        @CsvSource({
                "127.0.0.0/8,128.0.0.1",
                "10.0.0.0/8,11.0.0.1",
                "192.168.1.0/24,192.168.2.1",
                "203.0.113.5/32,203.0.113.6",
                "10.0.0.0/9,10.128.0.0",
                "172.16.0.0/12,172.32.0.1"
        })
        @DisplayName("rejects a peer outside the configured range")
        void rejectsPeerOutsideRange(String cidr, String peer) {
            TcpPeerGate gate = new TcpPeerGate(List.of(cidr));

            assertFalse(gate.isTrustedPeer(peer), peer + " must be rejected outside " + cidr);
        }

        @Test
        @DisplayName("trusts a peer matching any of several configured ranges")
        void trustsAcrossMultipleRanges() {
            TcpPeerGate gate = new TcpPeerGate(List.of("10.0.0.0/8", "192.168.0.0/16"));

            assertAll("membership across the configured ranges",
                    () -> assertTrue(gate.isTrustedPeer("10.1.2.3")),
                    () -> assertTrue(gate.isTrustedPeer("192.168.50.1")),
                    () -> assertFalse(gate.isTrustedPeer("172.16.0.1")));
        }
    }

    @Nested
    @DisplayName("IPv6 CIDR membership is address-family aware")
    class IPv6Membership {

        @Test
        @DisplayName("trusts an IPv6 peer inside an IPv6 range")
        void trustsIpv6PeerInsideRange() {
            TcpPeerGate gate = new TcpPeerGate(List.of("2001:db8::/32"));

            assertAll("membership in an IPv6 range",
                    () -> assertTrue(gate.isTrustedPeer("2001:db8::1")),
                    () -> assertFalse(gate.isTrustedPeer("2001:dead::1")));
        }

        @Test
        @DisplayName("an IPv4 peer never matches an IPv6 range and vice versa")
        void crossFamilyNeverMatches() {
            TcpPeerGate ipv6Gate = new TcpPeerGate(List.of("2001:db8::/32"));
            TcpPeerGate ipv4Gate = new TcpPeerGate(List.of("10.0.0.0/8"));

            assertAll("no cross-family match",
                    () -> assertFalse(ipv6Gate.isTrustedPeer("10.0.0.1"), "IPv4 candidate must not match an IPv6 range"),
                    () -> assertFalse(ipv4Gate.isTrustedPeer("2001:db8::1"),
                            "IPv6 candidate must not match an IPv4 range"));
        }
    }

    @Nested
    @DisplayName("fail-closed behaviour")
    class FailClosed {

        @Test
        @DisplayName("an empty trusted set trusts no peer")
        void emptySetTrustsNoPeer() {
            TcpPeerGate gate = new TcpPeerGate(List.of());

            assertFalse(gate.isTrustedPeer("127.0.0.1"), "an empty trusted set must trust no peer");
        }

        @Test
        @DisplayName("a null peer address is never trusted")
        void nullPeerNeverTrusted() {
            TcpPeerGate gate = new TcpPeerGate(List.of("0.0.0.0/0"));

            assertFalse(gate.isTrustedPeer(null), "a null peer must never be trusted, even under 0.0.0.0/0");
        }

        @ParameterizedTest
        @ValueSource(strings = {"not-an-ip", "999.0.0.1", "127.0.0.1/8", ""})
        @DisplayName("an unparseable peer address is never trusted")
        void unparseablePeerNeverTrusted(String peer) {
            TcpPeerGate gate = new TcpPeerGate(List.of("127.0.0.0/8"));

            assertFalse(gate.isTrustedPeer(peer), "an unparseable peer literal must never be trusted");
        }

        @Test
        @DisplayName("surrounding whitespace on the peer address is stripped before matching")
        void stripsSurroundingWhitespace() {
            TcpPeerGate gate = new TcpPeerGate(List.of("127.0.0.0/8"));

            assertTrue(gate.isTrustedPeer("  127.0.0.1  "), "a padded but valid peer literal must be trusted");
        }
    }

    @Nested
    @DisplayName("boot-time CIDR parsing rejects malformed input")
    class CidrParsing {

        @ParameterizedTest
        @ValueSource(strings = {"127.0.0.1", "10.0.0.0/99", "10.0.0.0/-1", "999.0.0.0/8", "not-a-cidr",
                "10.0.0.0/8/8", "10.0.0.0/", "/8", "10.0.0 .0/8", "10.0.0.0/8 8", "2001:db8::/129"})
        @DisplayName("rejects a malformed trusted-proxy CIDR at construction")
        void rejectsMalformedCidr(String badCidr) {
            List<String> cidrs = List.of(badCidr);

            assertThrows(IllegalArgumentException.class, () -> new TcpPeerGate(cidrs),
                    "malformed CIDR must fail loud at boot");
        }

        @Test
        @DisplayName("rejects a null CIDR collection")
        void rejectsNullCollection() {
            assertThrows(NullPointerException.class, () -> new TcpPeerGate(null));
        }
    }

    /**
     * {@link TcpPeerGate.Cidr} is the one reading of a {@code forwarded.trusted_proxies} entry: the boot
     * validator ({@code config.validation.rule.EdgeRules}) derives the range it judges from the same
     * parse, its width and its network bytes. These cases pin what that reading yields, so a change to it
     * fails here as well as in the boot-side parity test.
     */
    @Nested
    @DisplayName("Cidr — the one parse the boot validator shares")
    class SharedCidr {

        @ParameterizedTest
        @ValueSource(strings = {" 10.0.0.0/8", "10.0.0.0 /8", "10.0.0.0/ 8", "\t10.0.0.0 / 8 "})
        @DisplayName("ignores spaces around the address and around the prefix")
        void ignoresSurroundingSpaces(String spaced) {
            TcpPeerGate gate = new TcpPeerGate(List.of(spaced));

            assertAll("a spaced entry is the same range as its unspaced spelling",
                    () -> assertEquals(TcpPeerGate.Cidr.parse("10.0.0.0/8"), TcpPeerGate.Cidr.parse(spaced)),
                    () -> assertTrue(gate.isTrustedPeer("10.1.2.3"), "inside the range"),
                    () -> assertFalse(gate.isTrustedPeer("11.0.0.1"), "control: outside the range"));
        }

        @Test
        @DisplayName("reports the address width of its family")
        void reportsAddressBits() {
            assertAll("32 bits for IPv4, 128 for IPv6",
                    () -> assertEquals(32, TcpPeerGate.Cidr.parse("192.0.2.0/24").addressBits()),
                    () -> assertEquals(128, TcpPeerGate.Cidr.parse("2001:db8::/48").addressBits()));
        }

        @Test
        @DisplayName("keeps the network bytes as written, host bits included")
        void keepsNetworkBytesAsWritten() {
            TcpPeerGate.Cidr cidr = TcpPeerGate.Cidr.parse("10.1.2.3/8");

            assertAll("the bytes and the prefix as written",
                    () -> assertArrayEquals(new byte[]{10, 1, 2, 3}, cidr.networkBytes()),
                    () -> assertEquals(8, cidr.prefixLength()));
        }

        @Test
        @DisplayName("hands out a copy of the network bytes")
        void handsOutCopyOfNetworkBytes() {
            TcpPeerGate.Cidr cidr = TcpPeerGate.Cidr.parse("192.0.2.0/24");

            cidr.networkBytes()[0] = 0;

            assertArrayEquals(new byte[]{(byte) 192, 0, 2, 0}, cidr.networkBytes(),
                    "writing into a returned array must not change the range");
        }

        @ParameterizedTest
        @ValueSource(ints = {-1, 33})
        @DisplayName("refuses a prefix outside the address width at construction")
        void refusesPrefixOutOfRange(int prefixLength) {
            List<Byte> ipv4 = List.of((byte) 10, (byte) 0, (byte) 0, (byte) 0);

            assertThrows(IllegalArgumentException.class, () -> new TcpPeerGate.Cidr(ipv4, prefixLength));
        }

        @Test
        @DisplayName("accepts the full width as a prefix and copies the supplied bytes")
        void copiesSuppliedBytes() {
            List<Byte> bytes = new ArrayList<>(List.of((byte) 10, (byte) 0, (byte) 0, (byte) 1));
            TcpPeerGate.Cidr cidr = new TcpPeerGate.Cidr(bytes, 32);

            bytes.set(3, (byte) 2);

            assertEquals(List.of((byte) 10, (byte) 0, (byte) 0, (byte) 1), cidr.network(),
                    "a later change to the supplied list must not reach the range");
        }
    }
}
