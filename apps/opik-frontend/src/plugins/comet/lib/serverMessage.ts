import get from "lodash/get";

// the Comet backend reports an error as `message` or `msg`, depending on the endpoint
export const getServerMessage = (error: unknown, fallback: string): string => {
  const data = get(error, ["response", "data"]);
  const message = get(data, "message") || get(data, "msg");

  return typeof message === "string" && message ? message : fallback;
};
