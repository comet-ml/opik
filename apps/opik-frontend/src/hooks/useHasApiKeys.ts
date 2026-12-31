import usePluginsStore from "@/store/PluginsStore";

// False on open-source Opik, which has no sign-in and so no API keys.
const useHasApiKeys = () => usePluginsStore((state) => !!state.getUserApiKey);

export default useHasApiKeys;
