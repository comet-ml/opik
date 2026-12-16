package com.comet.opik.api.filter;

import com.comet.opik.domain.filter.FilterQueryBuilder;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.core.type.TypeReference;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class FiltersFactoryTest {

    private final FiltersFactory filtersFactory = new FiltersFactory(new FilterQueryBuilder());

    static Stream<Arguments> values() {
        return Stream.of("a+b", "50%25", "100%", "user+test@example.com").map(Arguments::of);
    }

    @ParameterizedTest
    @MethodSource("values")
    void tagsFromQueryParamAreNotDecodedAgain(String value) {
        var filter = TraceFilter.builder()
                .field(TraceField.TAGS)
                .operator(Operator.CONTAINS)
                .value(value)
                .build();

        var actual = filtersFactory.newFilters(JsonUtils.writeValueAsString(List.of(filter)),
                new TypeReference<List<TraceFilter>>() {
                });

        assertThat(actual).extracting(Filter::value).containsExactly(value);
    }

    @ParameterizedTest
    @MethodSource("values")
    void metadataFromQueryParamIsNotDecodedAgain(String value) {
        var filter = TraceFilter.builder()
                .field(TraceField.METADATA)
                .operator(Operator.EQUAL)
                .key("version")
                .value(value)
                .build();

        var actual = filtersFactory.newFilters(JsonUtils.writeValueAsString(List.of(filter)),
                new TypeReference<List<TraceFilter>>() {
                });

        assertThat(actual).extracting(Filter::value).containsExactly(value);
    }

    @ParameterizedTest
    @MethodSource("values")
    void customFilterIsNotDecoded(String value) {
        var filter = TraceFilter.builder()
                .field(TraceField.CUSTOM)
                .operator(Operator.EQUAL)
                .key("input.question")
                .value(value)
                .build();

        var actual = filtersFactory.newFilters(JsonUtils.writeValueAsString(List.of(filter)),
                new TypeReference<List<TraceFilter>>() {
                });

        assertThat(actual).extracting(Filter::value).containsExactly(value);
    }

    @ParameterizedTest
    @MethodSource("values")
    void datasetItemDataFromRequestBodyIsNotDecoded(String value) {
        var filter = DatasetItemFilter.builder()
                .field(DatasetItemField.DATA)
                .operator(Operator.EQUAL)
                .key("build")
                .value(value)
                .build();

        var actual = filtersFactory.validateFilter(List.of(filter));

        assertThat(actual).extracting(Filter::value).containsExactly(value);
    }

    @ParameterizedTest
    @MethodSource("values")
    void datasetItemTagsFromRequestBodyAreNotDecoded(String value) {
        var filter = DatasetItemFilter.builder()
                .field(DatasetItemField.TAGS)
                .operator(Operator.CONTAINS)
                .value(value)
                .build();

        var actual = filtersFactory.validateFilter(List.of(filter));

        assertThat(actual).extracting(Filter::value).containsExactly(value);
    }
}
