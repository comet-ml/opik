import React, { useCallback } from "react";
import { UseFormReturn } from "react-hook-form";
import { CircleHelp, X } from "lucide-react";
import get from "lodash/get";

import { cn } from "@/lib/utils";
import { Button } from "@/ui/button";
import { Input } from "@/ui/input";
import { Textarea } from "@/ui/textarea";
import { FormErrorSkeleton } from "@/ui/form";
import { ToggleGroup, ToggleGroupItem } from "@/ui/toggle-group";
import AddItemButton from "@/shared/AddItemButton/AddItemButton";
import {
  LLM_SCHEMA_TYPE,
  LLMJudgeSchema,
  LLMJudgeSchemaCategory,
} from "@/types/llm";
import {
  EvaluationRuleFormType,
  MAX_DECISION_MODEL_CATEGORIES,
} from "@/v2/pages-shared/automations/RuleEditorPanel/schema";
import ScoreBlock from "@/v2/pages-shared/automations/RuleEditorPanel/ScoreBlock";
import ScoreNameTitle from "@/v2/pages-shared/automations/RuleEditorPanel/ScoreNameTitle";

const NEW_QUESTION: LLMJudgeSchema = {
  name: "",
  type: LLM_SCHEMA_TYPE.BOOLEAN,
  description: "",
  unsaved: false,
};

const NEW_CATEGORY: LLMJudgeSchemaCategory = { name: "", description: "" };

type DecisionModelQuestionsProps = {
  form: UseFormReturn<EvaluationRuleFormType>;
};

const DecisionModelQuestions: React.FC<DecisionModelQuestionsProps> = ({
  form,
}) => {
  const questions: LLMJudgeSchema[] =
    form.watch("llmJudgeDetails.schema") ?? [];
  const ruleName = form.watch("ruleName").trim();
  const errors = form.formState.errors;

  const setQuestions = useCallback(
    (next: LLMJudgeSchema[]) =>
      form.setValue("llmJudgeDetails.schema", next, { shouldDirty: true }),
    [form],
  );

  const updateQuestion = (index: number, changes: Partial<LLMJudgeSchema>) =>
    setQuestions(
      questions.map((question, i) =>
        i === index ? { ...question, ...changes } : question,
      ),
    );

  const setType = (index: number, type: LLM_SCHEMA_TYPE) =>
    updateQuestion(
      index,
      type === LLM_SCHEMA_TYPE.CATEGORICAL
        ? {
            type,
            categories: questions[index].categories?.length
              ? questions[index].categories
              : [{ ...NEW_CATEGORY }, { ...NEW_CATEGORY }],
          }
        : { type, categories: undefined },
    );

  const setCategories = (index: number, categories: LLMJudgeSchemaCategory[]) =>
    updateQuestion(index, { categories });

  const getError = (index: number, ...field: (string | number)[]) =>
    get(errors, ["llmJudgeDetails", "schema", index, ...field, "message"]) as
      | string
      | undefined;

  const listError: string | undefined = get(errors, [
    "llmJudgeDetails",
    "schema",
    "message",
  ]);

  return (
    <div className="flex flex-col gap-1.5 bg-soft-background p-2">
      {questions.map((question, index) => {
        const isMain = index === 0;
        const isCategorical = question.type === LLM_SCHEMA_TYPE.CATEGORICAL;
        const categories = question.categories ?? [];
        const nameError = getError(index, "name");
        const questionError = getError(index, "description");
        const categoriesError = getError(index, "categories");
        return (
          <ScoreBlock
            key={index}
            title={isMain ? "Main question" : `Question ${index + 1}`}
            icon={CircleHelp}
            iconClassName="bg-[var(--rule-icon-decision-model)]"
            heading={
              <ScoreNameTitle
                name={question.name}
                fallbackName={isMain ? ruleName : undefined}
                hasError={Boolean(nameError)}
                onChange={(name) => updateQuestion(index, { name })}
              />
            }
            onRemove={
              isMain
                ? undefined
                : () => setQuestions(questions.filter((_, i) => i !== index))
            }
          >
            {nameError && <FormErrorSkeleton>{nameError}</FormErrorSkeleton>}
            <Textarea
              placeholder={
                isCategorical
                  ? "For example: What is the user asking about?"
                  : "For example: Does the output fully answer the input?"
              }
              value={question.description}
              onChange={(event) =>
                updateQuestion(index, { description: event.target.value })
              }
              className={cn(
                "h-[72px] min-h-[72px] resize-none",
                questionError && "border-destructive",
              )}
            />
            {questionError && (
              <FormErrorSkeleton>{questionError}</FormErrorSkeleton>
            )}
            <ToggleGroup
              type="single"
              variant="secondary"
              size="sm"
              value={question.type}
              onValueChange={(value) =>
                value && setType(index, value as LLM_SCHEMA_TYPE)
              }
              className="self-start"
            >
              <ToggleGroupItem value={LLM_SCHEMA_TYPE.BOOLEAN}>
                Yes / No
              </ToggleGroupItem>
              <ToggleGroupItem value={LLM_SCHEMA_TYPE.CATEGORICAL}>
                Categories
              </ToggleGroupItem>
            </ToggleGroup>
            {isCategorical && (
              <div className="flex flex-col gap-1">
                {categories.map((category, categoryIndex) => {
                  const categoryError = getError(
                    index,
                    "categories",
                    categoryIndex,
                    "name",
                  );
                  const updateCategory = (
                    changes: Partial<LLMJudgeSchemaCategory>,
                  ) =>
                    setCategories(
                      index,
                      categories.map((current, i) =>
                        i === categoryIndex
                          ? { ...current, ...changes }
                          : current,
                      ),
                    );
                  return (
                    <div key={categoryIndex} className="flex flex-col gap-1">
                      <div className="flex items-center gap-1">
                        <Input
                          dimension="sm"
                          placeholder="Category"
                          aria-label={`Category ${categoryIndex + 1}`}
                          value={category.name}
                          onChange={(event) =>
                            updateCategory({ name: event.target.value })
                          }
                          className={cn(
                            "w-1/3",
                            categoryError && "border-destructive",
                          )}
                        />
                        <Input
                          dimension="sm"
                          placeholder="What it means (optional)"
                          aria-label={`Category ${categoryIndex + 1} description`}
                          value={category.description ?? ""}
                          onChange={(event) =>
                            updateCategory({ description: event.target.value })
                          }
                          className="flex-1"
                        />
                        <Button
                          type="button"
                          variant="minimal"
                          size="icon-3xs"
                          aria-label={`Remove category ${categoryIndex + 1}`}
                          disabled={categories.length <= 2}
                          onClick={() =>
                            setCategories(
                              index,
                              categories.filter((_, i) => i !== categoryIndex),
                            )
                          }
                        >
                          <X />
                        </Button>
                      </div>
                      {categoryError && (
                        <FormErrorSkeleton>{categoryError}</FormErrorSkeleton>
                      )}
                    </div>
                  );
                })}
                {categoriesError && (
                  <FormErrorSkeleton>{categoriesError}</FormErrorSkeleton>
                )}
                <AddItemButton
                  label="Add category"
                  variant="inline"
                  disabled={categories.length >= MAX_DECISION_MODEL_CATEGORIES}
                  disabledMessage={`Up to ${MAX_DECISION_MODEL_CATEGORIES} categories`}
                  onClick={() =>
                    setCategories(index, [...categories, { ...NEW_CATEGORY }])
                  }
                />
              </div>
            )}
          </ScoreBlock>
        );
      })}
      {listError && <FormErrorSkeleton>{listError}</FormErrorSkeleton>}
      <AddItemButton
        label="Add question"
        onClick={() => setQuestions([...questions, { ...NEW_QUESTION }])}
      />
    </div>
  );
};

export default DecisionModelQuestions;
