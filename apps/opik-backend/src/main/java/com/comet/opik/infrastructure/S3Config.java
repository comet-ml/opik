package com.comet.opik.infrastructure;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import lombok.AccessLevel;
import lombok.Data;
import lombok.Getter;
import org.apache.commons.lang3.StringUtils;

import java.net.URI;

@Data
public class S3Config {

    @Valid @JsonProperty
    @NotNull private String s3Region;

    @Valid @JsonProperty
    @NotNull private String s3BucketName;

    @Valid @JsonProperty
    private long preSignUrlTimeoutSec;

    @Valid @JsonProperty
    private String s3Url;

    /**
     * @deprecated only read when {@code objectStorageProvider} and {@code objectStorageTransferMode} are unset. Use
     *             {@link #provider()} and {@link #transferMode()}, which resolve that fallback.
     */
    @Deprecated
    @Valid @JsonProperty
    private boolean isMinIO;

    /** Null when unset. No getter, so callers go through {@link #provider()}. */
    @Getter(AccessLevel.NONE)
    @JsonProperty
    private ObjectStorageProvider objectStorageProvider;

    /** Null when unset. No getter, so callers go through {@link #transferMode()}. */
    @Getter(AccessLevel.NONE)
    @JsonProperty
    private ObjectStorageTransferMode objectStorageTransferMode;

    /** The object storage API to talk to: the explicit setting, or the one derived from the deprecated flag. */
    public ObjectStorageProvider provider() {
        if (objectStorageProvider != null) {
            return objectStorageProvider;
        }
        return isMinIO ? ObjectStorageProvider.S3_COMPATIBLE : ObjectStorageProvider.AWS;
    }

    /** How file bytes reach clients: the explicit setting, or the one derived from the deprecated flag. */
    public ObjectStorageTransferMode transferMode() {
        if (objectStorageTransferMode != null) {
            return objectStorageTransferMode;
        }
        return isMinIO ? ObjectStorageTransferMode.PROXY : ObjectStorageTransferMode.DIRECT;
    }

    /** True when the backend carries the bytes, false when clients use presigned URLs. */
    @JsonIgnore
    public boolean isProxyTransfer() {
        return transferMode() == ObjectStorageTransferMode.PROXY;
    }

    /** True when neither setting is set, so the deprecated flag decides both. */
    @JsonIgnore
    public boolean isDerivedFromMinIOFlag() {
        return objectStorageProvider == null && objectStorageTransferMode == null;
    }

    @JsonIgnore
    @AssertTrue(message = "objectStorageProvider (OBJECT_STORAGE_PROVIDER) and objectStorageTransferMode (OBJECT_STORAGE_TRANSFER_MODE) must be set together")
    public boolean isObjectStorageSettingsComplete() {
        return (objectStorageProvider == null) == (objectStorageTransferMode == null);
    }

    @JsonIgnore
    @AssertTrue(message = "s3Url (S3_URL) must be an absolute http or https URL when the object storage provider is s3-compatible")
    public boolean isS3UrlValidForProvider() {
        if (provider() != ObjectStorageProvider.S3_COMPATIBLE) {
            return true;
        }
        if (StringUtils.isBlank(s3Url)) {
            return false;
        }
        try {
            // The raw value is what the S3 client gets, so it is not trimmed here
            URI uri = URI.create(s3Url);
            return StringUtils.equalsAnyIgnoreCase(uri.getScheme(), "http", "https")
                    && StringUtils.isNotBlank(uri.getAuthority());
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }
}
