import ApiKeyInput from "@/shared/ApiKeyInput/ApiKeyInput";
import useUserApiKey from "@/api/auth/useUserApiKey";

const ApiKeyCard = () => {
  const apiKey = useUserApiKey();

  if (!apiKey) {
    return null;
  }

  return (
    <div className="flex flex-1 flex-col justify-between gap-4 rounded-md border bg-background p-6">
      <div className="comet-title-xs text-foreground-secondary">API key</div>
      <ApiKeyInput apiKey={apiKey} />
    </div>
  );
};

export default ApiKeyCard;
