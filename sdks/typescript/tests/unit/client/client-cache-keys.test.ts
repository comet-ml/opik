import { Opik } from "opik";
import { getGlobalCache } from "@/prompt/promptCache";
import { getGlobalBlueprintRegistry } from "@/agent-config/blueprintCache";
import { trackStorage } from "@/decorators/track";
import * as OpikApi from "@/rest_api/api";
import { createMockHttpResponsePromise, mockWorkspaceNameLookup } from "../../mockUtils";

type ClientOptions = {
  workspaceName: string;
  apiUrl?: string;
  apiKey?: string;
  projectName?: string;
  headers?: Record<string, string>;
};

function resolveWorkspaceTo(client: Opik, workspace: string | Error) {
  return vi.spyOn(client.api.check, "getWorkspaceName").mockImplementation(() =>
    workspace instanceof Error
      ? (Promise.reject(workspace) as ReturnType<typeof client.api.check.getWorkspaceName>)
      : createMockHttpResponsePromise({ workspaceName: workspace } as OpikApi.WorkspaceNameHolder)
  );
}

function makeClient(template: string, model: string, options: ClientOptions) {
  const client = new Opik({
    apiUrl: "http://127.0.0.1:9/api",
    projectName: "agent",
    ...options,
  });
  vi.spyOn(client.api.projects, "retrieveProject").mockImplementation(() =>
    createMockHttpResponsePromise({ id: "project-id", name: "agent" } as OpikApi.ProjectPublic)
  );
  vi.spyOn(client.api.prompts, "getPrompts").mockImplementation(() =>
    createMockHttpResponsePromise({
      content: [{ id: "prompt-id", name: "system", templateStructure: "text" }],
    } as OpikApi.PromptPagePublic)
  );
  const retrieve = vi.spyOn(client.api.prompts, "retrievePromptVersion").mockImplementation(() =>
    createMockHttpResponsePromise({
      id: "version-id",
      promptId: "prompt-id",
      commit: "abc12345",
      template,
      type: "mustache",
      templateStructure: "text",
    } as OpikApi.PromptVersionDetail)
  );
  const getByEnv = vi.spyOn(client.api.agentConfigs, "getBlueprintByEnv").mockImplementation(() =>
    createMockHttpResponsePromise({
      id: `bp-${model}`,
      type: "blueprint",
      values: [{ key: "model", value: model, type: "string" }],
    } as OpikApi.AgentBlueprintPublic)
  );
  return { client, retrieve, getByEnv };
}

function insideTrack<T>(fn: () => Promise<T>): Promise<T> {
  return trackStorage.run(
    { span: { update: vi.fn() }, trace: { update: vi.fn() } } as unknown as Parameters<
      typeof trackStorage.run
    >[0],
    fn
  );
}

describe("prompt and config caches across clients", () => {
  beforeEach(() => {
    getGlobalCache().clear();
    getGlobalBlueprintRegistry().clear();
    mockWorkspaceNameLookup();
  });

  it("gives each workspace its own prompt", async () => {
    const a = makeClient("template of a", "model-a", { workspaceName: "workspace-a" });
    const b = makeClient("template of b", "model-b", { workspaceName: "workspace-b" });

    expect((await a.client.getPrompt({ name: "system" }))?.prompt).toBe("template of a");
    expect((await b.client.getPrompt({ name: "system" }))?.prompt).toBe("template of b");
    expect(b.retrieve).toHaveBeenCalledTimes(1);
  });

  it("gives each server its own prompt when both use the workspace default", async () => {
    const a = makeClient("template of a", "model-a", { workspaceName: "default" });
    const b = makeClient("template of b", "model-b", { workspaceName: "default", apiUrl: "http://127.0.0.2:9/api" });

    expect((await a.client.getPrompt({ name: "system" }))?.prompt).toBe("template of a");
    expect((await b.client.getPrompt({ name: "system" }))?.prompt).toBe("template of b");
  });

  it.each([
    ["the same settings", {}],
    ["another API key", { apiKey: "other-key" }],
    ["the URL with a trailing slash", { apiUrl: "http://127.0.0.1:9/api/" }],
  ])("shares the cache between two clients of one workspace with %s", async (_label, override) => {
    const a = makeClient("template", "model", { workspaceName: "workspace", apiKey: "key" });
    const b = makeClient("template", "model", { workspaceName: "workspace", apiKey: "key", ...override });

    await a.client.getPrompt({ name: "system" });
    expect((await b.client.getPrompt({ name: "system" }))?.prompt).toBe("template");

    expect(b.retrieve).not.toHaveBeenCalled();
  });

  it("gives each workspace its own config", async () => {
    const a = makeClient("t", "model-a", { workspaceName: "workspace-a" });
    const b = makeClient("t", "model-b", { workspaceName: "workspace-b" });
    const fallback = { model: "fallback" };

    const configA = await insideTrack(() => a.client.getOrCreateConfig({ fallback }));
    const configB = await insideTrack(() => b.client.getOrCreateConfig({ fallback }));

    expect(configA.model).toBe("model-a");
    expect(configB.model).toBe("model-b");
    expect(b.getByEnv).toHaveBeenCalledTimes(1);
  });

  it("keys the cache by the workspace header when one is set", async () => {
    const a = makeClient("template of a", "model-a", { workspaceName: "workspace" });
    const b = makeClient("template of b", "model-b", {
      workspaceName: "workspace",
      headers: { "comet-workspace": "workspace-b" },
    });
    const c = makeClient("template of b", "model-b", { workspaceName: "workspace-b" });
    const fallback = { model: "fallback" };

    expect((await a.client.getPrompt({ name: "system" }))?.prompt).toBe("template of a");
    expect((await b.client.getPrompt({ name: "system" }))?.prompt).toBe("template of b");
    expect((await insideTrack(() => a.client.getOrCreateConfig({ fallback }))).model).toBe("model-a");
    expect((await insideTrack(() => b.client.getOrCreateConfig({ fallback }))).model).toBe("model-b");
    await c.client.getPrompt({ name: "system" });
    expect(c.retrieve).not.toHaveBeenCalled();
  });

  it("requests the config from the workspace set through a header", async () => {
    const json = (body: unknown) =>
      new Response(JSON.stringify(body), { status: 200, headers: { "content-type": "application/json" } });
    const fetchSpy = vi.spyOn(globalThis, "fetch").mockImplementation(async (url, init) => {
      const workspace = new Headers(init?.headers).get("comet-workspace");
      return String(url).endsWith("/projects/retrieve")
        ? json({ id: "project-id", name: "agent" })
        : json({
            id: `bp-${workspace}`,
            type: "blueprint",
            values: [{ key: "model", value: `model of ${workspace}`, type: "string" }],
          });
    });
    const options = { apiUrl: "http://127.0.0.1:9/api", projectName: "agent" };
    const a = new Opik({ ...options, workspaceName: "default", headers: { "Comet-Workspace": "team-b" } });
    const b = new Opik({ ...options, workspaceName: "team-b" });
    const fallback = { model: "fallback" };

    try {
      expect((await insideTrack(() => a.getOrCreateConfig({ fallback }))).model).toBe("model of team-b");
      const requests = fetchSpy.mock.calls.length;
      expect((await insideTrack(() => b.getOrCreateConfig({ fallback }))).model).toBe("model of team-b");
      expect(fetchSpy).toHaveBeenCalledTimes(requests);
    } finally {
      fetchSpy.mockRestore();
    }
  });

  it("keeps config entries apart when a name contains the old separator", () => {
    const registry = getGlobalBlueprintRegistry();

    expect(registry.getOrCreate("project", "a::b", null)).not.toBe(registry.getOrCreate("project::a", "b", null));
  });

  describe("workspace default with an API key", () => {
    it("looks up the workspace when the API key is set through a header", async () => {
      const { client } = makeClient("template", "model", {
        workspaceName: "default",
        apiKey: "",
        headers: { Authorization: "key" },
      });
      const lookup = resolveWorkspaceTo(client, "workspace");

      await client.getPrompt({ name: "system" });

      expect(lookup).toHaveBeenCalledTimes(1);
    });

    it("gives keys of different workspaces their own prompt and config", async () => {
      const a = makeClient("template of a", "model-a", { workspaceName: "default", apiKey: "key-a" });
      const b = makeClient("template of b", "model-b", { workspaceName: "default", apiKey: "key-b" });
      resolveWorkspaceTo(a.client, "workspace-a");
      resolveWorkspaceTo(b.client, "workspace-b");
      const fallback = { model: "fallback" };

      expect((await a.client.getPrompt({ name: "system" }))?.prompt).toBe("template of a");
      expect((await b.client.getPrompt({ name: "system" }))?.prompt).toBe("template of b");
      expect((await insideTrack(() => a.client.getOrCreateConfig({ fallback }))).model).toBe("model-a");
      expect((await insideTrack(() => b.client.getOrCreateConfig({ fallback }))).model).toBe("model-b");
    });

    it("looks up the workspace again after the API key header changes", async () => {
      const { client, retrieve } = makeClient("template", "model", { workspaceName: "default", apiKey: "key-a" });
      const lookup = resolveWorkspaceTo(client, "workspace-a");
      await client.getPrompt({ name: "system" });
      await client.getPrompt({ name: "system" });
      expect(lookup).toHaveBeenCalledTimes(1);

      resolveWorkspaceTo(client, "workspace-b");
      client.api.setHeaders({ authorization: "key-b" });
      await client.getPrompt({ name: "system" });

      expect(retrieve).toHaveBeenCalledTimes(2);
    });

    it("shares the cache between keys of one workspace", async () => {
      const a = makeClient("template", "model", { workspaceName: "default", apiKey: "key-a" });
      const b = makeClient("template", "model", { workspaceName: "default", apiKey: "key-b" });
      resolveWorkspaceTo(a.client, "workspace");
      resolveWorkspaceTo(b.client, "workspace");

      await a.client.getPrompt({ name: "system" });
      await b.client.getPrompt({ name: "system" });

      expect(b.retrieve).not.toHaveBeenCalled();
    });

    it.each([
      ["no API key", { workspaceName: "default", apiKey: "" }],
      ["an explicit workspace", { workspaceName: "workspace", apiKey: "key" }],
    ])("sends no workspace lookup with %s", async (_label, options) => {
      const { client } = makeClient("template", "model", options);
      const lookup = resolveWorkspaceTo(client, "workspace");

      await client.getPrompt({ name: "system" });

      expect(lookup).not.toHaveBeenCalled();
    });

    it("reads its own prompt when the lookup fails", async () => {
      const a = makeClient("template of a", "model-a", { workspaceName: "default", apiKey: "key-a" });
      const b = makeClient("template of b", "model-b", { workspaceName: "default", apiKey: "" });
      const lookup = resolveWorkspaceTo(a.client, new Error("unavailable"));

      await b.client.getPrompt({ name: "system" });

      expect((await a.client.getPrompt({ name: "system" }))?.prompt).toBe("template of a");
      expect((await a.client.getPrompt({ name: "system" }))?.prompt).toBe("template of a");
      expect(lookup).toHaveBeenCalledTimes(1);
    });

    it("sends one lookup for parallel first calls", async () => {
      const { client } = makeClient("template", "model", { workspaceName: "default", apiKey: "key" });
      const lookup = resolveWorkspaceTo(client, "workspace");

      const prompts = await Promise.all(Array.from({ length: 8 }, () => client.getPrompt({ name: "system" })));

      expect(new Set(prompts.map((prompt) => prompt?.prompt))).toEqual(new Set(["template"]));
      expect(lookup).toHaveBeenCalledTimes(1);
      expect(lookup).toHaveBeenCalledWith(expect.objectContaining({ timeoutInSeconds: 5, maxRetries: 0 }));
    });
  });

  describe("headers changed with api.setHeaders while a read is in progress", () => {
    type Options = { headers?: Record<string, unknown> } | undefined;
    const sentWorkspace = (options: Options) => String(options?.headers?.["Comet-Workspace"] ?? "workspace-a");

    function switchingClient() {
      const { client, retrieve, getByEnv } = makeClient("unused", "unused", { workspaceName: "workspace-a" });
      retrieve.mockImplementation((_request, options) =>
        createMockHttpResponsePromise({
          id: "version-id",
          promptId: "prompt-id",
          commit: "abc12345",
          template: `template of ${sentWorkspace(options as Options)}`,
          type: "mustache",
          templateStructure: "text",
        } as OpikApi.PromptVersionDetail)
      );
      getByEnv.mockImplementation((_env, _projectId, _request, options) =>
        createMockHttpResponsePromise({
          id: `bp-${sentWorkspace(options as Options)}`,
          type: "blueprint",
          values: [{ key: "model", value: `model of ${sentWorkspace(options as Options)}`, type: "string" }],
        } as OpikApi.AgentBlueprintPublic)
      );
      const switchOnProjectLookup = () =>
        vi.spyOn(client.api.projects, "retrieveProject").mockImplementationOnce(() => {
          client.api.setHeaders({ "Comet-Workspace": "workspace-b" });
          return createMockHttpResponsePromise({ id: "project-id", name: "agent" } as OpikApi.ProjectPublic);
        });
      return { client, retrieve, switchOnProjectLookup };
    }

    it("keeps a prompt in the workspace the read started in", async () => {
      const a = switchingClient();
      a.switchOnProjectLookup();
      const other = makeClient("template of workspace-a", "model-a", { workspaceName: "workspace-a" });

      expect((await a.client.getPrompt({ name: "system" }))?.prompt).toBe("template of workspace-a");
      expect((await other.client.getPrompt({ name: "system" }))?.prompt).toBe("template of workspace-a");
    });

    it("refreshes a prompt in the workspace it was read in", async () => {
      const a = switchingClient();
      await a.client.getPrompt({ name: "system" });
      a.client.api.setHeaders({ "Comet-Workspace": "workspace-b" });

      const entries = (getGlobalCache() as unknown as { entries: Map<string, { refreshCallback?: () => Promise<unknown> }> })
        .entries;
      for (const entry of entries.values()) await entry.refreshCallback?.();

      expect(sentWorkspace(a.retrieve.mock.calls.at(-1)?.[1] as Options)).toBe("workspace-a");
    });

    it("keeps a config in the workspace the read started in", async () => {
      const a = switchingClient();
      a.switchOnProjectLookup();
      const other = makeClient("template of workspace-a", "model of workspace-a", { workspaceName: "workspace-a" });
      const fallback = { model: "fallback" };

      expect((await insideTrack(() => a.client.getOrCreateConfig({ fallback }))).model).toBe("model of workspace-a");
      expect((await insideTrack(() => other.client.getOrCreateConfig({ fallback }))).model).toBe("model of workspace-a");
      expect(other.getByEnv).not.toHaveBeenCalled();
    });

    it("tags a config version in the workspace the call started in", async () => {
      const a = switchingClient();
      a.switchOnProjectLookup();
      vi.spyOn(a.client.api.agentConfigs, "getBlueprintByName").mockImplementation(() =>
        createMockHttpResponsePromise({ id: "bp-1", type: "blueprint", values: [] } as OpikApi.AgentBlueprintPublic)
      );
      const retrieveProject = vi.spyOn(a.client.api.projects, "retrieveProject");
      const createOrUpdateEnvs = vi
        .spyOn(a.client.api.agentConfigs, "createOrUpdateEnvs")
        .mockImplementation(() => createMockHttpResponsePromise(undefined));

      await a.client.setConfigEnv({ version: "v1", env: "prod" });

      expect(sentWorkspace(retrieveProject.mock.calls.at(-1)?.[1] as Options)).toBe("workspace-a");
      expect(sentWorkspace(createOrUpdateEnvs.mock.calls[0]?.[1] as Options)).toBe("workspace-a");
    });
  });
});
