package com.comet.opik.domain.evaluators;

import com.comet.opik.api.TraceThreadStatus;
import com.comet.opik.api.filter.Operator;
import com.comet.opik.api.filter.TraceThreadField;
import com.comet.opik.api.filter.TraceThreadFilter;
import com.comet.opik.domain.threads.TraceThreadModel;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import uk.co.jemos.podam.api.PodamFactory;

import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TraceThreadFilterEvaluationServiceTest {

    private final PodamFactory podamFactory = PodamFactoryUtils.newPodamFactory();

    private final TraceThreadFilterEvaluationService traceThreadFilterEvaluationService = new TraceThreadFilterEvaluationService(
            JsonUtils.getMapper());

    private final String prefix = RandomStringUtils.secure().nextAlphabetic(8);
    private final String suffix = RandomStringUtils.secure().nextAlphabetic(8);
    private final String value = "%s-%s".formatted(prefix, suffix);
    private final TraceThreadModel thread = podamFactory.manufacturePojo(TraceThreadModel.class).toBuilder()
            .status(TraceThreadStatus.INACTIVE)
            .tags(Set.of(RandomStringUtils.secure().nextNumeric(8), value))
            .build();

    Stream<Arguments> matchesFilterStartsWithOrEndsWith() {
        return Stream.of(
                arguments(TraceThreadField.TAGS, Operator.STARTS_WITH, StringUtils.swapCase(prefix), true),
                arguments(TraceThreadField.TAGS, Operator.STARTS_WITH, suffix, false),
                arguments(TraceThreadField.TAGS, Operator.ENDS_WITH, StringUtils.swapCase(suffix), true),
                arguments(TraceThreadField.TAGS, Operator.ENDS_WITH, prefix, false),
                arguments(TraceThreadField.STATUS, Operator.STARTS_WITH, "inact", true),
                arguments(TraceThreadField.STATUS, Operator.STARTS_WITH, "active", false),
                arguments(TraceThreadField.STATUS, Operator.ENDS_WITH, "active", true),
                arguments(TraceThreadField.STATUS, Operator.ENDS_WITH, "inact", false));
    }

    @ParameterizedTest
    @MethodSource
    void matchesFilterStartsWithOrEndsWith(TraceThreadField field, Operator operator, String filterValue,
            boolean expectedResult) {
        var filter = TraceThreadFilter.builder()
                .field(field)
                .operator(operator)
                .value(filterValue)
                .build();

        var result = traceThreadFilterEvaluationService.matchesFilter(filter, thread);

        assertThat(result).isEqualTo(expectedResult);
    }
}
