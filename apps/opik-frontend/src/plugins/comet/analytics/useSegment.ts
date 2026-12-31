import { useEffect } from "react";
import { sendWaitingEvents } from "@/lib/analytics/tracking";

const useSegment = (username?: string) => {
  useEffect(() => {
    if (window.analytics && username) {
      window.analytics.identify(username);
      sendWaitingEvents();
    }
  }, [username]);
};

export default useSegment;
