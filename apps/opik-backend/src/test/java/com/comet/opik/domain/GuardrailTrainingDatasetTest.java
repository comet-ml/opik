package com.comet.opik.domain;

import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.infrastructure.GuardrailsTrainingDatasetConfig;
import jakarta.ws.rs.BadRequestException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Guardrail Training Dataset")
class GuardrailTrainingDatasetTest {

    private static final GuardrailsTrainingDatasetConfig CONFIG = config(10, 20, 5_000, 5, 12_000);
    private static final GuardrailTrainingDataset DATASET = new GuardrailTrainingDataset(CONFIG);
    private static final long MAX_BYTES = CONFIG.getMaxFileSizeMb() * 1024L * 1024L;

    private static GuardrailsTrainingDatasetConfig config(int maxFileSizeMb, int minRows, int maxRows,
            int minRowsPerLabel, int maxTextLength) {
        var config = new GuardrailsTrainingDatasetConfig();
        config.setMaxFileSizeMb(maxFileSizeMb);
        config.setMinRows(minRows);
        config.setMaxRows(maxRows);
        config.setMinRowsPerLabel(minRowsPerLabel);
        config.setMaxTextLength(maxTextLength);
        return config;
    }

    private static InputStream lines(String... lines) {
        return new ByteArrayInputStream(String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
    }

    private static String rows(int count, String label) {
        return IntStream.range(0, count)
                .mapToObj(index -> "{\"text\": \"row %d\", \"label\": \"%s\"}".formatted(index, label))
                .collect(Collectors.joining("\n"));
    }

    @Test
    @DisplayName("Rows within the limits, blank lines skipped, are valid")
    void validateWhenValidPasses() {
        assertThatCode(() -> DATASET.read(lines(rows(5, "yes"), "", rows(15, "no"), "")))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("A byte-order mark at the start is not part of the first row; anywhere else it is")
    void validateWhenByteOrderMarkFirstSkipsIt() {
        assertThatCode(() -> DATASET.read(lines("\uFEFF" + rows(5, "yes"), rows(15, "no"))))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> DATASET.read(lines(rows(5, "yes"), rows(15, "no"),
                "\uFEFF{\"text\": \"t\", \"label\": \"no\"}")))
                .isInstanceOfSatisfying(BadRequestException.class,
                        exception -> assertThat(((ErrorMessage) exception.getResponse().getEntity()).errors())
                                .containsExactly(
                                        "Line 21: not valid JSON. Each line must be its own JSON object, for example {\"text\": \"...\", \"label\": \"yes\"}."));
    }

    @Test
    @DisplayName("Rows ended by a carriage return and a line feed are read as rows")
    void validateWhenWindowsLineEndsPasses() {
        var file = String.join("\r\n", rows(5, "yes"), rows(15, "no")).replace("\n", "\r\n");

        assertThatCode(() -> DATASET.read(new ByteArrayInputStream(file.getBytes(StandardCharsets.UTF_8))))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("A line longer than any valid row is a problem of its own, not read into a row")
    void validateWhenLineLongerThanAnyRowReportsIt() {
        // Twelve characters per escaped character of the longest text, and more: no row could be this long.
        var hugeLine = "x".repeat(12_000 * 12 + 2_000);

        assertThatThrownBy(() -> DATASET.read(lines(rows(5, "yes"), rows(15, "no"), hugeLine)))
                .isInstanceOfSatisfying(BadRequestException.class,
                        exception -> assertThat(((ErrorMessage) exception.getResponse().getEntity()).errors())
                                .containsExactly("Line 21: too long: \"text\" can be at most 12,000 characters."));
    }

    @Test
    @DisplayName("The configured limits are the ones checked, and the problems name them")
    void validateUsesTheConfiguredLimits() {
        var dataset = new GuardrailTrainingDataset(config(1, 2, 3, 2, 4));

        assertThatThrownBy(() -> dataset.read(lines(
                "{\"text\": \"abc\", \"label\": \"yes\"}",
                "{\"text\": \"abcd\", \"label\": \"yes\"}",
                "{\"text\": \"abcd\", \"label\": \"yes\"}",
                "{\"text\": \"abcd\", \"label\": \"no\"}",
                "{\"text\": \"abcde\", \"label\": \"no\"}")))
                .isInstanceOfSatisfying(BadRequestException.class,
                        exception -> assertThat(((ErrorMessage) exception.getResponse().getEntity()).errors())
                                .containsExactly(
                                        "The file has 4 valid rows; it needs 2 to 3.",
                                        "The file has 1 row labelled \"no\"; it needs at least 2 of each label.",
                                        "Line 5: \"text\" is longer than 4 characters."));
    }

    @Test
    @DisplayName("A file over 10 MB is refused for its size alone, read no further than the limit")
    void validateWhenTooLargeReportsOnlyTheSize() {
        var line = "{\"text\": \"a violating text\", \"label\": \"yes\"}\n".getBytes(StandardCharsets.UTF_8);
        // Endless rows, generated as read: the limit is what stops the reading.
        var endless = new InputStream() {
            private long position;

            @Override
            public int read() {
                return line[(int) (position++ % line.length)];
            }
        };

        assertThatThrownBy(() -> DATASET.read(endless))
                .isInstanceOfSatisfying(BadRequestException.class,
                        exception -> assertThat(((ErrorMessage) exception.getResponse().getEntity()).errors())
                                .containsExactly("The file is larger than 10 MB."));
    }

    @Test
    @DisplayName("A file over 10 MB that the limit cuts inside a character is still refused for its size alone")
    void validateWhenTooLargeAndCutInsideACharacterReportsOnlyTheSize() {
        // Two-byte characters in 64-byte lines: the limit, a multiple of 64, ends the read on a character's first byte.
        var line = ("é".repeat(31) + "\n\n").getBytes(StandardCharsets.UTF_8);
        assertThat(MAX_BYTES % line.length).isZero();
        var endless = new InputStream() {
            private long position;

            @Override
            public int read() {
                return line[(int) (position++ % line.length)] & 0xFF;
            }
        };

        assertThatThrownBy(() -> DATASET.read(endless))
                .isInstanceOfSatisfying(BadRequestException.class,
                        exception -> assertThat(((ErrorMessage) exception.getResponse().getEntity()).errors())
                                .containsExactly("The file is larger than 10 MB."));
    }

    @Test
    @DisplayName("A file that is not valid UTF-8 is refused for its encoding alone")
    void validateWhenNotUtf8ReportsTheEncoding() {
        var rows = (rows(5, "yes") + "\n" + rows(15, "no") + "\n").getBytes(StandardCharsets.UTF_8);
        var latin1 = "{\"text\": \"café\", \"label\": \"no\"}".getBytes(StandardCharsets.ISO_8859_1);
        var file = new byte[rows.length + latin1.length];
        System.arraycopy(rows, 0, file, 0, rows.length);
        System.arraycopy(latin1, 0, file, rows.length, latin1.length);

        assertThatThrownBy(() -> DATASET.read(new ByteArrayInputStream(file)))
                .isInstanceOfSatisfying(BadRequestException.class,
                        exception -> assertThat(((ErrorMessage) exception.getResponse().getEntity()).errors())
                                .containsExactly("The file is not UTF-8 text. Save it as UTF-8 and upload it again."));
    }

    @Test
    @DisplayName("A text's length is in characters, so 12,000 emoji fit and one more does not")
    void validateCountsTextLengthInCharacters() {
        var emoji = "\uD83D\uDE00";

        assertThatCode(() -> DATASET.read(lines(rows(5, "yes"), rows(15, "no"),
                "{\"text\": \"%s\", \"label\": \"no\"}".formatted(emoji.repeat(12_000)))))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> DATASET.read(lines(rows(5, "yes"), rows(15, "no"),
                "{\"text\": \"%s\", \"label\": \"no\"}".formatted(emoji.repeat(12_001)))))
                .isInstanceOfSatisfying(BadRequestException.class,
                        exception -> assertThat(((ErrorMessage) exception.getResponse().getEntity()).errors())
                                .containsExactly("Line 21: \"text\" is longer than 12,000 characters."));
    }

    @Test
    @DisplayName("Lines with problems are listed up to twenty, then only counted")
    void validateWhenManyProblemsListsTheFirstTwenty() {
        var badRows = IntStream.range(0, 25).mapToObj(index -> "not json").toArray(String[]::new);

        assertThatThrownBy(() -> DATASET.read(lines(rows(5, "yes"), rows(15, "no"),
                String.join("\n", badRows))))
                .isInstanceOfSatisfying(BadRequestException.class, exception -> {
                    var errors = ((ErrorMessage) exception.getResponse().getEntity()).errors();
                    assertThat(errors).hasSize(21);
                    assertThat(errors.getFirst()).isEqualTo(
                            "Line 21: not valid JSON. Each line must be its own JSON object, for example {\"text\": \"...\", \"label\": \"yes\"}.");
                    assertThat(errors.getLast()).isEqualTo("5 more lines have problems.");
                });
    }

    @Test
    @DisplayName("The file's own problems come before its lines'")
    void validateWhenFileAndLineProblemsListsTheFileFirst() {
        assertThatThrownBy(() -> DATASET.read(lines(rows(5, "yes"), "not json")))
                .isInstanceOfSatisfying(BadRequestException.class,
                        exception -> assertThat(((ErrorMessage) exception.getResponse().getEntity()).errors())
                                .containsExactly(
                                        "The file has 5 valid rows; it needs 20 to 5,000.",
                                        "The file has 0 rows labelled \"no\"; it needs at least 5 of each label.",
                                        "Line 6: not valid JSON. Each line must be its own JSON object, for example {\"text\": \"...\", \"label\": \"yes\"}."));
    }

    @Test
    @DisplayName("Valid JSON that is not an object is told apart from a line that is not JSON")
    void validateWhenJsonButNotAnObjectSaysSo() {
        assertThatThrownBy(() -> DATASET.read(lines(rows(5, "yes"), rows(15, "no"), "[\"a\", \"yes\"]")))
                .isInstanceOfSatisfying(BadRequestException.class,
                        exception -> assertThat(((ErrorMessage) exception.getResponse().getEntity()).errors())
                                .containsExactly("Line 21: expected a JSON object."));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"text\": \"a\", \"label\": \"yes\"} {\"text\": \"b\", \"label\": \"no\"}",
            "{\"text\": \"a\", \"label\": \"yes\"} and more"})
    @DisplayName("A line with anything after its row is not a row")
    void validateWhenTrailingContentReportsTheLine(String line) {
        assertThatThrownBy(() -> DATASET.read(lines(rows(5, "yes"), rows(15, "no"), line)))
                .isInstanceOfSatisfying(BadRequestException.class,
                        exception -> assertThat(((ErrorMessage) exception.getResponse().getEntity()).errors())
                                .containsExactly(
                                        "Line 21: not valid JSON. Each line must be its own JSON object, for example {\"text\": \"...\", \"label\": \"yes\"}."));
    }

    @Test
    void readReturnsTheValidRowsOnePerLineWithoutTheByteOrderMarkAndBlankLinesAndCountsThem() {
        var content = DATASET.read(lines("\uFEFF" + rows(5, "yes"), "", rows(15, "no"), ""));

        var expected = "%s\n%s\n".formatted(rows(5, "yes"), rows(15, "no")).getBytes(StandardCharsets.UTF_8);
        assertThat(content).usingRecursiveComparison()
                .isEqualTo(new GuardrailTrainingDataset.Content(expected, 5, 15));
        assertThat(content.stats())
                .isEqualTo(new GuardrailTrainingRunMetadata.DatasetStats(20, 5, 15, (long) expected.length));
    }
}
