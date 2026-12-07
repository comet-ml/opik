import { describe, expect, it } from "vitest";

import { getLogoutRedirectUrl } from "./utils";

describe("getLogoutRedirectUrl", () => {
  it("returns the identity provider logout URL from the logout response", () => {
    const url = "https://idp.example.com/logout";

    expect(getLogoutRedirectUrl({ logoutRedirectUrl: url })).toBe(url);
  });

  it.each([
    undefined,
    null,
    "",
    {},
    { logoutRedirectUrl: null },
    { logoutRedirectUrl: "" },
    { logoutRedirectUrl: 42 },
  ])("returns nothing for %j, so the caller uses its fallback", (data) => {
    expect(getLogoutRedirectUrl(data)).toBeUndefined();
  });
});
