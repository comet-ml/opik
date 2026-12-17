package com.comet.opik.infrastructure.otel;

import com.comet.opik.infrastructure.JacksonConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.metrics.IngestionSizeGuardMetrics;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.Message;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import jakarta.ws.rs.ext.MessageBodyReader;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.input.BoundedInputStream;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.io.IOException;
import java.io.InputStream;
import java.lang.annotation.Annotation;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Type;

/**
 * Parses an OTLP protobuf body, bounded by {@code jacksonConfig.maxDocumentLength} like every JSON ingestion body,
 * including {@code /v1/private/traces/batch}. The bound applies to the inflated bytes, so it also covers a gzip body,
 * whose Content-Length Jetty drops while inflating and {@code RequestSizeLimitFilter} therefore never checks.
 * Guicey installs it by type, so it carries no JAX-RS {@code @Provider}, which would clash with the injected one.
 */
@Slf4j
@Consumes("application/x-protobuf")
public class OtelProtobufMessageBodyReader<T extends Message> implements MessageBodyReader<T> {

    private final JacksonConfig jacksonConfig;
    private final IngestionSizeGuardMetrics sizeGuardMetrics;
    private final Provider<RequestContext> requestContext;
    private final Provider<UriInfo> uriInfo;

    @Inject
    public OtelProtobufMessageBodyReader(@Config JacksonConfig jacksonConfig,
            IngestionSizeGuardMetrics sizeGuardMetrics, Provider<RequestContext> requestContext,
            Provider<UriInfo> uriInfo) {
        this.jacksonConfig = jacksonConfig;
        this.sizeGuardMetrics = sizeGuardMetrics;
        this.requestContext = requestContext;
        this.uriInfo = uriInfo;
    }

    /** Thrown on a read past the cap: telling it apart from a malformed body is the point of the cap. */
    private static final class OverTheCap extends IOException {
    }

    @Override
    public boolean isReadable(Class<?> type, Type genericType,
            Annotation[] annotations, MediaType mediaType) {
        return Message.class.isAssignableFrom(type);
    }

    @Override
    public T readFrom(Class<T> type, Type genericType, Annotation[] annotations,
            MediaType mediaType, MultivaluedMap<String, String> httpHeaders,
            InputStream entityStream) throws IOException {
        try {
            // Find the `parseFrom(InputStream)` method in the Protobuf class
            Method parseFrom = type.getMethod("parseFrom", InputStream.class);
            return (T) parseFrom.invoke(null, capped(entityStream));
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof OverTheCap) {
                throw tooLarge();
            }
            // A body that is not valid protobuf is the client's error: answer 400 so exporters don't retry it.
            if (e.getCause() instanceof InvalidProtocolBufferException invalid) {
                throw new BadRequestException(
                        "Invalid Protobuf message, error: '%s'".formatted(invalid.getMessage()), invalid);
            }
            throw new IOException("Failed to parse Protobuf message", e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IOException("Failed to parse Protobuf message", e);
        }
    }

    private InputStream capped(InputStream entityStream) throws IOException {
        long maxDocumentLength = jacksonConfig.getMaxDocumentLength();
        if (maxDocumentLength <= 0) {
            return entityStream;
        }
        return BoundedInputStream.builder()
                .setInputStream(entityStream)
                // One byte over: the stream fails only on a read past the cap, so a body of exactly the cap passes.
                .setMaxCount(maxDocumentLength + 1)
                .setPropagateClose(false)
                .setOnMaxCount((max, count) -> {
                    throw new OverTheCap();
                })
                .get();
    }

    private ClientErrorException tooLarge() {
        log.info("Rejecting a protobuf body exceeding the maxDocumentLength limit of bytes '{}'",
                jacksonConfig.getMaxDocumentLength());
        sizeGuardMetrics.recordProtobufDocumentLengthRejection(uriInfo.get(), requestContext);
        return new ClientErrorException(IngestionSizeGuardMetrics.PAYLOAD_TOO_LARGE_MESSAGE,
                Response.Status.REQUEST_ENTITY_TOO_LARGE);
    }
}
