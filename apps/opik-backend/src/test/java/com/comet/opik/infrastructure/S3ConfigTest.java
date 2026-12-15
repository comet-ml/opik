package com.comet.opik.infrastructure;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("S3Config Test")
class S3ConfigTest {

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    private static S3Config config(boolean isMinIO, ObjectStorageProvider provider, ObjectStorageTransferMode mode,
            String s3Url) {
        var config = new S3Config();
        config.setS3Region("us-east-1");
        config.setS3BucketName("public");
        config.setMinIO(isMinIO);
        config.setObjectStorageProvider(provider);
        config.setObjectStorageTransferMode(mode);
        config.setS3Url(s3Url);
        return config;
    }

    static Stream<Arguments> resolvedSettings() {
        return Stream.of(
                // Unset settings fall back to the deprecated flag
                arguments(true, null, null, ObjectStorageProvider.S3_COMPATIBLE, ObjectStorageTransferMode.PROXY, true),
                arguments(false, null, null, ObjectStorageProvider.AWS, ObjectStorageTransferMode.DIRECT, true),
                // Explicit settings win over the flag
                arguments(false, ObjectStorageProvider.S3_COMPATIBLE, ObjectStorageTransferMode.DIRECT,
                        ObjectStorageProvider.S3_COMPATIBLE, ObjectStorageTransferMode.DIRECT, false),
                arguments(true, ObjectStorageProvider.AWS, ObjectStorageTransferMode.DIRECT,
                        ObjectStorageProvider.AWS, ObjectStorageTransferMode.DIRECT, false));
    }

    @ParameterizedTest
    @MethodSource
    @DisplayName("Provider and transfer mode: explicit settings, or derived from isMinIO")
    void resolvedSettings(boolean isMinIO, ObjectStorageProvider provider, ObjectStorageTransferMode mode,
            ObjectStorageProvider expectedProvider, ObjectStorageTransferMode expectedMode, boolean expectedDerived) {
        var config = config(isMinIO, provider, mode, "http://localhost:9001");

        assertThat(config.provider()).isEqualTo(expectedProvider);
        assertThat(config.transferMode()).isEqualTo(expectedMode);
        assertThat(config.isProxyTransfer()).isEqualTo(expectedMode == ObjectStorageTransferMode.PROXY);
        assertThat(config.isDerivedFromMinIOFlag()).isEqualTo(expectedDerived);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://minio:9000", "https://storage.googleapis.com", "HTTPS://storage.example.com:9000/",
            "http://opik_minio:9000"})
    @DisplayName("s3-compatible accepts an absolute http or https URL")
    void s3CompatibleAcceptsAbsoluteUrl(String s3Url) {
        var config = config(false, ObjectStorageProvider.S3_COMPATIBLE, ObjectStorageTransferMode.DIRECT, s3Url);

        assertThat(VALIDATOR.validate(config)).isEmpty();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "storage.googleapis.com", "minio:9000", "ftp://minio:9000", "http://",
            "http://bad host", "https://storage.example.com ", " http://minio:9000"})
    @DisplayName("s3-compatible rejects a missing URL or one without an http(s) scheme")
    void s3CompatibleRejectsInvalidUrl(String s3Url) {
        var config = config(false, ObjectStorageProvider.S3_COMPATIBLE, ObjectStorageTransferMode.DIRECT, s3Url);

        assertThat(VALIDATOR.validate(config))
                .singleElement()
                .satisfies(violation -> assertThat(violation.getMessage()).contains("S3_URL"));
    }

    @Test
    @DisplayName("The URL check also applies when s3-compatible is derived from isMinIO")
    void derivedS3CompatibleRejectsInvalidUrl() {
        var config = config(true, null, null, "storage.googleapis.com");

        assertThat(VALIDATOR.validate(config)).hasSize(1);
    }

    static Stream<Arguments> incompleteSettings() {
        return Stream.of(
                arguments(ObjectStorageProvider.AWS, null),
                arguments(null, ObjectStorageTransferMode.DIRECT));
    }

    @ParameterizedTest
    @MethodSource
    @DisplayName("Provider and transfer mode must be set together")
    void incompleteSettings(ObjectStorageProvider provider, ObjectStorageTransferMode mode) {
        var config = config(false, provider, mode, "http://localhost:9001");

        assertThat(VALIDATOR.validate(config))
                .singleElement()
                .satisfies(violation -> assertThat(violation.getMessage()).contains("must be set together"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"storage.googleapis.com", "http://localhost:9001"})
    @DisplayName("aws ignores s3Url")
    void awsIgnoresUrl(String s3Url) {
        var config = config(false, ObjectStorageProvider.AWS, ObjectStorageTransferMode.DIRECT, s3Url);

        assertThat(VALIDATOR.validate(config)).isEmpty();
    }

    @Test
    @DisplayName("Setting values are parsed case-insensitively, blank means unset")
    void parseValues() {
        assertThat(ObjectStorageProvider.fromString("aws")).isEqualTo(ObjectStorageProvider.AWS);
        assertThat(ObjectStorageProvider.fromString(" S3-Compatible ")).isEqualTo(ObjectStorageProvider.S3_COMPATIBLE);
        assertThat(ObjectStorageProvider.fromString("")).isNull();
        assertThat(ObjectStorageTransferMode.fromString("DIRECT")).isEqualTo(ObjectStorageTransferMode.DIRECT);
        assertThat(ObjectStorageTransferMode.fromString("proxy")).isEqualTo(ObjectStorageTransferMode.PROXY);
        assertThat(ObjectStorageTransferMode.fromString(null)).isNull();

        assertThatThrownBy(() -> ObjectStorageProvider.fromString("minio"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("aws, s3-compatible");
        assertThatThrownBy(() -> ObjectStorageTransferMode.fromString("presigned"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("direct, proxy");
    }
}
