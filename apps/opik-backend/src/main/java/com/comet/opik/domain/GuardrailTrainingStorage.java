package com.comet.opik.domain;

import com.comet.opik.domain.attachment.FileService;
import com.comet.opik.infrastructure.GuardrailsTrainingConfig;
import com.comet.opik.infrastructure.S3Config;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.io.InputStream;
import java.util.Set;
import java.util.UUID;

/**
 * The dataset of a guardrail training run in this deployment's storage, at a key derived from the run's workspace and
 * id under {@code guardrailsTraining.storagePrefix}, written before the submit and named to opik-inference as an
 * {@code s3://} URI in {@code s3Config}'s bucket. The adapter a run trains is written where opik-inference chooses,
 * never under a location this side names or reads.
 */
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class GuardrailTrainingStorage {

    static final String DATASET_FILE = "train.jsonl";
    public static final String DATASET_CONTENT_TYPE = "application/x-ndjson";

    private final @NonNull FileService fileService;
    private final @NonNull @Config("s3Config") S3Config s3Config;
    private final @NonNull @Config("guardrailsTraining") GuardrailsTrainingConfig config;

    public String datasetKey(@NonNull String workspaceId, @NonNull UUID runId) {
        return "%s%s/datasets/%s/%s".formatted(config.storagePrefix(), workspaceId, runId, DATASET_FILE);
    }

    public String datasetUri(@NonNull String workspaceId, @NonNull UUID runId) {
        return "s3://%s/%s".formatted(s3Config.getS3BucketName(), datasetKey(workspaceId, runId));
    }

    public void storeDataset(@NonNull String workspaceId, @NonNull UUID runId, byte @NonNull [] dataset) {
        fileService.upload(datasetKey(workspaceId, runId), dataset, DATASET_CONTENT_TYPE);
    }

    /** The stored file; the caller closes it. 404 when there is none. */
    public InputStream downloadDataset(@NonNull String workspaceId, @NonNull UUID runId) {
        return fileService.download(datasetKey(workspaceId, runId));
    }

    public void deleteDataset(@NonNull String workspaceId, @NonNull UUID runId) {
        fileService.deleteObjects(Set.of(datasetKey(workspaceId, runId)));
    }
}
