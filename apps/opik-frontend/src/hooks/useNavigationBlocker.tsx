import { useCallback, useEffect, useRef, useState, type JSX } from "react";
import { useBlocker } from "@tanstack/react-router";
import isFunction from "lodash/isFunction";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/ui/dialog";
import { Button } from "@/ui/button";
import { holdBrowserBack, releaseBrowserBack } from "@/lib/browserBackGuard";

export interface UseNavigationBlockerOptions {
  condition: boolean;
  title?: string;
  description?: string;
  confirmText?: string;
  cancelText?: string;
  onSaveAndLeave?: (proceed: () => void, cancel: () => void) => void;
  saveAndLeaveText?: string;
  onLeave?: () => void;
  blockBrowserHistory?: boolean;
}

export interface UseNavigationBlockerResult {
  DialogComponent: JSX.Element;
  confirmLeave: (leave?: () => void) => void;
}

const useNavigationBlocker = ({
  condition,
  title = "Unsaved changes",
  description = "Are you sure you want to leave?",
  confirmText = "Leave",
  cancelText = "Stay",
  onSaveAndLeave,
  saveAndLeaveText = "Save and leave",
  onLeave,
  blockBrowserHistory = false,
}: UseNavigationBlockerOptions): UseNavigationBlockerResult => {
  const [showDialog, setShowDialog] = useState(false);
  const isBrowserPopHeld = useRef(false);
  const leaveInstead = useRef<(() => void) | undefined>(undefined);

  const { proceed, reset, status } = useBlocker({
    condition,
  });

  useEffect(() => {
    if (status === "blocked") {
      setShowDialog(true);
    }
  }, [status]);

  useEffect(() => {
    const handleBeforeUnload = (event: BeforeUnloadEvent) => {
      if (condition) {
        event.preventDefault();
        event.returnValue = "";
      }
    };

    window.addEventListener("beforeunload", handleBeforeUnload);

    return () => {
      window.removeEventListener("beforeunload", handleBeforeUnload);
    };
  }, [condition]);

  useEffect(() => {
    if (!condition || !blockBrowserHistory) return;

    const href = window.location.href;
    const state = window.history.state;
    return holdBrowserBack(() => {
      // The router never saw this Back, so the entry goes back through
      // History.prototype: the router's patched window.history.pushState would
      // start a load inside popstate, which React renders eagerly.
      History.prototype.pushState.call(window.history, state, "", href);
      isBrowserPopHeld.current = true;
      setShowDialog(true);
    });
  }, [condition, blockBrowserHistory]);

  const confirmLeave = useCallback((leave?: () => void) => {
    leaveInstead.current = leave;
    setShowDialog(true);
  }, []);

  const handleConfirmNavigation = useCallback(() => {
    setShowDialog(false);
    const leave = leaveInstead.current ?? onLeave;
    leaveInstead.current = undefined;
    leave?.();
    if (status === "blocked") {
      proceed();
    }
    if (isBrowserPopHeld.current) {
      isBrowserPopHeld.current = false;
      releaseBrowserBack();
    }
  }, [status, proceed, onLeave]);

  const handleCancelNavigation = useCallback(() => {
    if (status === "blocked") {
      reset();
    }
    isBrowserPopHeld.current = false;
    leaveInstead.current = undefined;
    setShowDialog(false);
  }, [status, reset]);

  const handleSaveAndLeave = useCallback(() => {
    if (!onSaveAndLeave) return;

    setShowDialog(false);
    onSaveAndLeave(
      () => {
        if (status === "blocked") {
          proceed();
        }
      },
      () => {
        if (status === "blocked") {
          reset();
        }
      },
    );
  }, [onSaveAndLeave, status, proceed, reset]);

  const showSaveAndLeave = isFunction(onSaveAndLeave);

  const DialogComponent = (
    <Dialog
      open={showDialog}
      onOpenChange={(open) => !open && handleCancelNavigation()}
    >
      <DialogContent className="max-w-lg sm:max-w-[560px]">
        <DialogHeader>
          <DialogTitle>{title}</DialogTitle>
          <DialogDescription>{description}</DialogDescription>
        </DialogHeader>
        <DialogFooter>
          <Button variant="outline" onClick={handleCancelNavigation}>
            {cancelText}
          </Button>
          {showSaveAndLeave && <div className="flex-auto"></div>}
          <Button variant="destructive" onClick={handleConfirmNavigation}>
            {confirmText}
          </Button>
          {showSaveAndLeave && (
            <Button variant="default" onClick={handleSaveAndLeave}>
              {saveAndLeaveText}
            </Button>
          )}
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );

  return {
    DialogComponent,
    confirmLeave,
  };
};

export default useNavigationBlocker;
