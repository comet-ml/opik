package com.comet.opik.infrastructure.net;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.UnknownHostException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Allowed CIDRs Test")
class AllowedCidrsTest {

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", " , ,"})
    @DisplayName("a blank value allows nothing")
    void parseWhenBlankAllowsNothing(String value) throws UnknownHostException {
        var allowed = AllowedCidrs.parse(value);

        assertThat(allowed).isSameAs(AllowedCidrs.NONE);
        assertThat(allowed.contains(address("10.0.0.1"))).isFalse();
    }

    @Test
    @DisplayName("contains the addresses inside each listed range and nothing around them")
    void containsOnlyAddressesInsideTheRanges() throws UnknownHostException {
        var allowed = AllowedCidrs.parse(" 10.20.30.40/32 , 172.16.8.0/22,fd12:3456::/64");

        assertThat(allowed.contains(address("10.20.30.40"))).isTrue();
        assertThat(allowed.contains(address("10.20.30.41"))).isFalse();
        assertThat(allowed.contains(address("10.20.30.39"))).isFalse();
        assertThat(allowed.contains(address("172.16.8.0"))).isTrue();
        assertThat(allowed.contains(address("172.16.11.255"))).isTrue();
        assertThat(allowed.contains(address("172.16.12.0"))).isFalse();
        assertThat(allowed.contains(address("fd12:3456::1"))).isTrue();
        assertThat(allowed.contains(address("fd12:3457::1"))).isFalse();
    }

    @Test
    @DisplayName("an IPv4 range matches an IPv4-mapped IPv6 address, but no other IPv6 address ending in the same bits")
    void containsWhenIpv6EndsInIpv4Bits() throws UnknownHostException {
        var allowed = AllowedCidrs.parse("10.0.0.0/8");

        assertThat(allowed.contains(address("::ffff:10.0.0.1"))).isTrue();
        assertThat(allowed.contains(address("fd12::a00:1"))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.20.30.40", "10.20.30.40/", "/24", "10.20.30.40/24/1", "10.20.30.0/+24",
            "10.20.30.0/-1", "10.20.30.0/ 24", "10.20.30.0/abc", "private.example.com/32", "10.20.30.256/32"})
    @DisplayName("refuses an entry that isn't an IP literal with a prefix length")
    void parseWhenNotCidrThrows(String value) {
        assertThatThrownBy(() -> AllowedCidrs.parse(value))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("is not a CIDR range");
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.0.0.0/33", "fd00::/129"})
    @DisplayName("refuses a prefix length longer than the address")
    void parseWhenPrefixTooLongThrows(String value) {
        assertThatThrownBy(() -> AllowedCidrs.parse(value))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("prefix length over");
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.20.30.40/8", "10.20.30.40/24", "fd12:3456::1/64"})
    @DisplayName("refuses bits past the prefix length instead of widening the range")
    void parseWhenHostBitsSetThrows(String value) {
        assertThatThrownBy(() -> AllowedCidrs.parse(value))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bits set past its prefix length");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "0.0.0.0/0", // everything
            "8.8.8.8/32", // public: strict already allows it
            "127.0.0.1/32",
            "169.254.169.254/32", // cloud metadata endpoint
            "169.254.0.0/16",
            "0.0.0.0/8",
            "10.0.0.0/7", // wider than 10.0.0.0/8
            "100.0.0.0/9", // wider than 100.64.0.0/10
            "172.32.0.0/16",
            "192.0.0.0/24",
            "198.18.0.0/15",
            "224.0.0.0/4",
            "::/0",
            "::1/128",
            "fe80::/10",
            "64:ff9b::a00:1/128", // NAT64 of 10.0.0.1
            "2002:a00:1::/48", // 6to4 of 10.0.0.1
            "fc00::/6",
    })
    @DisplayName("refuses a range that isn't entirely inside a private range")
    void parseWhenOutsidePrivateRangesThrows(String value) {
        assertThatThrownBy(() -> AllowedCidrs.parse(value))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("is not inside a private range");
    }

    @ParameterizedTest
    @ValueSource(strings = {"100.100.100.200/32", "100.100.0.0/16", "100.64.0.0/10", "fd00:ec2::254/128",
            "fd00:ec2::/32", "fc00::/7"})
    @DisplayName("refuses a range holding a cloud metadata endpoint")
    void parseWhenHoldingMetadataEndpointThrows(String value) {
        assertThatThrownBy(() -> AllowedCidrs.parse(value))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cloud metadata endpoint");
    }

    @Test
    @DisplayName("one invalid entry refuses the whole list")
    void parseWhenOneEntryInvalidThrows() {
        assertThatThrownBy(() -> AllowedCidrs.parse("10.20.30.40/32,127.0.0.1/32"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'127.0.0.1/32'");
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/16", "fd12:3456::/48",
            "100.100.100.199/32", "fd00:ec2::253/128"})
    @DisplayName("accepts a range inside a private range, right up to a metadata endpoint")
    void parseWhenInsidePrivateRangeAccepts(String value) {
        assertThat(AllowedCidrs.parse(value)).hasToString(value);
    }

    private static InetAddress address(String literal) throws UnknownHostException {
        return InetAddress.getByName(literal);
    }
}
