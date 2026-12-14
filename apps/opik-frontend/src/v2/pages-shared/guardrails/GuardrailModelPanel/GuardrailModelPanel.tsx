import React, {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from "react";
import { Link } from "@tanstack/react-router";
import { useQueryClient } from "@tanstack/react-query";
import { ArrowUpRight, ShieldCheck } from "lucide-react";

import { Button } from "@/ui/button";
import { Description } from "@/ui/description";
import { Separator } from "@/ui/separator";
import { Tag } from "@/ui/tag";
import { formatDate } from "@/lib/date";
import { buildDocsUrl } from "@/v2/lib/utils";
import { useActiveWorkspaceName } from "@/store/AppStore";
import { usePermissions } from "@/contexts/PermissionsContext";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import ResizableSidePanel from "@/shared/ResizableSidePanel/ResizableSidePanel";
import ResizableSidePanelTopBar from "@/shared/ResizableSidePanel/ResizableSidePanelTopBar";
import { GUARDRAIL_MODELS_KEY, GUARDRAIL_TRAINING_RUNS_KEY } from "@/api/api";
import useGuardrailModelById from "@/api/guardrail-models/useGuardrailModelById";
import ModelReadyTag from "@/v2/pages-shared/guardrails/GuardrailModel/ModelReadyTag";
import TrainingRunStatusPill from "@/v2/pages-shared/guardrails/GuardrailModel/TrainingRunStatusPill";
import TrainingRunsList from "@/v2/pages-shared/guardrails/GuardrailModelPanel/TrainingRunsList";
import TrainingRunDataset from "@/v2/pages-shared/guardrails/GuardrailModelPanel/TrainingRunDataset";
import TrainingRunProgress from "@/v2/pages-shared/guardrails/GuardrailModelPanel/TrainingRunProgress";
import GuardrailModelPromptSection from "@/v2/pages-shared/guardrails/GuardrailModelPanel/GuardrailModelPromptSection";
import GuardrailModelActions from "@/v2/pages-shared/guardrails/GuardrailModelPanel/GuardrailModelActions";
import {
  getPoliciesUsingModel,
  hasLatestRunToShow,
  isModelTraining,
  isModelUsable,
} from "@/lib/guardrail-models";
import { GUARDRAIL_MODEL_POLL_INTERVAL } from "@/constants/guardrail-models";
import { GuardrailModel, GuardrailPolicy } from "@/types/guardrails";
import {
  GUARDRAILS_POLICY_PARAM,
  GUARDRAILS_TABS,
} from "@/v2/constants/guardrails";

const DOCS_URL = buildDocsUrl("/guardrails/guardrails");

type GuardrailModelPanelProps = {
  model: GuardrailModel;
  policies: GuardrailPolicy[];
  open: boolean;
  setOpen: (open: boolean) => void;
};

const GuardrailModelPanel: React.FunctionComponent<
  GuardrailModelPanelProps
> = ({ model: listedModel, policies, open, setOpen }) => {
  const workspaceName = useActiveWorkspaceName();
  const queryClient = useQueryClient();
  const {
    permissions: { canConfigureWorkspaceSettings },
  } = usePermissions();
  const [hasUnsavedEdit, setHasUnsavedEdit] = useState(false);

  // The one query polled while the panel is open: the runs list and the table follow it.
  const { data: fetchedModel } = useGuardrailModelById(
    { modelId: listedModel.id },
    {
      enabled: open,
      refetchInterval: (query) =>
        query.state.data && isModelTraining(query.state.data)
          ? GUARDRAIL_MODEL_POLL_INTERVAL
          : false,
    },
  );
  const model = fetchedModel ?? listedModel;

  const latestRunState = fetchedModel
    ? `${fetchedModel.latest_run?.id}:${fetchedModel.latest_run?.status}`
    : undefined;
  const seenRunState = useRef(latestRunState);
  useEffect(() => {
    if (!latestRunState) return;
    if (seenRunState.current && seenRunState.current !== latestRunState) {
      queryClient.invalidateQueries({
        queryKey: [GUARDRAIL_TRAINING_RUNS_KEY, { modelId: listedModel.id }],
      });
      queryClient.invalidateQueries({ queryKey: [GUARDRAIL_MODELS_KEY] });
    }
    seenRunState.current = latestRunState;
  }, [latestRunState, listedModel.id, queryClient]);

  const isTraining = isModelTraining(model);
  const isUsable = isModelUsable(model);
  const usedBy = useMemo(
    () => getPoliciesUsingModel(policies, model.id),
    [policies, model.id],
  );

  const handleClose = useCallback(() => setOpen(false), [setOpen]);

  const canEdit = canConfigureWorkspaceSettings;

  return (
    <ResizableSidePanel
      panelId="guardrail-model-panel"
      entity="model"
      open={open}
      onClose={handleClose}
      initialWidth={0.45}
      minWidth={520}
      blockOverlayClose={hasUnsavedEdit}
      ignoreHotkeys={hasUnsavedEdit}
      header={
        <ResizableSidePanelTopBar
          variant="form"
          title={<span className="comet-body-s-accented">{model.name}</span>}
          onClose={handleClose}
        >
          <Button variant="outline" size="2xs" asChild>
            <a href={DOCS_URL} target="_blank" rel="noopener noreferrer">
              Docs
              <ArrowUpRight className="ml-1 size-3 shrink-0" />
            </a>
          </Button>
        </ResizableSidePanelTopBar>
      }
    >
      <div className="flex size-full flex-col">
        <div className="flex-1 overflow-y-auto pb-6 pl-9 pr-4 pt-4">
          <div className="flex flex-wrap items-center gap-2">
            <ModelReadyTag model={model} size="md" />
            {hasLatestRunToShow(model) && (
              <TrainingRunStatusPill run={model.latest_run!} />
            )}
          </div>
          {isTraining && model.latest_run ? (
            <TrainingRunProgress
              run={model.latest_run}
              isRetrain={isUsable}
              className="mt-4"
            />
          ) : (
            !isUsable && (
              <Description className="mt-1 block">
                A rule can use the model once a run completes.
              </Description>
            )
          )}

          <Separator className="my-4" />

          <GuardrailModelPromptSection
            model={model}
            canEdit={canEdit}
            onUnsavedChange={setHasUnsavedEdit}
          />

          <Separator className="my-4" />

          {/* Left out while the first training is in flight: the card above covers it. */}
          {(model.serving_run || !isTraining) && (
            <>
              <h2 className="comet-title-xs">Serving run</h2>
              {model.serving_run ? (
                <TrainingRunDataset run={model.serving_run} className="mt-2" />
              ) : (
                <Description className="mt-1 block">
                  No run has completed yet.
                </Description>
              )}

              <Separator className="my-4" />
            </>
          )}

          <h2 className="comet-title-xs">Training runs</h2>
          {open && (
            <TrainingRunsList
              modelId={model.id}
              servingRunId={model.serving_run?.id}
            />
          )}

          <Separator className="my-4" />

          <h2 className="comet-title-xs">Used by</h2>
          {usedBy.length === 0 ? (
            <Description className="mt-1 block">
              No policy rule uses this model.
            </Description>
          ) : (
            <>
              <div className="mt-2 flex flex-wrap gap-1">
                {usedBy.map((policy) => (
                  // Policies have no route: the Policies tab opens the one named in the URL.
                  <Link
                    key={policy.id}
                    to="/$workspaceName/guardrails"
                    params={{ workspaceName }}
                    search={{
                      tab: GUARDRAILS_TABS.POLICIES,
                      [GUARDRAILS_POLICY_PARAM]: policy.id,
                    }}
                    className="max-w-full"
                  >
                    <TooltipWrapper content={policy.name}>
                      <Tag
                        size="md"
                        variant="transparent"
                        className="flex items-center gap-1 hover:bg-primary-foreground hover:text-foreground active:bg-primary-100"
                      >
                        <ShieldCheck className="size-3.5 shrink-0 text-light-slate" />
                        <span className="comet-body-s truncate">
                          {policy.name}
                        </span>
                      </Tag>
                    </TooltipWrapper>
                  </Link>
                ))}
              </div>
              {canEdit && (
                <Description className="mt-2 block">
                  The model can be deleted once no policy rule uses it.
                </Description>
              )}
            </>
          )}

          <Separator className="my-4" />
          <div className="comet-body-xs flex flex-col gap-1 text-light-slate">
            <span>
              Created by {model.created_by} on {formatDate(model.created_at)}
            </span>
            <span>
              Last updated by {model.last_updated_by} on{" "}
              {formatDate(model.last_updated_at)}
            </span>
          </div>
        </div>

        {canEdit && (
          <GuardrailModelActions
            model={model}
            isUsed={usedBy.length > 0}
            onDeleteConfirmed={handleClose}
          />
        )}
      </div>
    </ResizableSidePanel>
  );
};

export default GuardrailModelPanel;
