package com.comet.opik.infrastructure.ratelimit;

import com.comet.opik.infrastructure.RateLimitConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.google.common.net.HttpHeaders;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import jakarta.inject.Provider;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.Path;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.apache.commons.lang3.StringUtils;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;

import static com.comet.opik.infrastructure.RateLimitConfig.LimitConfig;

@Slf4j
@RequiredArgsConstructor
class RateLimitInterceptor implements MethodInterceptor {

    private static final String WORKSPACE_ID_PLACEHOLDER = ":{workspaceId}";
    private static final String API_KEY_PLACEHOLDER = ":{apiKey}";
    private static final String CLIENT_IP_PLACEHOLDER = ":{clientIp}";

    // OpenTelemetry metrics - initialized once at class loading
    private static final Meter METER = GlobalOpenTelemetry.get().getMeter("opik.ratelimit");
    private static final AttributeKey<String> HTTP_ROUTE_KEY = AttributeKey.stringKey("http_route");
    private static final AttributeKey<String> HTTP_REQUEST_METHOD_KEY = AttributeKey.stringKey("http_request_method");

    private static final LongCounter ENTITIES_CREATED_UPDATED = METER
            .counterBuilder("opik.resources.entities")
            .setDescription(
                    "Number of entities created/updated through endpoints (tagged by http_route and http_request_method)")
            .build();

    private final Provider<RequestContext> requestContext;
    private final RateLimitConfig rateLimitConfig;
    private final Provider<HttpServletRequest> httpRequest;
    private final RateLimitEnforcer rateLimitEnforcer;

    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {

        // Get the method being invoked
        Method method = invocation.getMethod();

        // Check if the method is annotated with @RateLimited or if rate limiting is disabled
        if (!rateLimitConfig.isEnabled() || !method.isAnnotationPresent(RateLimited.class)) {
            return invocation.proceed();
        }

        RateLimited rateLimit = method.getAnnotation(RateLimited.class);

        Map<String, LimitConfig> limits = rateLimitEnforcer.defaultLimits(rateLimit.shouldAffectWorkspaceLimit(),
                rateLimit.shouldAffectUserGeneralLimit());

        for (var limit : rateLimit.value()) {
            String bucketName = getBucketName(limit);
            LimitConfig limitConfig = rateLimitConfig.getCustomLimits().get(bucketName);
            if (limitConfig != null) {
                if (containsPlacedHolder(limit)) {
                    var actualLimit = replaceLimitVariables(limit);
                    limits.put(actualLimit, limitConfig);
                } else {
                    limits.put(limit, limitConfig);
                }
            } else {
                log.warn("Rate limit bucket not found: '{}'", bucketName);
            }
        }

        Object body = getParameters(invocation);

        long events = switch (body) {
            case RateEventContainer container -> container.eventCount();
            case ExportTraceServiceRequest traceRequest -> RateLimitEnforcer.countSpans(traceRequest);
            case null, default -> 1;
        };

        rateLimitEnforcer.verify(events, limits);

        // Extract HTTP route and method for metric tagging
        String httpRoute = extractHttpRoute(invocation);
        String httpMethod = extractHttpMethod(invocation);

        try {
            Object result = invocation.proceed();

            // Record metric for entities created/updated
            ENTITIES_CREATED_UPDATED.add(events,
                    Attributes.of(HTTP_ROUTE_KEY, httpRoute, HTTP_REQUEST_METHOD_KEY, httpMethod));

            return result;
        } finally {
            rateLimitEnforcer.setLimitHeaders(limits, null);
        }
    }

    private String replaceLimitVariables(String limit) {
        String result = limit;
        if (result.contains(WORKSPACE_ID_PLACEHOLDER)) {
            result = result.replace(WORKSPACE_ID_PLACEHOLDER, requestContext.get().getWorkspaceId());
        }
        if (result.contains(API_KEY_PLACEHOLDER)) {
            result = result.replace(API_KEY_PLACEHOLDER, rateLimitEnforcer.apiKeyDigest());
        }
        if (result.contains(CLIENT_IP_PLACEHOLDER)) {
            result = result.replace(CLIENT_IP_PLACEHOLDER, getClientIp());
        }
        return result;
    }

    private String getBucketName(String limit) {
        return limit
                .replace(WORKSPACE_ID_PLACEHOLDER, "")
                .replace(API_KEY_PLACEHOLDER, "")
                .replace(CLIENT_IP_PLACEHOLDER, "");
    }

    /**
     * Source IP for per-IP throttling on unauthenticated endpoints. The fronting nginx appends to X-Forwarded-For
     * ($proxy_add_x_forwarded_for), so the right-most hop is the address nginx actually observed and is not
     * client-spoofable; the left-most hops are attacker-controlled and must not key the bucket. Falls back to the
     * direct remote address when the header is absent.
     */
    private String getClientIp() {
        HttpServletRequest request = httpRequest.get();
        if (request == null) {
            return StringUtils.EMPTY;
        }
        String forwarded = request.getHeader(HttpHeaders.X_FORWARDED_FOR);
        if (StringUtils.isNotBlank(forwarded)) {
            String[] hops = forwarded.split(",");
            if (hops.length > 0) {
                String clientIp = hops[hops.length - 1].strip();
                if (StringUtils.isNotBlank(clientIp)) {
                    return clientIp;
                }
            }
        }
        return request.getRemoteAddr();
    }

    private boolean containsPlacedHolder(String limit) {
        return limit.contains("{") && limit.contains("}");
    }

    private Object getParameters(MethodInvocation method) {

        for (int i = 0; i < method.getArguments().length; i++) {
            if (method.getMethod().getParameters()[i].isAnnotationPresent(RequestBody.class)) {
                return method.getArguments()[i];
            }
        }

        return null;
    }

    /**
     * Extracts the HTTP route from the method invocation by combining class-level and method-level @Path annotations.
     *
     * @param invocation the method invocation
     * @return the HTTP route path, or "unknown" if no @Path annotation is found
     */
    private String extractHttpRoute(MethodInvocation invocation) {
        try {
            Method method = invocation.getMethod();
            Class<?> declaringClass = method.getDeclaringClass();

            // Get class-level @Path annotation
            String classPath = "";
            Path classPathAnnotation = declaringClass.getAnnotation(Path.class);
            if (classPathAnnotation != null) {
                classPath = classPathAnnotation.value();
            }

            // Get method-level @Path annotation
            String methodPath = "";
            Path methodPathAnnotation = method.getAnnotation(Path.class);
            if (methodPathAnnotation != null) {
                methodPath = methodPathAnnotation.value();
            }

            // Combine class and method paths with proper "/" separator
            String fullPath;
            if (classPath.isEmpty()) {
                fullPath = methodPath;
            } else if (methodPath.isEmpty()) {
                fullPath = classPath;
            } else {
                // Ensure proper "/" separator between class and method paths
                String separator = classPath.endsWith("/") || methodPath.startsWith("/") ? "" : "/";
                fullPath = classPath + separator + methodPath;
            }

            // Return the route or "unknown" if no path is found
            return fullPath.isEmpty() ? "unknown" : fullPath;

        } catch (Exception exception) {
            log.warn("Failed to extract HTTP route from method invocation", exception);
            return "unknown";
        }
    }

    /**
     * Extracts the HTTP method from the method invocation by checking JAX-RS HTTP method annotations.
     *
     * @param invocation the method invocation
     * @return the HTTP method (GET, POST, PUT, DELETE, etc.), or "unknown" if no HTTP method annotation is found
     */
    private String extractHttpMethod(MethodInvocation invocation) {
        try {
            Method method = invocation.getMethod();

            // Check for JAX-RS HTTP method annotations
            return Arrays.stream(method.getAnnotations())
                    .map(Annotation::annotationType)
                    .map(t -> t.getAnnotation(HttpMethod.class)) // meta-annotation on @GET/@POST/...
                    .filter(Objects::nonNull)
                    .map(HttpMethod::value) // e.g., "GET"
                    .findFirst()
                    .orElse("unknown");

        } catch (Exception exception) {
            log.warn("Failed to extract HTTP method from method invocation", exception);
            return "unknown";
        }
    }
}
