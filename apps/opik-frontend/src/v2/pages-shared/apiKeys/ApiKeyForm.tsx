import { useState } from "react";
import { Button } from "@/ui/button";
import { Input } from "@/ui/input";
import { Label } from "@/ui/label";
import { useToast } from "@/ui/use-toast";
import useApiKeyCreate from "@/api/api-keys/useApiKeyCreate";

type ApiKeyFormProps = { workspaceId: string; onClose: () => void };

const ApiKeyForm = ({ workspaceId, onClose }: ApiKeyFormProps) => {
  const [name, setName] = useState("");
  const [created, setCreated] = useState(false);
  const { toast } = useToast();
  const { mutate } = useApiKeyCreate();

  const handleCreate = () => {
    mutate(
      { name, workspaceId },
      {
        onSuccess: () => {
          setCreated(true);
          toast({ description: "API key created" });
        },
        onError: (error) => {
          toast({ description: error.message, variant: "destructive" });
        },
      },
    );
    onClose();
  };

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-col gap-2">
        <Label htmlFor="api-key-name">Name</Label>
        <Input
          id="api-key-name"
          value={name}
          onChange={(event) => setName(event.target.value)}
        />
        <p className="comet-body-xs text-muted-slate">
          API keys let your application send traces to this workspace.
        </p>
      </div>
      {created && <p className="comet-body-s text-success">API key created</p>}
      <Button disabled={!name.trim()} onClick={handleCreate}>
        Create API key
      </Button>
    </div>
  );
};

export default ApiKeyForm;
