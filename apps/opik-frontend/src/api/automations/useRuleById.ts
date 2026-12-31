import { QueryFunctionContext, useQuery } from "@tanstack/react-query";
import api, {
  AUTOMATIONS_KEY,
  AUTOMATIONS_REST_ENDPOINT,
  QueryConfig,
} from "@/api/api";
import { EvaluatorsRule } from "@/types/automations";

type UseRuleByIdParams = {
  ruleId: string;
};

export const getRuleById = async (
  { signal }: Partial<Pick<QueryFunctionContext, "signal">>,
  { ruleId }: UseRuleByIdParams,
) => {
  const { data } = await api.get<EvaluatorsRule>(
    `${AUTOMATIONS_REST_ENDPOINT}evaluators/${ruleId}`,
    { signal },
  );

  return data;
};

export default function useRuleById(
  params: UseRuleByIdParams,
  options?: QueryConfig<EvaluatorsRule>,
) {
  return useQuery({
    // The type keeps it apart from the execution logs, whose key without a trace is also { ruleId }.
    queryKey: [AUTOMATIONS_KEY, { ...params, type: "rule" }],
    queryFn: (context) => getRuleById(context, params),
    ...options,
  });
}
