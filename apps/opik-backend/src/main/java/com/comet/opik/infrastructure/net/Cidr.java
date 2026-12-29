package com.comet.opik.infrastructure.net;

import com.google.common.net.InetAddresses;
import lombok.Builder;
import lombok.NonNull;

import java.math.BigInteger;
import java.net.InetAddress;

/** One CIDR range of {@link AllowedCidrs}, consistent however it is built. */
@Builder(toBuilder = true)
record Cidr(@NonNull String text, @NonNull BigInteger network, int prefixLength, int bits) {

    Cidr {
        if (prefixLength < 0 || prefixLength > bits) {
            throw new IllegalArgumentException(
                    "CIDR range has a prefix length outside 0 to 32 for IPv4 or 0 to 128 for IPv6, range: '%s'"
                            .formatted(text));
        }
        // refused rather than rounded down: 10.1.2.3/8, a typo for /32, would otherwise open all of 10.0.0.0/8
        if (!masked(network, prefixLength, bits).equals(network)) {
            throw new IllegalArgumentException(("CIDR range has address bits set past its prefix length, a single"
                    + " address is written /32 or /128, range: '%s'").formatted(text));
        }
    }

    static Cidr parse(@NonNull String text) {
        var parts = text.split("/", -1);
        // IP literals only: a hostname here would be resolved once at startup and trusted from then on
        if (parts.length != 2 || !InetAddresses.isInetAddress(parts[0]) || !parts[1].matches("\\d{1,3}")) {
            throw new IllegalArgumentException(
                    "CIDR range is not an IP literal with a prefix length, such as 10.0.0.0/24, range: '%s'"
                            .formatted(text));
        }
        var address = InetAddresses.forString(parts[0]).getAddress();
        return Cidr.builder()
                .text(text)
                .network(new BigInteger(1, address))
                .prefixLength(Integer.parseInt(parts[1]))
                .bits(address.length * Byte.SIZE)
                .build();
    }

    boolean contains(InetAddress address) {
        var bytes = address.getAddress();
        return bytes.length * Byte.SIZE == bits && masked(new BigInteger(1, bytes), prefixLength, bits).equals(network);
    }

    boolean contains(Cidr other) {
        return other.bits == bits && other.prefixLength >= prefixLength
                && masked(other.network, prefixLength, bits).equals(network);
    }

    // static, so the compact constructor can call it before the fields are assigned
    private static BigInteger masked(BigInteger address, int prefixLength, int bits) {
        int hostBits = bits - prefixLength;
        return address.shiftRight(hostBits).shiftLeft(hostBits);
    }
}
