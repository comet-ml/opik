import type { AnyRouter } from "@tanstack/react-router";
import type { RouteSidebar } from "@/types/sidebar";

declare module "@tanstack/react-router" {
  interface StaticDataRouteOption {
    hideUpgradeButton?: boolean;
    title?: string;
    param?: string;
    paramValue?: string;
    hideRoot?: boolean;
    sidebar?: RouteSidebar;
  }
  interface Register {
    router: AnyRouter;
  }
}
