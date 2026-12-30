import React from "react";
import { Button } from "@/ui/button";

type ApiKeyLoadErrorProps = {
  retry: () => void;
};

const ApiKeyLoadError: React.FC<ApiKeyLoadErrorProps> = ({ retry }) => (
  <div className="comet-body-xs flex items-center gap-1 text-muted-slate">
    <span>Couldn&apos;t load your API key.</span>
    <Button variant="link" size="3xs" onClick={retry}>
      Try again
    </Button>
  </div>
);

export default ApiKeyLoadError;
