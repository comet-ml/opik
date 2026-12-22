package com.comet.opik.infrastructure.net;

import com.google.common.net.InetAddresses;
import lombok.NonNull;

import java.math.BigInteger;
import java.net.InetAddress;

/** One CIDR range of {@link AllowedCidrs}, checked as it is parsed. */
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
