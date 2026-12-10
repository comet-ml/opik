import React, { useCallback } from "react";
import { AxiosError, HttpStatusCode } from "axios";
import { useForm } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { z } from "zod";
import get from "lodash/get";
import { ChartLine, Loader2 } from "lucide-react";
import { useNavigate } from "@tanstack/react-router";

import { Button } from "@/ui/button";
import {
  Dialog,
  DialogAutoScrollBody,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/ui/dialog";
import {
  Form,
  FormControl,
  FormField,
  FormItem,
  FormLabel,
  FormMessage,
} from "@/ui/form";
import { Input } from "@/ui/input";
import { Textarea } from "@/ui/textarea";
import {
  Accordion,
  AccordionContent,
  AccordionItem,
  AccordionTrigger,
} from "@/ui/accordion";
import { useToast } from "@/ui/use-toast";
import { ToastAction } from "@/ui/toast";
import { cn } from "@/lib/utils";
import useDashboardCreateMutation from "@/api/dashboards/useDashboardCreateMutation";
import useDashboardUpdateMutation from "@/api/dashboards/useDashboardUpdateMutation";
import useInsightsViewCreateMutation from "@/api/insights-views/useInsightsViewCreateMutation";
import useInsightsViewUpdateMutation from "@/api/insights-views/useInsightsViewUpdateMutation";
import {
  generateEmptyDashboard,
  regenerateAllIds,
} from "@/lib/dashboard/utils";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import { Dashboard, DASHBOARD_SCOPE } from "@/types/dashboard";
import { useDashboardStore } from "@/store/DashboardStore";
import { useActiveWorkspaceName } from "@/store/AppStore";
import { getDashboardLink } from "@/lib/dashboard/utils";

const DashboardFormSchema = z.object({
  name: z
    .string()
    .min(1, "Name is required")
    .max(100, "Name must be less than 100 characters")
    .trim(),
  description: z
    .string()
    .max(255, "Description must be less than 255 characters")
    .optional()
    .or(z.literal("")),
});

type DashboardFormData = z.infer<typeof DashboardFormSchema>;

type DashboardDialogMode = "create" | "edit" | "clone";

type DashboardDialogProps = {
  mode: DashboardDialogMode;
  projectId?: string;
  dashboard?: Dashboard;
  open: boolean;
  setOpen: (open: boolean) => void;
};

const MODE_CONFIG = {
  create: {
    title: "Create dashboard",
    buttonText: "Create dashboard",
  },
  edit: {
    title: "Edit dashboard",
    buttonText: "Update dashboard",
  },
  clone: {
    title: "Duplicate dashboard",
    buttonText: "Duplicate dashboard",
  },
} as const;

const TOAST_CONFIG = {
  create: {
    title: "Dashboard created",
    description: "Start customizing it by adding widgets.",
    actionLabel: "Add your first widget",
  },
  clone: {
    title: "Dashboard created",
    description: "Start customizing it by adding or editing widgets.",
    actionLabel: "Add a widget",
  },
  edit: {
    title: "Dashboard updated",
    description: "Your changes have been saved.",
    actionLabel: null,
  },
} as const;

const DashboardDialog: React.FC<DashboardDialogProps> = ({
  mode,
  projectId,
  dashboard,
  open,
  setOpen,
}) => {
  const navigate = useNavigate();
  const workspaceName = useActiveWorkspaceName();
  const { toast } = useToast();
  const config = MODE_CONFIG[mode];
  const isProject = Boolean(projectId);

  const workspaceCreate = useDashboardCreateMutation({
    skipDefaultError: true,
  });
  const workspaceUpdate = useDashboardUpdateMutation({
    skipDefaultError: true,
  });
  const projectCreate = useInsightsViewCreateMutation({
    skipDefaultError: true,
  });
  const projectUpdate = useInsightsViewUpdateMutation({
    skipDefaultError: true,
  });
  const create = isProject ? projectCreate : workspaceCreate;
  const update = isProject ? projectUpdate : workspaceUpdate;
  const isPending = create.isPending || update.isPending;

  const form = useForm<DashboardFormData>({
    resolver: zodResolver(DashboardFormSchema),
    mode: "onChange",
    defaultValues: {
      name:
        mode === "clone" ? `${dashboard!.name} (Copy)` : dashboard?.name || "",
      description: dashboard?.description || "",
    },
  });

  const showToast = useCallback(
    (toastMode: DashboardDialogMode) => {
      const toastConfig = TOAST_CONFIG[toastMode];
      toast({
        title: toastConfig.title,
        description: toastConfig.description,
        actions: toastConfig.actionLabel
          ? [
              <ToastAction
                variant="link"
                size="sm"
                className="px-0"
                altText={toastConfig.actionLabel}
                key="add-widget"
                onClick={() => {
                  const { onAddEditWidgetCallback, sections } =
                    useDashboardStore.getState();
                  if (onAddEditWidgetCallback && sections.length > 0) {
                    onAddEditWidgetCallback({ sectionId: sections[0].id });
                  }
                }}
              >
                <ChartLine className="mr-1.5 size-3.5" />
                {toastConfig.actionLabel}
              </ToastAction>,
            ]
          : undefined,
      });
    },
    [toast],
  );

  const handleMutationError = useCallback(
    (error: AxiosError) => {
      const statusCode = get(error, ["response", "status"]);
      const message = get(
        error,
        ["response", "data", "message"],
        error.message,
      );

      if (statusCode === HttpStatusCode.Conflict) {
        form.setError("name", {
          type: "server",
          message: "This name already exists",
        });
      } else {
        toast({
          title: "Error saving dashboard",
          description: message || "Failed to save dashboard",
          variant: "destructive",
        });
      }
    },
    [form, toast],
  );

  const openCreated = useCallback(
    (dashboardId: string) =>
      navigate(getDashboardLink(workspaceName, dashboardId, projectId)),
    [navigate, workspaceName, projectId],
  );

  const onSubmit = useCallback(
    (values: DashboardFormData) => {
      const description = values.description || "";

      if (mode === "edit") {
        update.mutate(
          { dashboard: { id: dashboard!.id, name: values.name, description } },
          {
            onSuccess: () => {
              setOpen(false);
              showToast("edit");
            },
            onError: (error: AxiosError) => handleMutationError(error),
          },
        );
        return;
      }

      const scope = isProject
        ? DASHBOARD_SCOPE.INSIGHTS
        : mode === "clone"
          ? (dashboard?.scope ?? DASHBOARD_SCOPE.WORKSPACE)
          : DASHBOARD_SCOPE.WORKSPACE;

      create.mutate(
        {
          dashboard: {
            name: values.name,
            description,
            config:
              mode === "create"
                ? generateEmptyDashboard()
                : regenerateAllIds(dashboard!.config),
            ...(isProject ? { project_id: projectId } : { scope }),
          },
        },
        {
          onSuccess: (data) => {
            trackEvent(OpikEvent.DASHBOARD_CREATED, {
              dashboard_id: data?.id,
              source: mode === "create" ? "blank" : "clone",
              dashboard_scope: scope,
              project_id: projectId,
            });
            setOpen(false);
            if (data?.id) openCreated(data.id);
            showToast(mode);
          },
          onError: (error: AxiosError) => handleMutationError(error),
        },
      );
    },
    [
      mode,
      dashboard,
      isProject,
      projectId,
      create,
      update,
      setOpen,
      openCreated,
      showToast,
      handleMutationError,
    ],
  );

  const headerDescription =
    mode === "create"
      ? isProject
        ? "Create a dashboard to track performance and quality for this project. Widgets will use the current project automatically."
        : "Build a dashboard to monitor project performance or experiment quality across your workspace."
      : mode === "clone" && dashboard
        ? `Create a copy of ${dashboard.name} to customize it without affecting the original.`
        : null;

  return (
    <Dialog open={open} onOpenChange={setOpen}>
      <DialogContent className="max-w-lg sm:max-w-screen-sm">
        <DialogHeader>
          <DialogTitle>{config.title}</DialogTitle>
          {headerDescription && (
            <DialogDescription>{headerDescription}</DialogDescription>
          )}
        </DialogHeader>

        <DialogAutoScrollBody>
          <Form {...form}>
            <form
              onSubmit={form.handleSubmit(onSubmit)}
              id="dashboard-form"
              className="flex flex-col gap-4"
            >
              <FormField
                control={form.control}
                name="name"
                render={({ field, formState }) => {
                  const validationErrors = get(formState.errors, ["name"]);

                  return (
                    <FormItem>
                      <FormLabel>Name</FormLabel>
                      <FormControl>
                        <Input
                          {...field}
                          placeholder="Dashboard name"
                          className={cn({
                            "border-destructive": Boolean(
                              validationErrors?.message,
                            ),
                          })}
                          onKeyDown={(e) => {
                            if (e.key === "Enter") {
                              e.preventDefault();
                              form.handleSubmit(onSubmit)();
                            }
                          }}
                        />
                      </FormControl>
                      <FormMessage />
                    </FormItem>
                  );
                }}
              />

              <Accordion
                type="multiple"
                defaultValue={mode === "create" ? [] : ["description"]}
                className="border-t"
              >
                <AccordionItem value="description">
                  <AccordionTrigger className="h-11 py-1.5">
                    Description
                  </AccordionTrigger>
                  <AccordionContent className="px-3">
                    <Textarea
                      {...form.register("description")}
                      placeholder="Dashboard description"
                      maxLength={255}
                    />
                  </AccordionContent>
                </AccordionItem>
              </Accordion>
            </form>
          </Form>
        </DialogAutoScrollBody>

        <DialogFooter>
          <DialogClose asChild>
            <Button variant="outline" disabled={isPending}>
              Cancel
            </Button>
          </DialogClose>

          <Button type="submit" form="dashboard-form" disabled={isPending}>
            {isPending && <Loader2 className="mr-2 size-4 animate-spin" />}
            {config.buttonText}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
};

export default DashboardDialog;
