package com.comet.opik.domain.token_usage.format;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class BilledKeysTest {

    private static final Path FORMATS = Path.of("src/main/java/com/comet/opik/domain/token_usage/format");
    private static final Pattern VARIANT_NAME = Pattern.compile("new InputVariant\\(\"[^\"]*\"");
    private static final Pattern KEY_LITERAL = Pattern.compile("\"([a-z0-9_]+(?:\\.[a-z0-9_]+)*)\"");

    // The formats read most keys as literals, so this reads them from the sources: a key a format starts billing
    // without being added to BilledKeys would let a priced field bill its tokens twice.
    @Test
    void everyKeyAFormatReadsIsBilled() throws IOException {
        List<String> read;
        try (Stream<Path> files = Files.list(FORMATS)) {
            read = files.filter(file -> file.getFileName().toString().endsWith("UsageFormat.java")
                    || file.getFileName().toString().equals("CacheWrites.java"))
                    .flatMap(BilledKeysTest::keyLiterals)
                    .distinct()
                    .toList();
        }

        assertThat(read).contains("prompt_tokens", "cache_details.1h.input_tokens", "thoughts_token_count");
        assertThat(read).allSatisfy(key -> assertThat(BilledKeys.isBilled(key)).as(key).isTrue());
    }

    @Test
    void everyItemOfASummedListIsBilled() {
        assertThat(BilledKeys.isBilled("iterations.0.input_tokens")).isTrue();
        assertThat(BilledKeys.isBilled("iterations.12.cacheCreationInputTokens")).isTrue();
        assertThat(BilledKeys.isBilled("web_search_requests")).isFalse();
        assertThat(BilledKeys.isBilled("server_tool_use.web_search_requests")).isFalse();
    }

    private static Stream<String> keyLiterals(Path file) {
        try {
            String source = VARIANT_NAME.matcher(Files.readString(file)).replaceAll("");
            return KEY_LITERAL.matcher(source).results().map(match -> match.group(1));
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
