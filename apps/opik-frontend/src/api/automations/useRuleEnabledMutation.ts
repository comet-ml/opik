import { useMutation, useQueryClient } from "@tanstack/react-query";

import api, { AUTOMATIONS_KEY, AUTOMATIONS_REST_ENDPOINT } from "@/api/api";
import { getRuleById } from "@/api/automations/useRuleById";
import { useToast } from "@/ui/use-toast";

type UseRuleEnabledMutationParams = {
  ruleId: string;
  enabled: boolean;
};

const useRuleEnabledMutation = () => {
  const queryClient = useQueryClient();
  const { toast } = useToast();

  return useMutation({
    mutationFn: async ({ ruleId, enabled }: UseRuleEnabledMutationParams) => {
      // The endpoint replaces the whole rule, so send back all of the saved one: a field left out would be reset.
      const { projects, ...rule } = await getRuleById({}, { ruleId });

      await api.patch(`${AUTOMATIONS_REST_ENDPOINT}evaluators/${ruleId}`, {
        ...rule,
        project_ids: projects?.map((project) => project.project_id),
        enabled,
      });
    },
    onError: (_error, { enabled }) => {
      toast({
        title: `Couldn't ${enabled ? "enable" : "disable"} the evaluation`,
        description: "Try again.",
        variant: "destructive",
      });
    },
    onSettled: () =>
      queryClient.invalidateQueries({ queryKey: [AUTOMATIONS_KEY] }),
  });
};

export default useRuleEnabledMutation;
