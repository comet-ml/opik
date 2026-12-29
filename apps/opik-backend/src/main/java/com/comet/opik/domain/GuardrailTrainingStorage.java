package com.comet.opik.domain;

import com.comet.opik.domain.attachment.FileService;
import com.comet.opik.infrastructure.GuardrailsTrainingConfig;
import com.comet.opik.infrastructure.S3Config;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.io.InputStream;
import java.util.Set;
import java.util.UUID;

/**
 * The dataset of a guardrail training run in this deployment's storage, at a key derived from the run's workspace and
 * id under {@code guardrailsTraining.storagePrefix}, in {@code guardrailsTraining.bucket} or {@code s3Config}'s when
 * none is set. It is written before the submit and read back by a retrain, by a member's download, and by an inline
 * submit; {@link #datasetUri} names it to opik-inference instead when the transport is the {@code s3://} one, which
 * is the only case the bucket has to be one opik-inference admits for this deployment. The adapter a run trains is
 * opik-inference's, in its own storage: nothing of it is here.
 */
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class GuardrailTrainingStorage {

    static final String DATASET_FILE = "train.jsonl";
    public static final String DATASET_CONTENT_TYPE = "application/x-ndjson";

    private final @NonNull FileService fileService;
    private final @NonNull @Config("s3Config") S3Config s3Config;
    private final @NonNull @Config("guardrailsTraining") GuardrailsTrainingConfig config;

    /** The bucket of the training files: the one opik-inference admits for this deployment, s3Config's when unset. */
    public String bucket() {
        return StringUtils.isBlank(config.bucket()) ? s3Config.getS3BucketName() : config.bucket();
    }

    public String datasetKey(@NonNull String workspaceId, @NonNull UUID runId) {
        return "%s%s/datasets/%s/%s".formatted(config.storagePrefix(), workspaceId, runId, DATASET_FILE);
    }

    public String datasetUri(@NonNull String workspaceId, @NonNull UUID runId) {
        return "s3://%s/%s".formatted(bucket(), datasetKey(workspaceId, runId));
    }

    public void storeDataset(@NonNull String workspaceId, @NonNull UUID runId, byte @NonNull [] dataset) {
        fileService.upload(bucket(), datasetKey(workspaceId, runId), dataset, DATASET_CONTENT_TYPE);
    }

    /** The stored file; the caller closes it. 404 when there is none. */
    public InputStream downloadDataset(@NonNull String workspaceId, @NonNull UUID runId) {
        return fileService.download(bucket(), datasetKey(workspaceId, runId));
    }

    public void deleteDataset(@NonNull String workspaceId, @NonNull UUID runId) {
        fileService.deleteObjects(bucket(), Set.of(datasetKey(workspaceId, runId)));
    }
}
