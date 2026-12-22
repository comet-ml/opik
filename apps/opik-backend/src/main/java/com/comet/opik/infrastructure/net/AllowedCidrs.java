package com.comet.opik.infrastructure.net;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.google.common.net.InetAddresses;
import lombok.Builder;
import lombok.NonNull;

import java.math.BigInteger;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.SequencedSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Private CIDR ranges that a {@link DestinationGuard} in strict mode still accepts, for deployments that reach some
 * destinations over a private network, such as LLM providers behind a private link. Read from a comma-separated
 * setting; a single invalid entry refuses the whole setting, which stops the backend at startup.
 */
@Builder(toBuilder = true)
public record AllowedCidrs(@NonNull SequencedSet<Cidr> cidrs) {

    public static final AllowedCidrs NONE = AllowedCidrs.builder().cidrs(new LinkedHashSet<>()).build();

    /**
     * The only ranges an allowed range may sit inside. A public address passes strict mode already, and loopback,
     * link-local (169.254.169.254) and the IPv6 forms that embed an IPv4 address must stay refused whatever is
     * configured.
     */
    private static final SequencedSet<Cidr> ALLOWABLE = parseAll(
            "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/10", "fc00::/7");

    /**
     * Cloud metadata and credential endpoints inside {@link #ALLOWABLE}, which no allowed range may hold: Alibaba
     * Cloud's, AWS's IPv6 instance metadata and EKS Pod Identity Agent, Google Cloud's IPv6 one and Oracle Cloud's IPv6
     * one. The other providers', Azure's included, are link-local only.
     */
    private static final SequencedSet<Cidr> METADATA_ENDPOINTS = parseAll(
            "100.100.100.200/32", "fd00:ec2::254/128", "fd00:ec2::23/128", "fd20:ce::254/128",
            "fd00:c1::a9fe:a9fe/128");

    public AllowedCidrs {
        cidrs = Collections.unmodifiableSequencedSet(new LinkedHashSet<>(cidrs));
    }

    @JsonCreator
    public static AllowedCidrs parse(String value) {
        var cidrs = Arrays.stream(Objects.toString(value, "").split(","))
                .map(String::strip)
                .filter(cidr -> !cidr.isEmpty())
                .map(AllowedCidrs::parseAllowable)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        return AllowedCidrs.builder().cidrs(cidrs).build();
    }

    public boolean contains(@NonNull InetAddress address) {
        return cidrs.stream().anyMatch(cidr -> cidr.contains(address));
    }

    @JsonValue
    @Override
    public String toString() {
        return join(cidrs);
    }

    private static Cidr parseAllowable(String text) {
        var cidr = Cidr.parse(text);
        if (ALLOWABLE.stream().noneMatch(allowable -> allowable.contains(cidr))) {
            throw new IllegalArgumentException(
                    "CIDR range is not inside an allowable private range, allowable: '%s', range: '%s'"
                            .formatted(join(ALLOWABLE), text));
        }
        if (METADATA_ENDPOINTS.stream().anyMatch(cidr::overlaps)) {
            throw new IllegalArgumentException(
                    "CIDR range holds a cloud metadata endpoint address, which can never be allowed, range: '%s'"
                            .formatted(text));
        }
        return cidr;
    }

    private static SequencedSet<Cidr> parseAll(String... texts) {
        LinkedHashSet<Cidr> cidrs = Stream.of(texts)
                .map(Cidr::parse)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        return Collections.unmodifiableSequencedSet(cidrs);
    }

    private static String join(SequencedSet<Cidr> cidrs) {
        return cidrs.stream().map(Cidr::text).collect(Collectors.joining(","));
    }

    record Cidr(@NonNull String text, @NonNull BigInteger network, int prefixLength, int bits) {

        static Cidr parse(String text) {
            var parts = text.split("/", -1);
            // IP literals only: a hostname here would be resolved once at startup and trusted from then on
            if (parts.length != 2 || !InetAddresses.isInetAddress(parts[0]) || !parts[1].matches("\\d{1,3}")) {
                throw new IllegalArgumentException(
                        "CIDR range is not an IP literal with a prefix length, such as 10.0.0.0/24, range: '%s'"
                                .formatted(text));
            }
            var address = InetAddresses.forString(parts[0]).getAddress();
            int bits = address.length * Byte.SIZE;
            int prefixLength = Integer.parseInt(parts[1]);
            if (prefixLength > bits) {
                throw new IllegalArgumentException(
                        "CIDR range has a prefix length over 32 for IPv4 or 128 for IPv6, range: '%s'".formatted(text));
            }
            var cidr = new Cidr(text, new BigInteger(1, address), prefixLength, bits);
            // refused rather than rounded down: 10.1.2.3/8, a typo for /32, would otherwise open all of 10.0.0.0/8
            if (!cidr.masked(cidr.network).equals(cidr.network)) {
                throw new IllegalArgumentException(("CIDR range has address bits set past its prefix length, a single"
                        + " address is written /32 or /128, range: '%s'").formatted(text));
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
