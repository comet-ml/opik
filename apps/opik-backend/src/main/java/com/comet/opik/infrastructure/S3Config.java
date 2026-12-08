package com.comet.opik.infrastructure;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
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
     * Deprecated: only read when {@link #objectStorageProvider} or {@link #objectStorageTransferMode} is unset.
     * {@code true} means s3-compatible + proxy, {@code false} means aws + direct.
     */
    @Valid @JsonProperty
    private boolean isMinIO;

    @Valid @JsonProperty
    private ObjectStorageProvider objectStorageProvider;

    @Valid @JsonProperty
    private ObjectStorageTransferMode objectStorageTransferMode;

    /** The configured provider, or the one {@code isMinIO} implies when it is unset. */
    public ObjectStorageProvider provider() {
        if (objectStorageProvider != null) {
            return objectStorageProvider;
        }
        return isMinIO ? ObjectStorageProvider.S3_COMPATIBLE : ObjectStorageProvider.AWS;
    }

    /** The configured transfer mode, or the one {@code isMinIO} implies when it is unset. */
    public ObjectStorageTransferMode transferMode() {
        if (objectStorageTransferMode != null) {
            return objectStorageTransferMode;
        }
        return isMinIO ? ObjectStorageTransferMode.PROXY : ObjectStorageTransferMode.DIRECT;
    }

    @JsonIgnore
    public boolean isProxyTransfer() {
        return transferMode() == ObjectStorageTransferMode.PROXY;
    }

    /** True when either setting still falls back to the deprecated {@code isMinIO}. */
    @JsonIgnore
    public boolean isDerivedFromMinIOFlag() {
        return objectStorageProvider == null || objectStorageTransferMode == null;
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
            URI uri = URI.create(s3Url.trim());
            return StringUtils.equalsAnyIgnoreCase(uri.getScheme(), "http", "https")
                    && StringUtils.isNotBlank(uri.getHost());
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }
}
