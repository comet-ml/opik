import React, { useState } from "react";

import { RouteSidebarAction } from "@/types/sidebar";

const useSidebarAction = (action?: RouteSidebarAction, projectId?: string) => {
  const [open, setOpen] = useState(false);
  const [key, setKey] = useState(0);

  if (!action) return undefined;

  const openDialog = () => {
    setKey((value) => value + 1);
    setOpen(true);
  };

  return {
    label: action.label,
    openDialog,
    dialog: (
      <action.Dialog
        key={key}
        open={open}
        setOpen={setOpen}
        projectId={projectId}
      />
    ),
  };
};

export default useSidebarAction;
