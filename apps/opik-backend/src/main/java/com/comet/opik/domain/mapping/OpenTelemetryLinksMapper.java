package com.comet.opik.domain.mapping;

import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.opentelemetry.proto.trace.v1.Span;
import lombok.NonNull;
import lombok.experimental.UtilityClass;
import org.apache.commons.codec.binary.Hex;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;

import java.util.List;

/**
 * Maps the links of an OpenTelemetry span into the span metadata. A link points to a span that is related to this one
 * without being its parent, often in another trace: for example the incoming trace of a request whose instrumentation
 * starts a new root span. Opik keeps the links as data; they don't change the parent or the trace of the span.
 */
@UtilityClass
public class OpenTelemetryLinksMapper {

    /**
     * Key used to store the links array in metadata.
     */
    public static final String METADATA_LINKS_KEY = "opentelemetry.links";

    /**
     * Key used to store the linked trace id, as lowercase hex, in a link node.
     */
    public static final String LINK_TRACE_ID_KEY = "trace_id";

    /**
     * Key used to store the linked span id, as lowercase hex, in a link node.
     */
    public static final String LINK_SPAN_ID_KEY = "span_id";

    /**
     * Key used to store the W3C trace state of the link in a link node, when it has one.
     */
    public static final String LINK_TRACE_STATE_KEY = "trace_state";

    /**
     * Key used to store the link attributes in a link node, when it has any.
     */
    public static final String LINK_ATTRIBUTES_KEY = "attributes";

    /**
     * Adds the span links to the metadata object, in the order the span lists them.
     *
     * @param links    the links of the otel span
     * @param metadata the metadata object where the links will be added
     */
    public static void processLinks(List<Span.Link> links, @NonNull ObjectNode metadata) {
        if (CollectionUtils.isEmpty(links)) {
            return;
        }

        var linksArray = JsonUtils.createArrayNode();
        for (var link : links) {
            var linkNode = JsonUtils.createObjectNode();
            linkNode.put(LINK_TRACE_ID_KEY, Hex.encodeHexString(link.getTraceId().toByteArray()));
            linkNode.put(LINK_SPAN_ID_KEY, Hex.encodeHexString(link.getSpanId().toByteArray()));
            if (StringUtils.isNotEmpty(link.getTraceState())) {
                linkNode.put(LINK_TRACE_STATE_KEY, link.getTraceState());
            }
            if (!link.getAttributesList().isEmpty()) {
                var linkAttributes = JsonUtils.createObjectNode();
                link.getAttributesList().forEach(attribute -> OpenTelemetryMappingUtils.extractToJsonColumn(
                        linkAttributes, attribute.getKey(), attribute.getValue()));
                linkNode.set(LINK_ATTRIBUTES_KEY, linkAttributes);
            }
            linksArray.add(linkNode);
        }
        metadata.set(METADATA_LINKS_KEY, linksArray);
    }
}
