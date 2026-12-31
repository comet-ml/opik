import { createContext, useContext } from "react";

export const NEW_DESIGN_STORAGE_KEY = "opik-new-design";

export const readNewDesignSwitch = () => {
  try {
    return localStorage.getItem(NEW_DESIGN_STORAGE_KEY) === "true";
  } catch {
    return false;
  }
};

// The switch is the default value, so no provider is needed at the root. Wrapping
// a page in <NewDesignContext.Provider value> turns the new look on for that page.
export const NewDesignContext = createContext(readNewDesignSwitch());

export const useNewDesign = () => useContext(NewDesignContext);
