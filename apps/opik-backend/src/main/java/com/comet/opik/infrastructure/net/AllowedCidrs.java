package com.comet.opik.infrastructure.net;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.google.common.net.InetAddresses;
import lombok.NonNull;

import java.math.BigInteger;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

public final class AllowedCidrs {

    public static final AllowedCidrs NONE = new AllowedCidrs(List.of());

    // A public address passes strict mode already, and loopback, link-local (169.254.169.254) and the IPv6 forms that
    // embed an IPv4 address must stay refused whatever is configured, so only ranges inside these can be allowed
    private static final List<String> ALLOWABLE_RANGES = List.of(
            "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/10", "fc00::/7");
    private static final List<Cidr> ALLOWABLE = ALLOWABLE_RANGES.stream().map(Cidr::parse).toList();

    // cloud metadata endpoints that sit inside the allowable ranges: Alibaba Cloud's, and AWS's IPv6 one
    private static final List<Cidr> METADATA_ENDPOINTS = List.of(
            Cidr.parse("100.100.100.200/32"), Cidr.parse("fd00:ec2::254/128"));

    private final List<Cidr> cidrs;

    private AllowedCidrs(List<Cidr> cidrs) {
        this.cidrs = cidrs;
    }

    @JsonCreator
    public static AllowedCidrs parse(String value) {
        var cidrs = Arrays.stream(Objects.toString(value, "").split(","))
                .map(String::strip)
                .filter(cidr -> !cidr.isEmpty())
                .map(AllowedCidrs::parseAllowable)
                .toList();
        return cidrs.isEmpty() ? NONE : new AllowedCidrs(cidrs);
    }

    public boolean contains(@NonNull InetAddress address) {
        return cidrs.stream().anyMatch(cidr -> cidr.contains(address));
    }

    @JsonValue
    @Override
    public String toString() {
        return cidrs.stream().map(Cidr::text).collect(Collectors.joining(","));
    }

    private static Cidr parseAllowable(String text) {
        var cidr = Cidr.parse(text);
        if (ALLOWABLE.stream().noneMatch(allowable -> allowable.contains(cidr))) {
            throw new IllegalArgumentException(
                    "'%s' is not inside a private range, only ranges inside %s can be allowed"
                            .formatted(text, String.join(", ", ALLOWABLE_RANGES)));
        }
        if (METADATA_ENDPOINTS.stream().anyMatch(cidr::overlaps)) {
            throw new IllegalArgumentException(
                    "'%s' holds a cloud metadata endpoint address, which can never be allowed".formatted(text));
        }
        return cidr;
    }

    private record Cidr(String text, BigInteger network, int prefixLength, int bits) {

        static Cidr parse(String text) {
            var parts = text.split("/", -1);
            // IP literals only: a hostname here would be resolved once at startup and trusted from then on
            if (parts.length != 2 || !InetAddresses.isInetAddress(parts[0]) || !parts[1].matches("\\d{1,3}")) {
                throw new IllegalArgumentException("'%s' is not a CIDR range such as 10.0.0.0/24".formatted(text));
            }
            var address = InetAddresses.forString(parts[0]).getAddress();
            int bits = address.length * Byte.SIZE;
            int prefixLength = Integer.parseInt(parts[1]);
            if (prefixLength > bits) {
                throw new IllegalArgumentException("'%s' has a prefix length over %d".formatted(text, bits));
            }
            var cidr = new Cidr(text, new BigInteger(1, address), prefixLength, bits);
            // refused rather than rounded down: 10.1.2.3/8, a typo for /32, would otherwise open all of 10.0.0.0/8
            if (!cidr.masked(cidr.network).equals(cidr.network)) {
                throw new IllegalArgumentException(
                        "'%s' has address bits set past its prefix length, a single address is written /%d"
                                .formatted(text, bits));
            }
            return cidr;
        }

        boolean contains(InetAddress address) {
            var bytes = address.getAddress();
            return bytes.length * Byte.SIZE == bits && masked(new BigInteger(1, bytes)).equals(network);
        }

        boolean contains(Cidr other) {
            return other.bits == bits && other.prefixLength >= prefixLength && masked(other.network).equals(network);
        }

        boolean overlaps(Cidr other) {
            return contains(other) || other.contains(this);
        }

        private BigInteger masked(BigInteger address) {
            int hostBits = bits - prefixLength;
            return address.shiftRight(hostBits).shiftLeft(hostBits);
        }
    }
}
