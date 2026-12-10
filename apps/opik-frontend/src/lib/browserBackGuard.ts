let heldPopHandler: (() => void) | undefined;
let letNextPopThrough = false;

// Chrome runs listeners on window in the order they were added, whatever their
// capture flag, and the router adds its own popstate listener when it is
// created. Installed any later, a held Back would reach the router first.
export const installBrowserBackGuard = () => {
  window.addEventListener("popstate", (event) => {
    if (letNextPopThrough) {
      letNextPopThrough = false;
      return;
    }
    if (!heldPopHandler) return;
    event.stopImmediatePropagation();
    heldPopHandler();
  });
};

export const holdBrowserBack = (handler: () => void) => {
  heldPopHandler = handler;
  return () => {
    if (heldPopHandler === handler) heldPopHandler = undefined;
  };
};

export const releaseBrowserBack = () => {
  letNextPopThrough = true;
  window.history.back();
};
