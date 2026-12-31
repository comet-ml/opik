package com.comet.opik.infrastructure.http;

import lombok.experimental.UtilityClass;
import org.apache.commons.lang3.StringUtils;

@UtilityClass
public class ClientIpResolver {

    /**
     * The address the fronting nginx observed. nginx appends it to X-Forwarded-For ($proxy_add_x_forwarded_for), so
     * only the right-most hop can't be set by the caller: the hops before it are whatever the caller sent. Falls back
     * to the direct remote address when the header is absent.
     */
    public static String resolve(String forwardedFor, String remoteAddress) {
        // With no comma, lastIndexOf is -1 and the whole header is the last hop
        String lastHop = forwardedFor == null ? null : forwardedFor.substring(forwardedFor.lastIndexOf(',') + 1);
        return StringUtils.defaultIfBlank(StringUtils.strip(lastHop), remoteAddress);
    }
}
