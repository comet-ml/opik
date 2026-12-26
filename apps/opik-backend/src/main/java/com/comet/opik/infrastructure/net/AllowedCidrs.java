package com.comet.opik.infrastructure.net;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Builder;
import lombok.NonNull;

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

    /**
     * The only ranges an allowed range may sit inside. A public address passes strict mode already, and loopback,
     * link-local (169.254.169.254) and the IPv6 forms that embed an IPv4 address must stay refused whatever is
     * configured.
     */
    private static final SequencedSet<Cidr> ALLOWABLE = parseAll(
            "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/10", "fc00::/7");

    /**
     * Shortest prefix an IPv6 range may have. RFC 4193 gives each site a /48, so an allowed range stays inside one
     * site's prefix and can't take in the metadata addresses of every provider at once, should
     * {@link #METADATA_ENDPOINTS} miss one.
     */
    private static final int IPV6_MIN_PREFIX_LENGTH = 48;

    /**
     * Cloud metadata and credential endpoints inside {@link #ALLOWABLE}, which no allowed range may hold: Alibaba
     * Cloud's, AWS's IPv6 instance metadata and EKS Pod Identity Agent, and the IPv6 ones of Google Cloud, Oracle Cloud,
     * Akamai Cloud and Scaleway. The other providers document link-local addresses only, Azure included.
     */
    private static final SequencedSet<Cidr> METADATA_ENDPOINTS = parseAll(
            "100.100.100.200/32", "fd00:ec2::254/128", "fd00:ec2::23/128", "fd20:ce::254/128",
            "fd00:c1::a9fe:a9fe/128", "fd00:a9fe:a9fe::1/128", "fd00:42::42/128");

    // after the constants above: building it runs the compact constructor, which checks against them
    public static final AllowedCidrs NONE = AllowedCidrs.builder().cidrs(new LinkedHashSet<>()).build();

    public AllowedCidrs {
        cidrs = Collections.unmodifiableSequencedSet(new LinkedHashSet<>(cidrs));
        cidrs.forEach(AllowedCidrs::checkAllowable);
    }

    @JsonCreator
    public static AllowedCidrs parse(String value) {
        var cidrs = Arrays.stream(Objects.toString(value, "").split(","))
                .map(String::strip)
                .filter(cidr -> !cidr.isEmpty())
                .map(Cidr::parse)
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

    private static void checkAllowable(Cidr cidr) {
        if (ALLOWABLE.stream().noneMatch(allowable -> allowable.contains(cidr))) {
            throw new IllegalArgumentException(
                    "CIDR range is not inside an allowable private range, allowable: '%s', range: '%s'"
                            .formatted(join(ALLOWABLE), cidr.text()));
        }
        if (cidr.bits() == 128 && cidr.prefixLength() < IPV6_MIN_PREFIX_LENGTH) {
            throw new IllegalArgumentException(
                    "CIDR range is wider than one IPv6 site, an IPv6 prefix length must be at least %d, range: '%s'"
                            .formatted(IPV6_MIN_PREFIX_LENGTH, cidr.text()));
        }
        if (METADATA_ENDPOINTS.stream().anyMatch(cidr::contains)) {
            throw new IllegalArgumentException(
                    "CIDR range holds a cloud metadata endpoint address, which can never be allowed, range: '%s'"
                            .formatted(cidr.text()));
        }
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
}
