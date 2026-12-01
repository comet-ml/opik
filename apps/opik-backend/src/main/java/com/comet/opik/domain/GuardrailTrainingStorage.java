package com.comet.opik.domain;

import com.comet.opik.domain.attachment.FileService;
import com.comet.opik.infrastructure.GuardrailsTrainingConfig;
import com.comet.opik.infrastructure.S3Config;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.util.Set;
import java.util.UUID;

/**
 * The files of a guardrail training run in this deployment's storage, at keys derived from the run's workspace and id
 * under {@code guardrailsTraining.storagePrefix}: the dataset this side writes before the submit, and the folder the
 * trainer writes the adapter to, which this side never reads. Both are named to opik-inference as {@code s3://} URIs in
 * {@code s3Config}'s bucket.
 */
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class GuardrailTrainingStorage {

    static final String DATASET_FILE = "train.jsonl";
    static final String DATASET_CONTENT_TYPE = "application/x-ndjson";

    private final @NonNull FileService fileService;
    private final @NonNull @Config("s3Config") S3Config s3Config;
    private final @NonNull @Config("guardrailsTraining") GuardrailsTrainingConfig config;

    public String datasetKey(@NonNull String workspaceId, @NonNull UUID runId) {
        return "%s%s/datasets/%s/%s".formatted(config.storagePrefix(), workspaceId, runId, DATASET_FILE);
    }

    public String adapterPrefix(@NonNull String workspaceId, @NonNull UUID runId) {
        return "%s%s/adapters/%s/".formatted(config.storagePrefix(), workspaceId, runId);
    }

    public String datasetUri(@NonNull String workspaceId, @NonNull UUID runId) {
        return uri(datasetKey(workspaceId, runId));
    }

    public String outputUri(@NonNull String workspaceId, @NonNull UUID runId) {
        return uri(adapterPrefix(workspaceId, runId));
    }

    public void storeDataset(@NonNull String workspaceId, @NonNull UUID runId, byte @NonNull [] dataset) {
        fileService.upload(datasetKey(workspaceId, runId), dataset, DATASET_CONTENT_TYPE);
    }

    public void deleteDataset(@NonNull String workspaceId, @NonNull UUID runId) {
        fileService.deleteObjects(Set.of(datasetKey(workspaceId, runId)));
    }

    /** The run's dataset and whatever the trainer wrote under its adapter folder. */
    public void deleteRun(@NonNull String workspaceId, @NonNull UUID runId) {
        deleteDataset(workspaceId, runId);
        fileService.deleteByPrefix(adapterPrefix(workspaceId, runId));
    }

    private String uri(String key) {
        return "s3://%s/%s".formatted(s3Config.getS3BucketName(), key);
    }
}
