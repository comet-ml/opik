package com.comet.opik.infrastructure.net;

/**
 * The host resolves to a private or internal address. Unlike a bad scheme or an unresolvable host, this is the refusal
 * a deployment lifts with {@link AllowedCidrs} or {@link DestinationGuard.Mode#RELAXED}, so callers can point at those
 * settings.
 */
public class NonPublicDestinationException extends DestinationGuardException {

    public NonPublicDestinationException(String message) {
        super(message);
    }
}
