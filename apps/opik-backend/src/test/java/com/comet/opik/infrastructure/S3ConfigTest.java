package com.comet.opik.infrastructure;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class S3ConfigTest {

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    private static S3Config config(boolean isMinIO, ObjectStorageProvider provider, ObjectStorageTransferMode mode,
            String s3Url) {
        var config = new S3Config();
        config.setS3Region("region-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(10)));
        config.setS3BucketName("bucket-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(10)));
        config.setMinIO(isMinIO);
        config.setObjectStorageProvider(provider);
        config.setObjectStorageTransferMode(mode);
        config.setS3Url(s3Url);
        return config;
    }

    /** The black-box suites can't cover this one: it needs a real AWS endpoint. */
    @Test
    void flagOffAloneResolvesToAwsAndDirect() {
        var config = config(false, null, null,
                "http://host-%s:9000".formatted(RandomStringUtils.secure().nextAlphanumeric(10)));

        assertThat(config.provider()).isEqualTo(ObjectStorageProvider.AWS);
        assertThat(config.transferMode()).isEqualTo(ObjectStorageTransferMode.DIRECT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://minio:9000", "https://storage.googleapis.com", "HTTPS://storage.example.com:9000/",
            "http://opik_minio:9000"})
    void s3CompatibleAcceptsAbsoluteUrl(String s3Url) {
        var config = config(false, ObjectStorageProvider.S3_COMPATIBLE, ObjectStorageTransferMode.DIRECT, s3Url);

        assertThat(VALIDATOR.validate(config)).isEmpty();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "storage.googleapis.com", "minio:9000", "ftp://minio:9000", "http://",
            "http://bad host", "https://storage.example.com ", " http://minio:9000"})
    void s3CompatibleRejectsInvalidUrl(String s3Url) {
        assertInvalidUrl(
                config(false, ObjectStorageProvider.S3_COMPATIBLE, ObjectStorageTransferMode.DIRECT, s3Url));
    }

    @Test
    void derivedS3CompatibleRejectsInvalidUrl() {
        assertInvalidUrl(config(true, null, null, "storage.googleapis.com"));
    }

    private static void assertInvalidUrl(S3Config config) {
        assertThat(VALIDATOR.validate(config))
                .extracting(violation -> violation.getPropertyPath().toString(), violation -> violation.getMessage())
                .containsExactly(tuple("s3UrlValidForProvider",
                        "s3Url (S3_URL) must be an absolute http or https URL when the object storage provider is s3-compatible"));
    }

    @ParameterizedTest
    @CsvSource(ignoreLeadingAndTrailingWhitespace = false, value = {"aws,AWS", "s3-compatible,S3_COMPATIBLE",
            " S3-Compatible ,S3_COMPATIBLE"})
    void providerFromValue(String value, ObjectStorageProvider expected) {
        assertThat(ObjectStorageProvider.fromValue(value)).isEqualTo(expected);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "minio"})
    void providerFromUnknownValue(String value) {
        assertThat(ObjectStorageProvider.findByValue(value)).isEmpty();
        assertThatThrownBy(() -> ObjectStorageProvider.fromValue(value))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Unknown object storage provider, expected one of 'aws', 's3-compatible', value '%s'"
                        .formatted(value));
    }

    @ParameterizedTest
    @CsvSource(ignoreLeadingAndTrailingWhitespace = false, value = {"direct,DIRECT", "proxy,PROXY", " Proxy ,PROXY"})
    void transferModeFromValue(String value, ObjectStorageTransferMode expected) {
        assertThat(ObjectStorageTransferMode.fromValue(value)).isEqualTo(expected);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "presigned"})
    void transferModeFromUnknownValue(String value) {
        assertThat(ObjectStorageTransferMode.findByValue(value)).isEmpty();
        assertThatThrownBy(() -> ObjectStorageTransferMode.fromValue(value))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Unknown object storage transfer mode, expected one of 'direct', 'proxy', value '%s'"
                        .formatted(value));
    }
}
