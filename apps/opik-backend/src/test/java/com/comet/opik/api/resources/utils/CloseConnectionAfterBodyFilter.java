package com.comet.opik.api.resources.utils;

import jakarta.ws.rs.client.ClientRequestContext;
import jakarta.ws.rs.client.ClientRequestFilter;

/**
 * Sends {@code Connection: close} on every request that carries a body, so that connection is never reused.
 * <p>
 * The Grizzly connector streams a body chunked, after the headers. When the server answers before it has read the
 * whole body (a 401 or 403 from the auth filter, a 413 from a size limit), it closes the connection once the response
 * is sent. The response is already committed by then, so it carries no {@code Connection: close}, and the client
 * returns the connection to its pool. The next request can take it before the client has seen the close, and fails
 * with "Remotely closed" without reaching the server.
 * <p>
 * Requests without a body keep their keep-alive connections, and a request that already sets {@code Connection} keeps
 * its own value.
 */
public class CloseConnectionAfterBodyFilter implements ClientRequestFilter {

    private static final String CONNECTION = "Connection";

    @Override
    public void filter(ClientRequestContext requestContext) {
        if (requestContext.hasEntity() && !requestContext.getHeaders().containsKey(CONNECTION)) {
            requestContext.getHeaders().putSingle(CONNECTION, "close");
        }
    }
}
