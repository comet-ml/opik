package com.comet.opik.podam;

import com.comet.opik.api.AnnotationQueueAnnotatorView;
import com.comet.opik.api.AnnotationQueueAutomation;
import com.comet.opik.api.DatasetItem;
import com.comet.opik.api.ExperimentItem;
import com.comet.opik.api.ExperimentType;
import com.comet.opik.api.FeedbackScore;
import com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItem;
import com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItemThread;
import com.comet.opik.api.Guardrail;
import com.comet.opik.api.Project;
import com.comet.opik.api.PromptVersion;
import com.comet.opik.api.ProviderApiKey;
import com.comet.opik.api.ProviderApiKeyUpdate;
import com.comet.opik.api.VisibilityMode;
import com.comet.opik.api.attachment.StartMultipartUploadRequest;
import com.comet.opik.api.evaluators.LlmAsJudgeMessage;
import com.comet.opik.api.evaluators.LlmAsJudgeMessageContent;
import com.comet.opik.api.evaluators.LlmAsJudgeModelParameters;
import com.comet.opik.api.evaluators.LlmAsJudgeOutputSchema;
import com.comet.opik.api.evaluators.LlmAsJudgeOutputSchemaType;
import com.comet.opik.api.filter.Operator;
import com.comet.opik.api.filter.SpanField;
import com.comet.opik.api.filter.SpanFilter;
import com.comet.opik.api.validation.InRange;
import com.comet.opik.podam.manufacturer.AnnotationQueueAnnotatorViewManufacturer;
import com.comet.opik.podam.manufacturer.AnnotationQueueAutomationManufacturer;
import com.comet.opik.podam.manufacturer.BigDecimalTypeManufacturer;
import com.comet.opik.podam.manufacturer.CategoricalFeedbackDetailTypeManufacturer;
import com.comet.opik.podam.manufacturer.DatasetItemTypeManufacturer;
import com.comet.opik.podam.manufacturer.ExperimentItemTypeManufacturer;
import com.comet.opik.podam.manufacturer.FeedbackScoreTypeManufacturer;
import com.comet.opik.podam.manufacturer.GuardrailCheckTypeManufacturer;
import com.comet.opik.podam.manufacturer.JsonNodeTypeManufacturer;
import com.comet.opik.podam.manufacturer.LlmAsJudgeMessageContentManufacturer;
import com.comet.opik.podam.manufacturer.LlmAsJudgeMessageManufacturer;
import com.comet.opik.podam.manufacturer.LlmAsJudgeModelParametersManufacturer;
import com.comet.opik.podam.manufacturer.NumericalFeedbackDetailTypeManufacturer;
import com.comet.opik.podam.manufacturer.ProjectConfigurationTypeManufacturer;
import com.comet.opik.podam.manufacturer.PromptVersionManufacturer;
import com.comet.opik.podam.manufacturer.ProviderApiKeyManufacturer;
import com.comet.opik.podam.manufacturer.ProviderApiKeyUpdateManufacturer;
import com.comet.opik.podam.manufacturer.StartMultipartUploadRequestManufacturer;
import com.comet.opik.podam.manufacturer.UUIDTypeManufacturer;
import com.comet.opik.podam.manufacturer.anthropic.AnthropicContentManufacturer;
import com.comet.opik.podam.manufacturer.anthropic.AnthropicCreateMessageResponseManufacturer;
import com.comet.opik.podam.manufacturer.anthropic.AnthropicUsageManufacturer;
import com.comet.opik.podam.manufacturer.anthropic.ChatCompletionRequestManufacturer;
import com.fasterxml.jackson.databind.JsonNode;
import dev.langchain4j.model.anthropic.internal.api.AnthropicContent;
import dev.langchain4j.model.anthropic.internal.api.AnthropicCreateMessageResponse;
import dev.langchain4j.model.anthropic.internal.api.AnthropicUsage;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionRequest;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Pattern;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import uk.co.jemos.podam.api.AttributeMetadata;
import uk.co.jemos.podam.api.DataProviderStrategy;
import uk.co.jemos.podam.api.PodamFactory;
import uk.co.jemos.podam.api.PodamFactoryImpl;
import uk.co.jemos.podam.api.RandomDataProviderStrategy;
import uk.co.jemos.podam.common.ManufacturingContext;
import uk.co.jemos.podam.typeManufacturers.AbstractTypeManufacturer;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static com.comet.opik.api.FeedbackDefinition.CategoricalFeedbackDefinition;
import static com.comet.opik.api.FeedbackDefinition.NumericalFeedbackDefinition;

public class PodamFactoryUtils {

    public static PodamFactory newPodamFactory() {
        var podamFactory = new PodamFactoryImpl();
        var strategy = ((RandomDataProviderStrategy) podamFactory.getStrategy());
        strategy.addOrReplaceAttributeStrategy(Pattern.class, PatternStrategy.INSTANCE);
        strategy.addOrReplaceAttributeStrategy(DecimalMax.class, BigDecimalStrategy.INSTANCE);
        strategy.addOrReplaceAttributeStrategy(DecimalMin.class, BigDecimalStrategy.INSTANCE);
        strategy.addOrReplaceAttributeStrategy(InRange.class, InRangeStrategy.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(BigDecimal.class, BigDecimalTypeManufacturer.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(UUID.class, UUIDTypeManufacturer.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(
                NumericalFeedbackDefinition.NumericalFeedbackDetail.class,
                new NumericalFeedbackDetailTypeManufacturer());
        strategy.addOrReplaceTypeManufacturer(
                CategoricalFeedbackDefinition.CategoricalFeedbackDetail.class,
                new CategoricalFeedbackDetailTypeManufacturer());
        strategy.addOrReplaceTypeManufacturer(JsonNode.class, JsonNodeTypeManufacturer.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(DatasetItem.class, DatasetItemTypeManufacturer.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(ExperimentItem.class, ExperimentItemTypeManufacturer.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(PromptVersion.class, PromptVersionManufacturer.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(AnnotationQueueAutomation.class,
                AnnotationQueueAutomationManufacturer.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(AnnotationQueueAnnotatorView.class,
                AnnotationQueueAnnotatorViewManufacturer.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(ProviderApiKey.class, ProviderApiKeyManufacturer.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(ProviderApiKeyUpdate.class, ProviderApiKeyUpdateManufacturer.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(AnthropicContent.class, AnthropicContentManufacturer.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(AnthropicUsage.class, AnthropicUsageManufacturer.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(AnthropicCreateMessageResponse.class,
                AnthropicCreateMessageResponseManufacturer.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(ChatCompletionRequest.class, ChatCompletionRequestManufacturer.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(StartMultipartUploadRequest.class,
                StartMultipartUploadRequestManufacturer.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(Guardrail.class, GuardrailCheckTypeManufacturer.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(VisibilityMode.class, getVisibilityModeManufacturer());
        strategy.addOrReplaceTypeManufacturer(ExperimentType.class, getExperimentTypeManufacturer());
        strategy.addOrReplaceTypeManufacturer(SpanFilter.class, getSpanFilterManufacturer());
        strategy.addOrReplaceTypeManufacturer(LlmAsJudgeModelParameters.class,
                LlmAsJudgeModelParametersManufacturer.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(LlmAsJudgeOutputSchema.class, getLlmAsJudgeOutputSchemaManufacturer());
        strategy.addOrReplaceTypeManufacturer(Project.Configuration.class,
                ProjectConfigurationTypeManufacturer.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(LlmAsJudgeMessageContent.class,
                LlmAsJudgeMessageContentManufacturer.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(LlmAsJudgeMessage.class, LlmAsJudgeMessageManufacturer.INSTANCE);
        strategy.addOrReplaceTypeManufacturer(FeedbackScore.class, FeedbackScoreTypeManufacturer.SCORE);
        strategy.addOrReplaceTypeManufacturer(FeedbackScoreBatchItem.class, FeedbackScoreTypeManufacturer.BATCH_ITEM);
        strategy.addOrReplaceTypeManufacturer(FeedbackScoreBatchItemThread.class,
                FeedbackScoreTypeManufacturer.BATCH_ITEM_THREAD);

        return podamFactory;
    }

    private static AbstractTypeManufacturer<VisibilityMode> getVisibilityModeManufacturer() {
        return new AbstractTypeManufacturer<>() {
            @Override
            public VisibilityMode getType(DataProviderStrategy dataProviderStrategy,
                    AttributeMetadata attributeMetadata, ManufacturingContext manufacturingContext) {
                return VisibilityMode.DEFAULT;
            }
        };
    }

    /**
     * Random rules have random model names, which are chat models, and those reject categorical scores on save. Random
     * scores are therefore Boolean, Integer or Double, without categories.
     */
    private static AbstractTypeManufacturer<LlmAsJudgeOutputSchema> getLlmAsJudgeOutputSchemaManufacturer() {
        var chatTypes = List.of(LlmAsJudgeOutputSchemaType.BOOLEAN, LlmAsJudgeOutputSchemaType.INTEGER,
                LlmAsJudgeOutputSchemaType.DOUBLE);
        return new AbstractTypeManufacturer<>() {
            @Override
            public LlmAsJudgeOutputSchema getType(DataProviderStrategy strategy, AttributeMetadata metadata,
                    ManufacturingContext context) {
                return new LlmAsJudgeOutputSchema(strategy.getTypeValue(metadata, context, String.class),
                        chatTypes.get(RandomUtils.secure().randomInt(0, chatTypes.size())),
                        strategy.getTypeValue(metadata, context, String.class));
            }
        };
    }

    private static AbstractTypeManufacturer<ExperimentType> getExperimentTypeManufacturer() {
        return new AbstractTypeManufacturer<>() {
            @Override
            public ExperimentType getType(DataProviderStrategy dataProviderStrategy,
                    AttributeMetadata attributeMetadata, ManufacturingContext manufacturingContext) {
                return ExperimentType.REGULAR;
            }
        };
    }

    /**
     * Spans are sampled for online scoring before their trace is received, so automation rules reject the
     * {@link SpanField#TRACE} filter. Random span filters leave it out, so the evaluators made from them are valid.
     */
    private static AbstractTypeManufacturer<SpanFilter> getSpanFilterManufacturer() {
        var fields = Arrays.stream(SpanField.values())
                .filter(field -> field != SpanField.TRACE)
                .toList();
        return new AbstractTypeManufacturer<>() {
            @Override
            public SpanFilter getType(DataProviderStrategy dataProviderStrategy,
                    AttributeMetadata attributeMetadata, ManufacturingContext manufacturingContext) {
                var random = ThreadLocalRandom.current();
                return SpanFilter.builder()
                        .field(fields.get(random.nextInt(fields.size())))
                        .operator(Operator.values()[random.nextInt(Operator.values().length)])
                        .key(RandomStringUtils.randomAlphanumeric(10))
                        .value(RandomStringUtils.randomAlphanumeric(10))
                        .build();
            }
        };
    }

    public static <T> List<T> manufacturePojoList(PodamFactory podamFactory, Class<T> pojoClass) {
        return podamFactory.manufacturePojo(ArrayList.class, pojoClass);
    }

    public static <T> Set<T> manufacturePojoSet(PodamFactory podamFactory, Class<T> pojoClass) {
        return podamFactory.manufacturePojo(Set.class, pojoClass);
    }

    public static <K, V> Map<K, V> manufacturePojoMap(
            PodamFactory podamFactory, Class<K> keyClass, Class<V> valueClass) {
        return podamFactory.manufacturePojo(Map.class, keyClass, valueClass);
    }
}
