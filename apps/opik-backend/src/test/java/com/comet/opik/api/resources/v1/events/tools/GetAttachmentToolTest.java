package com.comet.opik.api.resources.v1.events.tools;

import com.comet.opik.api.attachment.AttachmentInfo;
import com.comet.opik.api.attachment.EntityType;
import com.comet.opik.domain.attachment.AttachmentService;
import com.comet.opik.infrastructure.OnlineScoringConfig;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.S3Config;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import reactor.core.publisher.Mono;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GetAttachmentToolTest {

    private static final String WORKSPACE_ID = "ws-" + RandomStringUtils.secure().nextAlphanumeric(8);
    private static final String USER = "user-" + RandomStringUtils.secure().nextAlphanumeric(8);
    private static final String IMAGE_FILE_NAME = "img-" + RandomStringUtils.secure().nextAlphanumeric(8) + ".png";
    private static final String PDF_FILE_NAME = "doc-" + RandomStringUtils.secure().nextAlphanumeric(8) + ".pdf";

    @Mock
    private AttachmentService attachmentService;
    @Mock
    private OpikConfiguration config;
    @Mock
    private S3Config s3Config;

    private GetAttachmentTool tool;
    private TraceToolContext ctx;
    private UUID traceId;
    private UUID projectId;

    @BeforeEach
    void setUp() {
        tool = new GetAttachmentTool(attachmentService, config);
        traceId = UUID.randomUUID();
        projectId = UUID.randomUUID();
        // The project id is carried on the eval context, so the tool never fetches the entity.
        ctx = TraceToolContext.forThread(WORKSPACE_ID, USER, projectId);
        when(config.getS3Config()).thenReturn(s3Config);
        when(config.getOnlineScoring()).thenReturn(new OnlineScoringConfig());
    }

    private AttachmentInfo attachment(String fileName, String mimeType) {
        return AttachmentInfo.builder()
                .fileName(fileName)
                .entityType(EntityType.TRACE)
                .entityId(traceId)
                .containerId(projectId)
                .mimeType(mimeType)
                .fileSize(1024L)
                .build();
    }

    private String run(String arguments) {
        return tool.execute(arguments, ctx).block();
    }

    @Test
    void fetchImageInProxyModeStagesBase64AndConfirms() {
        when(s3Config.isProxyTransfer()).thenReturn(true);
        when(attachmentService.getAttachmentInfoByEntity(any(), any(), any()))
                .thenReturn(Mono.just(List.of(attachment(IMAGE_FILE_NAME, "image/png"))));
        byte[] bytes = {1, 2, 3, 4};
        when(attachmentService.downloadAttachment(any(), eq(WORKSPACE_ID)))
                .thenReturn((InputStream) new ByteArrayInputStream(bytes));

        String result = run(
                "{\"type\":\"trace\",\"id\":\"%s\",\"file_name\":\"%s\"}".formatted(traceId, IMAGE_FILE_NAME));

        assertThat(result).contains("\"loaded\":true").contains("\"image\"");
        assertThat(ctx.hasPendingMedia()).isTrue();
        List<MediaPayload> media = ctx.drainPendingMedia();
        assertThat(media).hasSize(1);
        assertThat(media.get(0).category()).isEqualTo(MediaCategory.IMAGE);
        assertThat(media.get(0).base64Data()).isEqualTo(Base64.getEncoder().encodeToString(bytes));
        assertThat(media.get(0).url()).isNull();
    }

    @Test
    void fetchImageInDirectModeStagesPresignedUrl() {
        // Use a non-default TTL to verify the configured value is forwarded, not a hardcoded literal.
        int customTtlSeconds = 60;
        OnlineScoringConfig onlineScoringConfig = new OnlineScoringConfig();
        onlineScoringConfig.setAgenticToolsS3PresignTtlSeconds(customTtlSeconds);
        when(config.getOnlineScoring()).thenReturn(onlineScoringConfig);

        String presignedUrl = "https://s3.example/" + RandomStringUtils.secure().nextAlphanumeric(12) + "?sig="
                + RandomStringUtils.secure().nextAlphanumeric(16);
        when(s3Config.isProxyTransfer()).thenReturn(false);
        when(attachmentService.getAttachmentInfoByEntity(any(), any(), any()))
                .thenReturn(Mono.just(List.of(attachment(IMAGE_FILE_NAME, "image/png"))));
        when(attachmentService.presignDownloadUrl(any(), eq(WORKSPACE_ID), eq(Duration.ofSeconds(customTtlSeconds))))
                .thenReturn(presignedUrl);

        String result = run(
                "{\"type\":\"trace\",\"id\":\"%s\",\"file_name\":\"%s\"}".formatted(traceId, IMAGE_FILE_NAME));

        assertThat(result).contains("\"loaded\":true");
        List<MediaPayload> media = ctx.drainPendingMedia();
        assertThat(media).hasSize(1);
        assertThat(media.get(0).url()).isEqualTo(presignedUrl);
        assertThat(media.get(0).base64Data()).isNull();
    }

    @Test
    void fetchUnknownFileNameReturnsError() {
        when(attachmentService.getAttachmentInfoByEntity(any(), any(), any()))
                .thenReturn(Mono.just(List.of(attachment(IMAGE_FILE_NAME, "image/png"))));
        String unknownName = "other-" + IMAGE_FILE_NAME;

        String result = run("{\"type\":\"trace\",\"id\":\"%s\",\"file_name\":\"%s\"}".formatted(traceId, unknownName));

        assertThat(result).contains("error").contains("No attachment named '" + unknownName + "'");
        assertThat(ctx.hasPendingMedia()).isFalse();
    }

    @Test
    void fetchNonViewableMimeIsDeclined() {
        when(attachmentService.getAttachmentInfoByEntity(any(), any(), any()))
                .thenReturn(Mono.just(List.of(attachment(PDF_FILE_NAME, "application/pdf"))));

        String result = run(
                "{\"type\":\"trace\",\"id\":\"%s\",\"file_name\":\"%s\"}".formatted(traceId, PDF_FILE_NAME));

        assertThat(result).contains("error").contains("not a viewable");
        assertThat(ctx.hasPendingMedia()).isFalse();
    }

    @Test
    void unsupportedTypeReturnsError() {
        String result = run("{\"type\":\"dataset\",\"id\":\"%s\"}".formatted(traceId));

        assertThat(result).contains("error").contains("only type=trace or type=span");
    }

    @Test
    void invalidUuidReturnsError() {
        String result = run(
                "{\"type\":\"trace\",\"id\":\"not-a-uuid\",\"file_name\":\"%s\"}".formatted(IMAGE_FILE_NAME));

        assertThat(result).contains("error").contains("Invalid id format");
    }

    @Test
    void missingTypeReturnsError() {
        String result = run("{\"id\":\"%s\",\"file_name\":\"%s\"}".formatted(traceId, IMAGE_FILE_NAME));

        assertThat(result).contains("error").contains("Missing required argument: type");
    }

    @Test
    void missingFileNameReturnsError() {
        String result = run("{\"type\":\"trace\",\"id\":\"%s\"}".formatted(traceId));

        assertThat(result).contains("error").contains("Missing required argument: file_name");
    }

    // Size-cap tests (DEFAULT_MAX_INJECTED_BYTES = 50 MB)

    @Test
    void fetchInProxyModeRejectWhenSizeCapExceeded() {
        when(s3Config.isProxyTransfer()).thenReturn(true);
        long overLimit = TraceToolContext.DEFAULT_MAX_INJECTED_BYTES + 1;
        AttachmentInfo bigAttachment = AttachmentInfo.builder()
                .fileName(IMAGE_FILE_NAME)
                .entityType(EntityType.TRACE)
                .entityId(traceId)
                .containerId(projectId)
                .mimeType("image/png")
                .fileSize(overLimit)
                .build();
        when(attachmentService.getAttachmentInfoByEntity(any(), any(), any()))
                .thenReturn(Mono.just(List.of(bigAttachment)));

        String result = run(
                "{\"type\":\"trace\",\"id\":\"%s\",\"file_name\":\"%s\"}".formatted(traceId, IMAGE_FILE_NAME));

        assertThat(result).contains("error").contains("size limit");
        assertThat(ctx.hasPendingMedia()).isFalse();
    }

    @Test
    void fetchInDirectModeRejectWhenSizeCapExceeded() {
        when(s3Config.isProxyTransfer()).thenReturn(false);
        long overLimit = TraceToolContext.DEFAULT_MAX_INJECTED_BYTES + 1;
        AttachmentInfo bigAttachment = AttachmentInfo.builder()
                .fileName(IMAGE_FILE_NAME)
                .entityType(EntityType.TRACE)
                .entityId(traceId)
                .containerId(projectId)
                .mimeType("image/png")
                .fileSize(overLimit)
                .build();
        when(attachmentService.getAttachmentInfoByEntity(any(), any(), any()))
                .thenReturn(Mono.just(List.of(bigAttachment)));

        String result = run(
                "{\"type\":\"trace\",\"id\":\"%s\",\"file_name\":\"%s\"}".formatted(traceId, IMAGE_FILE_NAME));

        assertThat(result).contains("error").contains("size limit");
        assertThat(ctx.hasPendingMedia()).isFalse();
    }

    @Test
    void fetchInProxyModeRejectSecondAttachmentThatPushesOverCap() {
        // Use an explicit small cap so two tiny files can exercise accumulation without large allocations.
        // Cap = 100 bytes. First: fileSize=40 → base64EstimatedSize=(40*4+2)/3=54 ≤ 100 → passes.
        // After staging actual base64 of 4 raw bytes (= 8 chars) injectedBytes becomes 8.
        // Second: fileSize=70 → base64EstimatedSize=(70*4+2)/3=94; 8+94=102 > 100 → rejected.
        long capBytes = 100;
        ctx = TraceToolContext.forThread(WORKSPACE_ID, USER, projectId, capBytes);

        when(s3Config.isProxyTransfer()).thenReturn(true);

        byte[] firstRawBytes = new byte[4]; // 4 bytes → base64 is 8 chars
        AttachmentInfo firstInfo = AttachmentInfo.builder()
                .fileName(IMAGE_FILE_NAME)
                .entityType(EntityType.TRACE)
                .entityId(traceId)
                .containerId(projectId)
                .mimeType("image/png")
                .fileSize(40L)
                .build();
        when(attachmentService.getAttachmentInfoByEntity(any(), any(), any()))
                .thenReturn(Mono.just(List.of(firstInfo)));
        when(attachmentService.downloadAttachment(any(), eq(WORKSPACE_ID)))
                .thenReturn(new ByteArrayInputStream(firstRawBytes));

        String firstResult = run(
                "{\"type\":\"trace\",\"id\":\"%s\",\"file_name\":\"%s\"}".formatted(traceId, IMAGE_FILE_NAME));
        assertThat(firstResult).contains("\"loaded\":true");

        String secondFileName = "second-" + IMAGE_FILE_NAME;
        AttachmentInfo secondInfo = AttachmentInfo.builder()
                .fileName(secondFileName)
                .entityType(EntityType.TRACE)
                .entityId(traceId)
                .containerId(projectId)
                .mimeType("image/png")
                .fileSize(70L)
                .build();
        when(attachmentService.getAttachmentInfoByEntity(any(), any(), any()))
                .thenReturn(Mono.just(List.of(secondInfo)));

        String secondResult = run(
                "{\"type\":\"trace\",\"id\":\"%s\",\"file_name\":\"%s\"}".formatted(traceId, secondFileName));
        assertThat(secondResult).contains("error").contains("size limit");
    }
}
