import React, { useCallback, useState } from "react";
import { Button } from "@/ui/button";
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/ui/dialog";
import { Input } from "@/ui/input";
import { Label } from "@/ui/label";
import useProjectCreateMutation from "@/api/projects/useProjectCreateMutation";
import { Project, PROJECT_NAME_MAX_LENGTH } from "@/types/projects";
import { Textarea } from "@/ui/textarea";
import useProjectUpdateMutation from "@/api/projects/useProjectUpdateMutation";
import { useNavigate } from "@tanstack/react-router";
import useAppStore from "@/store/AppStore";
import { EXPLAINER_ID, EXPLAINERS_MAP } from "@/v2/constants/explainers";
import ExplainerDescription from "@/shared/ExplainerDescription/ExplainerDescription";
import { useToast } from "@/ui/use-toast";
import { ToastAction } from "@/ui/toast";
import { usePermissions } from "@/contexts/PermissionsContext";

type AddEditProjectDialogProps = {
  project?: Project;
  open: boolean;
  setOpen: (open: boolean) => void;
};

const AddEditProjectDialog: React.FC<AddEditProjectDialogProps> = ({
  project,
  open,
  setOpen,
}) => {
  const navigate = useNavigate();
  const workspaceName = useAppStore((state) => state.activeWorkspaceName);
  const { toast } = useToast();

  const { mutate: createMutate, isPending: isCreating } =
    useProjectCreateMutation();
  const { mutate: updateMutate, isPending: isUpdating } =
    useProjectUpdateMutation();
  const isSubmitting = isCreating || isUpdating;
  const [name, setName] = useState(project ? project.name : "");
  const [description, setDescription] = useState(
    project ? project.description : "",
  );

  const {
    permissions: { canCreateProjects, canEditProjects },
  } = usePermissions();

  const isEdit = Boolean(project);
  const isValid = Boolean(name.length);
  const title = isEdit ? "Edit project" : "Create a new project";
  const buttonText = isEdit ? "Update project" : "Create project";

  const onProjectCreated = useCallback(
    (projectData?: { id?: string }) => {
      const explainer =
        EXPLAINERS_MAP[EXPLAINER_ID.i_created_a_project_now_what];

      toast({
        title: explainer.title,
        description: explainer.description,
        actions: [
          <ToastAction
            variant="link"
            size="sm"
            className="px-0"
            altText="Log traces to your project"
            key="Log traces to your project"
          >
            <a href={explainer.docLink} target="_blank" rel="noreferrer">
              Log traces to your project
            </a>
          </ToastAction>,
        ],
      });

      if (projectData?.id) {
        navigate({
          to: "/$workspaceName/projects/$projectId/home",
          params: {
            projectId: projectData.id,
            workspaceName,
          },
        });
      }
    },
    [navigate, toast, workspaceName],
  );

  const submitHandler = useCallback(() => {
    if (isSubmitting) return;

    if (isEdit) {
      updateMutate(
        {
          project: {
            id: project!.id,
            description,
          },
        },
        {
          onSuccess: () => setOpen(false),
        },
      );
    } else {
      createMutate(
        {
          project: {
            name,
            ...(description && { description }),
          },
        },
        {
          onSuccess: (projectData) => {
            setOpen(false);
            onProjectCreated(projectData);
          },
        },
      );
    }
  }, [
    createMutate,
    description,
    isEdit,
    isSubmitting,
    name,
    onProjectCreated,
    project,
    setOpen,
    updateMutate,
  ]);

  return (
    <Dialog
      open={open && (isEdit ? canEditProjects : canCreateProjects)}
      onOpenChange={setOpen}
    >
      <DialogContent className="max-w-lg sm:max-w-[560px]">
        <DialogHeader>
          <DialogTitle>{title}</DialogTitle>
        </DialogHeader>
        {!isEdit && (
          <ExplainerDescription
            className="mb-4"
            {...EXPLAINERS_MAP[
              EXPLAINER_ID.why_would_i_want_to_create_a_new_project
            ]}
          />
        )}
        <div className="flex flex-col gap-2 pb-4">
          <Label htmlFor="projectName">Name</Label>
          <Input
            id="projectName"
            placeholder="Project name"
            disabled={isEdit}
            value={name}
            onChange={(event) => setName(event.target.value)}
            maxLength={PROJECT_NAME_MAX_LENGTH}
          />
        </div>
        <div className="flex flex-col gap-2 pb-4">
          <Label htmlFor="projectDescription">Description</Label>
          <Textarea
            id="projectDescription"
            placeholder="Project description"
            value={description}
            onChange={(event) => setDescription(event.target.value)}
            maxLength={255}
          />
        </div>
        <DialogFooter>
          <DialogClose asChild>
            <Button variant="outline">Cancel</Button>
          </DialogClose>
          <Button
            type="submit"
            disabled={!isValid || isSubmitting}
            onClick={submitHandler}
          >
            {buttonText}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
};

export default AddEditProjectDialog;
