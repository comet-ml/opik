import { test, expect } from '../../fixtures/prompt-version-environments.fixture';
import { ConfigurationPage } from '@e2e/pom/configuration.page';

/**
 * A prompt version carrying brand-new environment names registers them in the
 * workspace registry, and a later plain-content save does not inherit them —
 * opik#10054, OPIK-9508.
 *
 * ## Why this is a second spec and not more of the first
 *
 * 10054 rewrote `PromptService.createPromptVersion` reactive and routed its
 * environment registration through the same `EnvironmentService.bulkCreate`
 * that trace ingestion uses. That makes a prompt version the SECOND way a name
 * reaches the registry — and the only one that is not ingestion. The estate's
 * prompt-library specs cover version creation thoroughly, but none of them
 * passes `environments`, so this entry point had no test at all.
 *
 * It is also the half that fails silently: if the registration is dropped, the
 * version still saves and the prompt page still renders, and the only symptom is
 * that the user's environment never appears in any filter or in the Environments
 * tab. Nothing errors.
 *
 * ## What is asserted
 *
 *  - **The create response echoes both names.** Asserted as the whole set, not
 *    as membership: a backend that echoed one and registered the other is the
 *    bug a `toContain` would miss.
 *  - **Both names reach the registry.** Polled, because `bulkCreate` runs beside
 *    the version write rather than inside it. The fixture proved neither name
 *    was there beforehand, so this cannot pass without the write.
 *  - **A second, content-only save makes its own commit and carries no
 *    environment.** `isPlainContentSave` is the branch 10054 added beside the
 *    environment one, so the two have to be exercised together: a build that
 *    copied the previous version's environments onto every later save would
 *    silently move ownership of a user's environment to a commit they did not
 *    assign it to. Asserted on BOTH versions read back from the server, so
 *    "only the first carries them" is a claim about the pair.
 *  - **The Environments tab lists both.** The registry's only user-visible
 *    surface, which is `configuration.environment-list`.
 *
 * ## Not claimed
 *
 * **Assigning an environment to a version through the UI.** That is
 * `PATCH .../environments` (`PromptVersionEnvironmentUpdate`) and a different
 * control; this spec drives the create path only, which is what 10054 rewrote.
 */

/** How long `bulkCreate` may take to reach the registry after the version write. */
const REGISTERED_TIMEOUT_MS = 90_000;

const FIRST_TEMPLATE = 'Answer as the {{persona}} would: {{question}}';
const SECOND_TEMPLATE = 'Answer briefly, as the {{persona}} would: {{question}}';

test.describe(
  'Configuration — the environment registry from a prompt version',
  { tag: ['@t2-cuj', '@area:configuration'] },
  () => {
    test(
      'a prompt version naming new environments registers them, and a later content-only save carries none',
      {
        tag: [
          '@cap:configuration.environment-auto-register',
          '@cap:configuration.environment-list',
        ],
      },
      async ({ promptVersionEnvironments, backendClient, page }) => {
        const seed = promptVersionEnvironments;
        const configuration = new ConfigurationPage(page);
        const expectedEnvironments = [...seed.environments].sort();

        const first = await test.step('Create the prompt with a version naming two brand-new environments', async () => {
          const version = await backendClient.createPromptVersion({
            name: seed.promptName,
            template: FIRST_TEMPLATE,
            projectId: seed.projectId,
            environments: seed.environments,
          });

          // `environments` is absent-or-empty-distinguishing on the ref: a
          // server that answered no field at all is a different failure from
          // one that answered an empty set, and both are wrong here.
          expect(
            version.environments,
            'the create response carries an environments field at all',
          ).not.toBeNull();
          expect(
            [...version.environments!].sort(),
            'and it echoes exactly the two names the write asked for — a response naming one ' +
              'of them is the shape a membership check would pass',
          ).toEqual(expectedEnvironments);
          expect(version.commit, 'the first commit has a short id').not.toBeNull();
          return version;
        });

        await test.step('Both names reach the workspace registry', async () => {
          // Beside the write, not inside it, hence the poll. The fixture
          // asserted neither name was in the registry before this test ran, so
          // a green step here is the prompt write's doing and nothing else's.
          await expect
            .poll(
              async () => {
                const registered = new Set(
                  (await backendClient.listEnvironments()).map((e) => e.name),
                );
                return seed.environments.filter((name) => !registered.has(name));
              },
              {
                message:
                  'a prompt version is the non-ingestion entry point into the registry — both ' +
                  'names must land, and nothing errors if they do not',
                timeout: REGISTERED_TIMEOUT_MS,
                intervals: [2_000, 2_000, 5_000],
              },
            )
            .toEqual([]);
        });

        await test.step('A content-only second save makes its own commit and inherits no environment', async () => {
          const second = await backendClient.createPromptVersion({
            name: seed.promptName,
            template: SECOND_TEMPLATE,
            projectId: seed.projectId,
          });
          expect(
            second.commit,
            'the second save committed rather than being deduped onto the first',
          ).not.toBe(first.commit);

          const prompt = await backendClient.getPromptByName(seed.promptName, seed.projectId);
          const versions = await backendClient.listPromptVersions(prompt.id);
          expect(
            versions.map((v) => v.commit).sort(),
            'the prompt holds exactly the two commits this test wrote — a third would mean the ' +
              'environment branch created a version of its own',
          ).toEqual([first.commit, second.commit].sort());

          const readFirst = versions.find((v) => v.commit === first.commit);
          const readSecond = versions.find((v) => v.commit === second.commit);
          expect(readFirst, 'the first commit is still readable').toBeDefined();
          expect(readSecond, 'the second commit is readable').toBeDefined();
          expect(
            [...(readFirst!.environments ?? [])].sort(),
            'the version that asked for the environments still owns them',
          ).toEqual(expectedEnvironments);
          expect(
            readSecond!.environments ?? [],
            'and the content-only save owns none — inheriting them would move a user\'s ' +
              'environment onto a commit they never assigned it to',
          ).toEqual([]);
        });

        await test.step('The Environments tab lists both names', async () => {
          const wanted = new Set(seed.environments);
          const mine = (await backendClient.listEnvironments()).filter((e) => wanted.has(e.name));
          expect(
            mine.map((e) => e.name).sort(),
            'the registry read the UI will render holds both',
          ).toEqual(expectedEnvironments);

          await configuration.gotoEnvironments();
          // Searched, so the answer is an exact set over a shared workspace's
          // registry; the fixture asserted no pre-existing name shares the
          // prefix.
          await configuration.searchEnvironments(seed.namePrefix);
          await expect(
            configuration.environmentRows,
            'the searched table holds exactly the two environments the prompt version created',
          ).toHaveCount(seed.environments.length);
          expect(
            await configuration.readEnvironmentIdsOnPage(),
            'and they are the very rows the registry answered, by id',
          ).toEqual(mine.map((e) => e.id).sort());

          for (const environment of mine) {
            await expect(
              configuration.environmentNameCell(environment.id),
              `'${environment.name}' is rendered in its own row's Name cell`,
            ).toContainText(environment.name);
          }
        });
      },
    );
  },
);
