import { isOnPremise, isProduction, loadScript } from "@/plugins/comet/utils";

export type ReoIdentityType =
  | "email"
  | "github"
  | "linkedin"
  | "gmail"
  | "userID";

export interface ReoIdentity {
  username: string;
  type: ReoIdentityType;
  other_identities?: Array<{
    username: string;
    type: ReoIdentityType;
  }>;
  firstname?: string;
  lastname?: string;
  company?: string;
}

declare global {
  interface Window {
    Reo?: {
      init: (config: { clientID: string }) => void;
      identify: (identity: ReoIdentity) => void;
    };
  }
}

// The user can load before the Reo script does, so the latest identity waits for it.
let latestIdentity: ReoIdentity | undefined;

export const initReo = (clientId?: string) => {
  if (clientId && isProduction() && !isOnPremise()) {
    loadScript(`https://static.reo.dev/${clientId}/reo.js`).then(
      () => {
        window.Reo?.init({ clientID: clientId });
        if (latestIdentity) window.Reo?.identify(latestIdentity);
      },
      () => {
        // Blocked by the browser or offline: Opik works without it
      },
    );
  }
};

export const identifyReoUser = (identity: ReoIdentity) => {
  latestIdentity = identity;
  if (window.Reo && isProduction() && !isOnPremise()) {
    window.Reo.identify(identity);
  }
};
