// One held handler is enough: only one drawer can be open at a time.
let heldPopHandler: (() => void) | undefined;
let letNextPopThrough = false;
let isInstalled = false;

// Chrome runs listeners on window in the order they were added, whatever their
// capture flag, and the router adds its own popstate listener when it is
// created. Installed any later, a held Back would reach the router first.
export const installBrowserBackGuard = () => {
  if (isInstalled) return;
  isInstalled = true;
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
