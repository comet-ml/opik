package com.comet.opik.infrastructure.net;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigInteger;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.LinkedHashSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Destination Guard Test")
class DestinationGuardTest {

    private final DestinationGuard strict = DestinationGuard.builder()
            .mode(DestinationGuard.Mode.STRICT)
            .build();
    private final DestinationGuard relaxed = DestinationGuard.builder()
            .mode(DestinationGuard.Mode.RELAXED)
            .build();

    private final DestinationGuard strictPlaintextAllowed = DestinationGuard.builder()
            .mode(DestinationGuard.Mode.STRICT)
            .scheme(DestinationGuard.Scheme.PLAINTEXT_OR_TLS)
            .build();

    private final DestinationGuard strictWithAllowedCidrs = DestinationGuard.builder()
            .mode(DestinationGuard.Mode.STRICT)
            .allowedCidrs(AllowedCidrs.parse("10.20.30.0/24,172.16.8.0/22,fd12:3456::/64"))
            .build();

    @ParameterizedTest
    @ValueSource(strings = {
            "http://public.example.com/token", // https only
            "https://localhost/token",
            "https://127.0.0.1/token",
            "https://10.1.2.3/token",
            "https://172.16.0.1/token",
            "https://192.168.1.1/token",
            "https://169.254.169.254/latest/meta-data", // cloud metadata endpoint
            "https://[::1]/token",
            "https://[fe80::1]/token",
            "https://[fc00::1]/token", // IPv6 unique-local
            "https://0.0.0.0/token",
            "https://100.64.0.1/token",
            "https://100.127.255.254/token",
            "https://[::ffff:127.0.0.1]/token",
            "https://[::ffff:10.0.0.1]/token",
            "https://[fd12:3456::1]/token",
            "https://0.1.2.3/token",
            "https://192.0.0.1/token",
            "https://198.18.0.1/token",
            "https://198.19.255.254/token",
            "https://240.0.0.1/token",
            "https://255.255.255.255/token",
            "https://[64:ff9b::a00:1]/token", // NAT64 of 10.0.0.1
            "https://[::a00:1]/token", // IPv4-compatible form of 10.0.0.1
            "https://[2002:a00:1::1]/token", // 6to4 of 10.0.0.1
            "https://[2001:0:4136:e378:8000:63bf:f5ff:fffe]/token", // Teredo
            "not a url",
    })
    @DisplayName("strict mode refuses non-https, private, internal and malformed destinations")
    void strictModeRefuses(String url) {
        assertThatThrownBy(() -> strict.validate(url)).isInstanceOf(DestinationGuardException.class);
    }

    @Test
    @DisplayName("strict mode refuses unresolvable hosts")
    void strictModeRefusesUnresolvableHosts() {
        // .invalid is reserved (RFC 2606): guaranteed NXDOMAIN, no DNS flakiness
        assertThatThrownBy(() -> strict.validate("https://token-endpoint.invalid/token"))
                .isInstanceOf(DestinationGuardException.class)
                .hasMessageContaining("could not be resolved");
    }

    @Test
    @DisplayName("the resolver refuses a non-public host and passes an unresolvable one through as not found")
    void resolverTellsRefusedFromUnresolvable() {
        var dns = new DestinationGuardDns(strict);

        assertThatThrownBy(() -> dns.lookup("127.0.0.1"))
                .isExactlyInstanceOf(RefusedHostException.class)
                .hasCauseExactlyInstanceOf(NonPublicDestinationException.class);
        assertThatThrownBy(() -> dns.lookup("token-endpoint.invalid")).isExactlyInstanceOf(UnknownHostException.class);
        assertThatCode(() -> new DestinationGuardDns(relaxed).lookup("127.0.0.1")).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://8.8.8.8/token",
            "https://1.1.1.1/oauth/token",
            "https://100.128.0.1/token",
            "https://198.20.0.1/token",
            "https://192.0.1.1/token",
    })
    @DisplayName("strict mode allows public https destinations")
    void strictModeAllowsPublicHttps(String url) {
        assertThatCode(() -> strict.validate(url)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://localhost:9876/token",
            "https://10.1.2.3/token",
            "https://169.254.169.254/latest/meta-data",
    })
    @DisplayName("relaxed mode is a no-op: internal gateways are legitimate self-hosted destinations")
    void relaxedModeAllowsEverything(String url) {
        assertThatCode(() -> relaxed.validate(url)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("refusal messages echo the user's hostname, never the resolved address")
    void refusalNeverEchoesTheResolvedAddress() {
        assertThatThrownBy(() -> strict.validate("https://localhost/token"))
                .hasMessageContaining("localhost")
                .hasMessageNotContainingAny("127.0.0.1", "::1");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://8.8.8.8/events",
            "https://8.8.8.8/events",
    })
    @DisplayName("plaintext allowed: accepts http public destinations")
    void plaintextAllowedAcceptsHttp(String url) {
        assertThatCode(() -> strictPlaintextAllowed.validate(url)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://localhost/events",
            "http://10.1.2.3/events",
            "http://169.254.169.254/latest/meta-data",
    })
    @DisplayName("plaintext allowed: still refuses private and internal destinations")
    void plaintextAllowedStillFiltersAddresses(String url) {
        assertThatThrownBy(() -> strictPlaintextAllowed.validate(url)).isInstanceOf(DestinationGuardException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "file:///etc/passwd",
            "gopher://8.8.8.8/events",
    })
    @DisplayName("plaintext allowed means http or https, not any protocol at all")
    void plaintextAllowedRefusesNonHttpSchemes(String url) {
        assertThatThrownBy(() -> strictPlaintextAllowed.validate(url)).isInstanceOf(DestinationGuardException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://10.20.30.0/v1",
            "https://10.20.30.255/v1",
            "https://172.16.8.0/v1",
            "https://172.16.11.255/v1",
            "https://[fd12:3456::1]/v1",
            "https://[::ffff:10.20.30.40]/v1", // IPv4-mapped, matched by the IPv4 range
    })
    @DisplayName("allowed CIDRs: strict mode accepts a private destination inside a listed range")
    void allowedCidrsAcceptInsideRanges(String url) {
        assertThatCode(() -> strictWithAllowedCidrs.validate(url)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://10.20.31.1/v1",
            "https://10.20.29.255/v1",
            "https://172.16.7.255/v1",
            "https://172.16.12.0/v1",
            "https://[fd12:3457::1]/v1",
            "https://[fd12::a14:1e28]/v1", // ends in the bits of 10.20.30.40, but isn't IPv4-mapped
            "https://127.0.0.1/v1",
            "https://169.254.169.254/latest/meta-data",
            "https://[64:ff9b::a14:1e28]/v1", // NAT64 of 10.20.30.40
            "http://10.20.30.40/v1", // https only, as without the list
    })
    @DisplayName("allowed CIDRs: everything outside the listed ranges is refused as before")
    void allowedCidrsStillRefuseOutsideRanges(String url) {
        assertThatThrownBy(() -> strictWithAllowedCidrs.validate(url))
                .isExactlyInstanceOf(DestinationGuardException.class);
    }

    @Test
    @DisplayName("allowed CIDRs: a host is refused when any address it resolves to is neither public nor listed")
    void allowedCidrsRefuseHostWithOneUnlistedPrivateAddress() throws UnknownHostException {
        var listed = InetAddress.getByName("10.20.30.40");
        var unlisted = InetAddress.getByName("10.0.0.1");
        var publicAddress = InetAddress.getByName("8.8.8.8");

        assertThatThrownBy(() -> withResolvedAddresses(listed, unlisted).validate("https://provider.internal/v1"))
                .isExactlyInstanceOf(DestinationGuardException.class)
                .hasMessageContaining("provider.internal")
                .hasMessageNotContaining("10.0.0.1");
        assertThat(withResolvedAddresses(listed, publicAddress).lookup("provider.internal"))
                .containsExactly(listed, publicAddress);
    }

    @Test
    @DisplayName("allowed CIDRs: the connect-time resolver lets a listed address through too")
    void allowedCidrsApplyToTheResolver() {
        var dns = new DestinationGuardDns(strictWithAllowedCidrs);

        assertThatCode(() -> dns.lookup("10.20.30.40")).doesNotThrowAnyException();
        assertThatThrownBy(() -> dns.lookup("10.20.31.40")).isExactlyInstanceOf(RefusedHostException.class);
    }

    @Test
    @DisplayName("allowed CIDRs: a list built without parse() is checked as a parsed one is")
    void allowedCidrsBuiltDirectlyAreChecked() {
        var loopback = new LinkedHashSet<>(List.of(Cidr.parse("127.0.0.0/8")));

        assertThatThrownBy(() -> AllowedCidrs.builder().cidrs(loopback).build())
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("CIDR range is not inside an allowable private range, allowable:"
                        + " '10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,100.64.0.0/10,fc00::/7', range: '127.0.0.0/8'");
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 33})
    @DisplayName("allowed CIDRs: a range built without parse() still needs a prefix length within its address")
    void cidrBuiltDirectlyChecksPrefixLength(int prefixLength) {
        var cidr = Cidr.builder()
                .text("0.0.0.0/%d".formatted(prefixLength))
                .network(BigInteger.ZERO)
                .prefixLength(prefixLength)
                .bits(32);

        assertThatThrownBy(cidr::build)
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("CIDR range has a prefix length outside 0 to 32 for IPv4 or 0 to 128 for IPv6, range:"
                        + " '0.0.0.0/%d'".formatted(prefixLength));
    }

    @Test
    @DisplayName("allowed CIDRs: a range built without parse() still can't set bits past its prefix length")
    void cidrBuiltDirectlyChecksHostBits() {
        var cidr = Cidr.builder()
                .text("10.1.2.3/8")
                .network(BigInteger.valueOf(0x0A010203L))
                .prefixLength(8)
                .bits(32);

        assertThatThrownBy(cidr::build)
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("CIDR range has address bits set past its prefix length, a single address is written"
                        + " /32 or /128, range: '10.1.2.3/8'");
    }

    private DestinationGuard withResolvedAddresses(InetAddress... addresses) {
        return strictWithAllowedCidrs.toBuilder()
                .resolver(host -> addresses)
                .build();
    }
}
