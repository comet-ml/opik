import React from "react";

import useRuleEnabledMutation from "@/api/automations/useRuleEnabledMutation";
import { cn } from "@/lib/utils";
import DisabledTooltip from "@/shared/DisabledTooltip/DisabledTooltip";
import { EvaluatorsRule } from "@/types/automations";
import { Button } from "@/ui/button";
import { Switch } from "@/ui/switch";

const ENABLED_SWITCH_ID = "rule-page-enabled";

type RuleEnabledSwitchProps = {
  rule: EvaluatorsRule;
  canEdit: boolean;
};

const RuleEnabledSwitch: React.FC<RuleEnabledSwitchProps> = ({
  rule,
  canEdit,
}) => {
  const { mutate, isPending, variables } = useRuleEnabledMutation();
  const isDisabled = !canEdit || isPending;
  const enabled = isPending ? variables.enabled : (rule.enabled ?? true);

  return (
    <DisabledTooltip
      disabled={!canEdit}
      message="You don't have permission to edit online evaluations"
    >
      <Button
        variant="outline"
        size="xs"
        className={cn("gap-1.5", !isDisabled && "cursor-pointer")}
        asChild
      >
        <label htmlFor={ENABLED_SWITCH_ID}>
          <Switch
            id={ENABLED_SWITCH_ID}
            size="2xs"
            checked={enabled}
            disabled={isDisabled}
            onCheckedChange={(checked) =>
              mutate({ ruleId: rule.id, enabled: checked })
            }
          />
          Enabled
        </label>
      </Button>
    </DisabledTooltip>
  );
};

export default RuleEnabledSwitch;
