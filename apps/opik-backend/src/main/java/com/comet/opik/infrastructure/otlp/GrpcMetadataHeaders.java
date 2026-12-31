package com.comet.opik.infrastructure.otlp;

import io.grpc.Metadata;
import jakarta.ws.rs.core.Cookie;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import lombok.NonNull;
import org.glassfish.jersey.internal.util.collection.StringKeyIgnoreCaseMultivaluedMap;

import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The ASCII metadata of a gRPC call as the {@link HttpHeaders} the auth path reads. Names match case-insensitively,
 * as HTTP headers do in Jersey, so the lowercase gRPC keys {@code authorization}, {@code comet-workspace} and
 * {@code projectname} answer to the names the HTTP endpoint reads. Binary ({@code -bin}) keys are left out, and a gRPC
 * call carries no cookies.
 */
class GrpcMetadataHeaders implements HttpHeaders {

    private final MultivaluedMap<String, String> headers;

    GrpcMetadataHeaders(@NonNull Metadata metadata) {
        var map = new StringKeyIgnoreCaseMultivaluedMap<String>();
        metadata.keys().stream()
                .filter(key -> !key.endsWith(Metadata.BINARY_HEADER_SUFFIX))
                .forEach(key -> {
                    Iterable<String> values = metadata.getAll(Metadata.Key.of(key, Metadata.ASCII_STRING_MARSHALLER));
                    if (values != null) {
                        values.forEach(value -> map.add(key, value));
                    }
                });
        this.headers = map;
    }

    @Override
    public List<String> getRequestHeader(String name) {
        return headers.get(name);
    }

    @Override
    public String getHeaderString(String name) {
        List<String> values = headers.get(name);
        return values == null ? null : String.join(",", values);
    }

    @Override
    public MultivaluedMap<String, String> getRequestHeaders() {
        return headers;
    }

    @Override
    public List<MediaType> getAcceptableMediaTypes() {
        return List.of(MediaType.WILDCARD_TYPE);
    }

    @Override
    public List<Locale> getAcceptableLanguages() {
        return List.of();
    }

    @Override
    public MediaType getMediaType() {
        return null;
    }

    @Override
    public Locale getLanguage() {
        return null;
    }

    @Override
    public Map<String, Cookie> getCookies() {
        return Map.of();
    }

    @Override
    public Date getDate() {
        return null;
    }

    @Override
    public int getLength() {
        return -1;
    }
}
