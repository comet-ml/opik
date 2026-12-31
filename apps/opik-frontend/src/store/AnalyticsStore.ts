import { create } from "zustand";

// The analytics tools start when config.js arrives, which can be after the user has loaded.
const useAnalyticsStore = create<{ isReady: boolean }>(() => ({
  isReady: false,
}));

export default useAnalyticsStore;
