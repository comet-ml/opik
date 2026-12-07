import { expect } from '@playwright/test';
// Chained off `prompt.fixture` rather than the index tail: that is where the
// estate's prompt lifecycle lives, and this fixture's teardown has to delete a
// prompt by the id `DELETE /v1/private/prompts/{id}` wants. Everything under
// `prompt.fixture` is imported by its spec directly, which is why this one is
// not re-exported from `fixtures/index.ts`.
import { test as baseTest } from './prompt.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';

export interface PromptVersionEnvironmentsRef {
  projectId: string;
  projectName: string;
  /** A library-prompt name the workspace does not hold — the spec CREATES it. */
  promptName: string;
  /**
   * The prefix both environment names share, and nothing already in the
   * workspace does — the needle the Environments tab search takes so the UI
   * half can assert an exact row set over a shared workspace's registry.
   */
  namePrefix: string;
  /** Two brand-new environment names, asserted absent from the registry below. */
  environments: string[];
}

export interface PromptVersionEnvironmentsFixtures {
  promptVersionEnvironments: PromptVersionEnvironmentsRef;
}

/** How many brand-new names the first version carries. */
const ENVIRONMENT_COUNT = 2;

/** `environment.maxPerWorkspace` — see the same constant in `auto-created-environments.fixture`. */
const ENVIRONMENT_CAP = 100;

/** `Environment.NAME_PATTERN` plus its 150-character cap. */
const ACCEPTED_NAME = /^[A-Za-z0-9_-]{1,150}$/;

/**
 * A prompt name and two brand-new environment names, for the non-ingestion
 * entry point into the environment registry (opik#10054).
 *
 * `PromptService.createPromptVersion` was rewritten reactive in that PR and its
 * environment registration routed through the same `EnvironmentService
 * .bulkCreate` trace ingestion uses. So a prompt version is the SECOND way a
 * name reaches the workspace registry, and the only one that is not ingestion.
 *
 * ## It plans; the spec writes
 *
 * Nothing is created here. Creating the version IS the behaviour under test —
 * the response's echoed `environments`, the registry learning them, and a
 * second plain-content save not inheriting them are all claims about that one
 * call — so it belongs in the spec.
 *
 * The fixture owns the lifecycle, which it can because it chose every name: at
 * teardown it deletes the prompt (by the id resolved from its name, never the
 * version id `create_prompt` hands back, which `DELETE /v1/private/prompts/{id}`
 * answers 404 for) and then the two environments. Environments cascade with
 * neither the project nor the run-prefix sweep in `global-teardown.ts`, and the
 * registry has a hard per-workspace cap.
 *
 * ## Premises, asserted before `use()`
 *
 * The prompt name is free, both environment names are ones the backend will
 * accept, neither is in the registry, nothing already there shares the prefix,
 * and the workspace has room. A spec that asserted "the registry holds the name"
 * over a name that was already there would pass without the write having done
 * anything at all.
 */
export const test = baseTest.extend<PromptVersionEnvironmentsFixtures>({
  promptVersionEnvironments: async ({ backendClient, project, testNamespace }, use, testInfo) => {
    const promptName = `${testNamespace}-env-prompt`;
    const namePrefix = `${testNamespace}-penv-`;
    const environments = Array.from(
      { length: ENVIRONMENT_COUNT },
      (_, i) => `${namePrefix}${String(i + 1).padStart(2, '0')}`,
    );

    expect(new Set(environments).size, 'the planned environment names are distinct').toBe(
      ENVIRONMENT_COUNT,
    );
    for (const name of environments) {
      expect(name, `'${name}' is a name the backend will accept`).toMatch(ACCEPTED_NAME);
    }

    expect(
      await backendClient.promptExistsByName(promptName, project.id),
      `'${promptName}' must not exist yet — the spec's first write is what creates the prompt`,
    ).toBe(false);

    const before = await backendClient.listEnvironments();
    const beforeNames = before.map((e) => e.name);
    for (const name of environments) {
      expect(
        beforeNames,
        `'${name}' must be a name the workspace does not know yet, or "the registry holds it" ` +
          'is true before the prompt version is ever written',
      ).not.toContain(name);
    }
    expect(
      beforeNames.filter((name) => name.toLowerCase().includes(namePrefix.toLowerCase())),
      `no environment already in the workspace may share the '${namePrefix}' prefix: the ` +
        'Environments tab search is how the UI half asserts an exact row set',
    ).toEqual([]);
    expect(
      before.length + ENVIRONMENT_COUNT,
      `the workspace must have room for ${ENVIRONMENT_COUNT} more environments under the ` +
        `${ENVIRONMENT_CAP} cap (environment.maxPerWorkspace); it holds ${before.length}`,
    ).toBeLessThanOrEqual(ENVIRONMENT_CAP);

    const ref: PromptVersionEnvironmentsRef = {
      projectId: project.id,
      projectName: project.name,
      promptName,
      namePrefix,
      environments,
    };

    await testInfo.attach('opik.promptVersionEnvironments', {
      body: JSON.stringify(ref, null, 2),
      contentType: 'application/json',
    });

    try {
      await use(ref);
    } finally {
      if (!shouldLeaveArtifacts(testInfo)) {
        // Prompt first: a version holding an environment is the relationship
        // under test, so the environment delete is the one more likely to be
        // refused while it is still referenced.
        try {
          const promptId = await backendClient.findPromptIdByName(promptName, project.id);
          if (promptId) await backendClient.deletePrompt(promptId);
        } catch (err) {
          console.warn('[promptVersionEnvironments fixture] prompt delete warning:', err);
        }
        try {
          const wanted = new Set(environments);
          const mine = (await backendClient.listEnvironments()).filter((e) => wanted.has(e.name));
          await backendClient.deleteEnvironments(mine.map((e) => e.id));
        } catch (err) {
          console.warn('[promptVersionEnvironments fixture] environment delete warning:', err);
        }
      }
    }
  },
});

export { expect } from './prompt.fixture';
