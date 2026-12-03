import { useCallback, useSyncExternalStore } from "react";

const STORAGE_KEY = (projectId: string) => `topics-seen:${projectId}`;
const SEEN_CHANGE_EVENT = "topics-seen-change";

const readSeen = (projectId: string) => {
  try {
    return localStorage.getItem(STORAGE_KEY(projectId)) !== null;
  } catch {
    return false;
  }
};

export const markTopicsSeen = (projectId: string) => {
  if (!projectId || readSeen(projectId)) return;
  try {
    localStorage.setItem(STORAGE_KEY(projectId), new Date().toISOString());
  } catch {
    return;
  }
  window.dispatchEvent(new Event(SEEN_CHANGE_EVENT));
};

// Whether this browser has shown the project's topics map. The sidebar shows Ready until it has.
const subscribe = (onChange: () => void) => {
  window.addEventListener(SEEN_CHANGE_EVENT, onChange);
  window.addEventListener("storage", onChange);
  return () => {
    window.removeEventListener(SEEN_CHANGE_EVENT, onChange);
    window.removeEventListener("storage", onChange);
  };
};

const useTopicsSeen = (projectId: string) =>
  useSyncExternalStore(
    subscribe,
    useCallback(() => readSeen(projectId), [projectId]),
  );

export default useTopicsSeen;
