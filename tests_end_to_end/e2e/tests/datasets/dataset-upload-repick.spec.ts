import { test, expect } from '@e2e/fixtures';
import { DatasetsPage } from '@e2e/pom/datasets.page';

/**
 * Clearing the dropzone's chip and attaching a DIFFERENT file uploads the
 * second file's rows (opik#9976 · OPIK-9329).
 *
 * That PR swapped `CreateDatasetSidebar`'s `DatasetCsvDropzone` for the new
 * shared `FileDropzone`, which renders the attached file's chip **instead of**
 * the whole drop target — unmounting the `input[type=file]` the moment a file
 * is picked. So "clear the chip and pick another" is a path that did not exist
 * before this release: it is the one place a `setInputFiles`-style flow has to
 * wait for the input to come BACK, and the one place the component holds two
 * files' worth of state in a single sidebar session.
 *
 * `dataset-upload-rejection.spec.ts` covers the happy attach and the three
 * server rejections, but it opens a fresh sidebar per case and never re-picks,
 * so nothing in the estate walks this path.
 *
 * The assertion is on the ITEMS the dataset ends up holding, read back over the
 * API. Two files, differing in both row count and row content, so the dataset
 * cannot satisfy it by accident: the discarded file has two rows and the kept
 * one has three, and every value names the file it came from.
 *
 * **Deliberately NOT asserted: the Name field.** The derived name stays on the
 * DISCARDED file — `useDatasetForm.handleFileSelect` only derives a name
 * `if (!name.trim())`, and `FileDropzone.clearFile` resets the file but not the
 * name, so a cleared machine-derived name is never replaced. This run's
 * exploration flagged that as suspicious (medium-high: reproduced twice,
 * mechanism identified) but not as settled — the `!name.trim()` guard exists to
 * protect a name the USER typed, and whoever wrote it may not have considered
 * the machine-derived case. Whichever way that is decided, the contents are
 * never wrong, which is the part this spec pins. Cementing either answer about
 * the label before someone owns the decision would make this spec the reason
 * the fix is hard to ship.
 *
 * The spec therefore READS the name rather than predicting it, and both file
 * names are inside the run namespace so the dataset is swept whichever file the
 * name came from.
 */
test.describe(
  'Datasets — re-picking a file in the upload dropzone',
  { tag: ['@t2-cuj', '@area:datasets'] },
  () => {
    /** One UI round trip with a create, an upload and an asynchronous read-back. */
    test.setTimeout(180_000);

    test(
      'clearing the chip and attaching a different file stores the second file rows',
      { tag: ['@cap:datasets.upload-file-items'] },
      async ({ datasetRepickFiles, project, backendClient, registerDatasetCleanup, page }) => {
        const datasets = new DatasetsPage(page);
        const { first, second } = datasetRepickFiles;

        await test.step('Open the create-dataset sidebar in upload mode', async () => {
          await datasets.goto(project.id);
          await datasets.waitForReady();
          await datasets.clickUploadAFile();
          await expect(
            datasets.browseFilesButton,
            'the sidebar opened on the dropzone with no file attached',
          ).toBeVisible();
        });

        await test.step(`Attach the first file (${first.rows.length} rows)`, async () => {
          // `attachUploadFile` settles on the Name field, which is the sidebar's
          // own signal that the file passed client validation — so reaching the
          // next step means the first pick was ACCEPTED. That matters: the
          // staleness this flow is about only appears when it was, because a
          // client-side rejection never derives a name in the first place.
          await datasets.attachUploadFile(first.filePath);
          await expect(
            datasets.uploadFileChip(first.fileName),
            'the chip has replaced the drop target and names the first file',
          ).toHaveCount(1);
          await expect(
            datasets.browseFilesButton,
            'and the drop target itself is gone — this is the unmount that makes re-picking ' +
              'a path of its own',
          ).toBeHidden();
        });

        await test.step('Clear the chip', async () => {
          await datasets.removeUploadFile();
          await expect(
            datasets.uploadFileChip(first.fileName),
            'the first file is no longer attached anywhere in the sidebar',
          ).toHaveCount(0);
        });

        await test.step(`Attach the second file (${second.rows.length} rows)`, async () => {
          await datasets.attachUploadFile(second.filePath);
          await expect(
            datasets.uploadFileChip(second.fileName),
            'the chip names the SECOND file, so the re-pick reached the component',
          ).toHaveCount(1);
          await expect(
            datasets.uploadFileChip(first.fileName),
            'and not the first — a chip still naming the discarded file would mean the ' +
              'second pick never landed',
          ).toHaveCount(0);
        });

        const datasetName = await test.step('Read the name the sidebar will submit', async () => {
          // Read, not asserted. Which file the name was derived from is the open
          // question above; what this step needs is the name the dataset will
          // actually get, so the read-back can find it and teardown can claim
          // it. Both candidate names are inside the run namespace.
          const name = await datasets.readDerivedUploadName();
          expect(
            [first.baseName, second.baseName].some((base) => name.startsWith(base)),
            `the sidebar will submit "${name}", derived from one of the two files this test ` +
              'wrote — so the dataset it creates is inside the swept run namespace',
          ).toBe(true);
          return name;
        });

        const uploadStatus = await test.step('Submit, and read what the upload was answered', async () => {
          // Subscribed BEFORE the submit: `useDatasetForm` fires the dataset
          // create and the upload back to back inside one handler, so
          // subscribing afterwards races the response.
          const uploaded = page.waitForResponse(
            (response) =>
              response.request().method() === 'POST' &&
              response.url().includes('/v1/private/datasets/items/from-csv'),
          );
          await datasets.submitUpload();
          const response = await uploaded;
          return response.status();
        });
        expect(
          uploadStatus,
          'a valid CSV is accepted for asynchronous processing — a 400 here would mean the ' +
            're-pick sent something malformed rather than the second file',
        ).toBe(202);

        const dataset = await test.step('Find the dataset the sidebar created', async () => {
          const found = await backendClient.findDatasetByName(datasetName, project.name);
          expect(
            found,
            `the sidebar created the dataset "${datasetName}" before attempting the upload`,
          ).not.toBeNull();
          // Registered the moment the id is known, so teardown runs even if the
          // read-back below throws.
          registerDatasetCleanup(found!.id, found!.name);
          return found!;
        });

        await test.step(`The dataset holds the SECOND file's ${second.rows.length} rows`, async () => {
          // Polled: the accepted upload is processed asynchronously by design.
          // Polled to a FIXED expectation rather than to "at least", so an
          // upload that wrote the discarded file's two rows fails here instead
          // of being waited out — and so does one that wrote all five.
          await expect
            .poll(async () => (await backendClient.getDatasetItems(dataset.id)).length, {
              message:
                `the dataset settles at the second file's ${second.rows.length} rows; ` +
                `${first.rows.length} would mean the discarded file was uploaded`,
              timeout: 60_000,
              intervals: [1_000, 2_000, 5_000],
            })
            .toBe(second.rows.length);

          // The contents, not just the count. Two files of the same length
          // would have made the count assertion above enough to pass while the
          // wrong bytes were sent; these values name their own file, so the
          // comparison says WHICH file arrived.
          const items = await backendClient.getDatasetItems(dataset.id);
          const sortByInput = (rows: Array<Record<string, unknown>>) =>
            [...rows].sort((a, b) => String(a.input).localeCompare(String(b.input)));
          expect(
            sortByInput(items.map((item) => item.data)),
            "every stored row is one of the second file's, and no row of the first file's " +
              'survived the clear',
          ).toEqual(sortByInput(second.rows));
        });
      },
    );
  },
);
