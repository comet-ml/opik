package com.comet.opik.api.resources.utils.resources;

import com.comet.opik.api.attachment.Attachment;
import com.comet.opik.api.attachment.AttachmentInfo;
import com.comet.opik.api.attachment.CompleteMultipartUploadRequest;
import com.comet.opik.api.attachment.DeleteAttachmentsRequest;
import com.comet.opik.api.attachment.EntityType;
import com.comet.opik.api.attachment.StartMultipartUploadRequest;
import com.comet.opik.api.attachment.StartMultipartUploadResponse;
import com.comet.opik.api.resources.utils.TestHttpClientUtils;
import com.comet.opik.api.resources.utils.TestUtils;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.apache.commons.io.IOUtils;
import ru.vyarus.dropwizard.guice.test.ClientSupport;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static org.assertj.core.api.Assertions.assertThat;

public class AttachmentResourceClient {
    private static final String RESOURCE_PATH = "%s/v1/private/attachment";

    private final ClientSupport client;
    private final Client externatClient;
    private final String baseURI;

    public AttachmentResourceClient(ClientSupport client) {
        this.client = client;
        this.externatClient = TestHttpClientUtils.client();
        this.baseURI = TestUtils.getBaseUrl(client);
    }

    public StartMultipartUploadResponse startMultiPartUpload(
            StartMultipartUploadRequest request, String apiKey, String workspaceName, int expectedStatus) {
        try (var actualResponse = client.target(RESOURCE_PATH.formatted(baseURI))
                .path("upload-start")
                .request()
                .accept(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(request))) {

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(expectedStatus);
            if (expectedStatus == 200) {
                return actualResponse.readEntity(StartMultipartUploadResponse.class);
            }

            return null;
        }
    }

    public void completeMultiPartUpload(
            CompleteMultipartUploadRequest request, String apiKey, String workspaceName, int expectedStatus) {
        try (var actualResponse = completeMultiPartUploadWithResponse(request, apiKey, workspaceName)) {
            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(expectedStatus);
        }
    }

    public Response completeMultiPartUploadWithResponse(
            CompleteMultipartUploadRequest request, String apiKey, String workspaceName) {
        return client.target(RESOURCE_PATH.formatted(baseURI))
                .path("upload-complete")
                .request()
                .accept(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(request));
    }

    public Attachment.AttachmentPage attachmentList(UUID projectId, EntityType entityType, UUID entityId, String path,
            String apiKey, String workspaceName, int expectedStatus) {
        try (var actualResponse = client.target(RESOURCE_PATH.formatted(baseURI))
                .path("list")
                .queryParam("path", path)
                .queryParam("project_id", projectId)
                .queryParam("entity_type", entityType.getValue())
                .queryParam("entity_id", entityId)
                .request()
                .accept(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .get()) {

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(expectedStatus);

            if (expectedStatus == 200) {
                return actualResponse.readEntity(Attachment.AttachmentPage.class);
            }

            return null;
        }
    }

    // The shared Jersey client would gzip an already encoded body a second time.
    public void uploadAttachmentGzip(AttachmentInfo attachmentInfo, byte[] gzipBody,
            String apiKey, String workspaceName, int expectedStatus) {
        uploadAttachment(attachmentInfo, HttpRequest.BodyPublishers.ofByteArray(gzipBody), "gzip", apiKey,
                workspaceName, expectedStatus);
    }

    // A stream has no known length, so it goes out chunked, without Content-Length.
    public void uploadAttachmentChunked(AttachmentInfo attachmentInfo, byte[] data,
            String apiKey, String workspaceName, int expectedStatus) {
        uploadAttachment(attachmentInfo,
                HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(data)), "identity", apiKey,
                workspaceName, expectedStatus);
    }

    private void uploadAttachment(AttachmentInfo attachmentInfo, HttpRequest.BodyPublisher body,
            String contentEncoding, String apiKey, String workspaceName, int expectedStatus) {
        var uri = client.target(RESOURCE_PATH.formatted(baseURI))
                .path("upload")
                .queryParam("file_name", attachmentInfo.fileName())
                .queryParam("project_name", attachmentInfo.projectName())
                .queryParam("mime_type", attachmentInfo.mimeType())
                .queryParam("entity_type", attachmentInfo.entityType().getValue())
                .queryParam("entity_id", attachmentInfo.entityId())
                .getUri();
        var request = HttpRequest.newBuilder(uri)
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_ENCODING, contentEncoding)
                .PUT(body)
                .build();
        try (var httpClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            var response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
            assertThat(response.statusCode()).isEqualTo(expectedStatus);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    public void uploadAttachment(AttachmentInfo attachmentInfo, byte[] data,
            String apiKey, String workspaceName, int expectedStatus) {
        try (var actualResponse = client.target(RESOURCE_PATH.formatted(baseURI))
                .path("upload")
                .queryParam("file_name", attachmentInfo.fileName())
                .queryParam("project_name", attachmentInfo.projectName())
                .queryParam("mime_type", attachmentInfo.mimeType())
                .queryParam("entity_type", attachmentInfo.entityType().getValue())
                .queryParam("entity_id", attachmentInfo.entityId())
                .request()
                .accept(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .put(Entity.entity(data, MediaType.APPLICATION_OCTET_STREAM))) {

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(expectedStatus);
        }
    }

    public void downloadAttachment(String fileName, UUID projectId, String mimeType, EntityType entityType,
            UUID entityId,
            String apiKey, String workspaceName, int expectedStatus) {
        try (var actualResponse = client.target(RESOURCE_PATH.formatted(baseURI))
                .path("download")
                .queryParam("file_name", fileName)
                .queryParam("container_id", projectId)
                .queryParam("mime_type", mimeType)
                .queryParam("entity_type", entityType.getValue())
                .queryParam("entity_id", entityId)
                .request()
                .accept(mimeType)
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .get()) {

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(expectedStatus);
        }
    }

    public void deleteAttachments(
            DeleteAttachmentsRequest request, String apiKey, String workspaceName, int expectedStatus) {
        try (var actualResponse = client.target(RESOURCE_PATH.formatted(baseURI))
                .path("delete")
                .request()
                .accept(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(request))) {

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(expectedStatus);
        }
    }

    public void uploadFile(StartMultipartUploadResponse startUploadResponse, byte[] data, String apiKey,
            String workspaceName) {
        try (var response = externatClient.target(startUploadResponse.preSignUrls().getFirst())
                .request()
                .accept(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .put(Entity.entity(data, "*/*"))) {
            assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(204);
        }
    }

    public String uploadFileExternal(String url, byte[] data) {
        try (var response = externatClient.target(url)
                .request()
                .accept(MediaType.APPLICATION_JSON_TYPE)
                .put(Entity.entity(data, "*/*"))) {
            return response.getHeaders().get("ETag").getFirst().toString();
        }
    }

    public byte[] downloadFile(String url, String apiKey, int expectedStatus) throws IOException {
        try (var response = externatClient.target(url)
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .get()) {
            assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(expectedStatus);

            if (expectedStatus == 200) {
                InputStream inputStream = response.readEntity(InputStream.class);

                return IOUtils.toByteArray(inputStream);
            }

            return null;
        }
    }

    public byte[] downloadFileExternal(String url, int expectedStatus) throws IOException {
        try (var response = externatClient.target(url)
                .request()
                .get()) {
            assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(expectedStatus);

            if (expectedStatus == 200) {
                InputStream inputStream = response.readEntity(InputStream.class);

                return IOUtils.toByteArray(inputStream);
            }

            return null;
        }
    }
}
