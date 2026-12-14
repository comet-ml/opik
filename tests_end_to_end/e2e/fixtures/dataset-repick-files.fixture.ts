import * as fs from 'node:fs/promises';
import * as path from 'node:path';
import { test as baseTest } from './digit-key-metadata.fixture';

/** One of the two CSVs the re-pick flow attaches, with the rows it must store. */
export interface RepickFile {
  /** Absolute path of the written file. */
  filePath: string;
  /** The file's name as the dropzone chip must render it, extension included. */
  fileName: string;
  /** The file's base name without its extension — what the sidebar derives a name from. */
  baseName: string;
  /**
   * The rows the file holds, exactly as `GET /datasets/{id}/items` must answer
   * them.
   *
   * Carried by the fixture rather than recomposed in the spec: it is the one
   * description of the file's contents, so "the dataset holds the second file's
   * rows" is a comparison against what was actually written rather than against
   * a literal that could drift from the bytes.
   */
  rows: Array<Record<string, string>>;
}

export interface DatasetRepickFilesRef {
  /** Attached first, and then discarded through the chip's X. */
  first: RepickFile;
  /** Attached second, and the one whose rows must reach the dataset. */
  second: RepickFile;
}

export interface DatasetRepickFilesFixtures {
  datasetRepickFiles: DatasetRepickFilesRef;
}

/**
 * Serialises `rows` as a CSV whose header is taken from the first row's keys.
 *
 * Deliberately plain: no quoting, no escaping, and no embedded separators in
 * any value below. A helper that handled those would be untested code in a
 * fixture, and the subject here is which FILE was uploaded, not how the
 * backend's CSV parser copes.
 */
function toCsv(rows: Array<Record<string, string>>): string {
  const headers = Object.keys(rows[0]);
  const lines = [headers.join(',')];
  for (const row of rows) {
    lines.push(headers.map((header) => row[header]).join(','));
  }
  return `${lines.join('\n')}\n`;
}

/**
 * Two valid CSVs, written into the run's scratch dir, that differ in BOTH row
 * count and row content.
 *
 * Both halves matter. The counts differ (2 vs 3) so a dataset that kept the
 * discarded file's rows fails on its size alone; the values differ so a
 * build that uploaded the right NUMBER of rows from the wrong file fails too.
 * A pair of files differing only in name would leave the spec unable to tell
 * which one was actually sent.
 *
 * The file NAMES are inside the run namespace because the sidebar derives the
 * dataset's name from the base name of the file it accepted
 * (`useDatasetForm.handleFileSelect`), so a file named anything else would
 * create a dataset outside the namespace `global-teardown` sweeps. Both names
 * are prefixed, not just the second: the name this flow derives comes from the
 * FIRST file, which is the open question the exploration raised and the reason
 * the spec reads the name rather than predicting it.
 *
 * `scratchDir` owns the files' removal and honours `OPIK_LEAVE_FAILURES`, so a
 * failed run keeps the exact bytes that were sent.
 */
export const test = baseTest.extend<DatasetRepickFilesFixtures>({
  datasetRepickFiles: async ({ scratchDir, testNamespace }, use) => {
    const write = async (
      suffix: string,
      rows: Array<Record<string, string>>,
    ): Promise<RepickFile> => {
      const baseName = `${testNamespace}-${suffix}`;
      const fileName = `${baseName}.csv`;
      const filePath = path.join(scratchDir.path, fileName);
      await fs.writeFile(filePath, toCsv(rows), 'utf8');
      return { filePath, fileName, baseName, rows };
    };

    await use({
      first: await write('first', [
        { input: 'first-q-1', expected: 'first-a-1' },
        { input: 'first-q-2', expected: 'first-a-2' },
      ]),
      second: await write('second', [
        { input: 'second-q-1', expected: 'second-a-1' },
        { input: 'second-q-2', expected: 'second-a-2' },
        { input: 'second-q-3', expected: 'second-a-3' },
      ]),
    });
  },
});

export { expect } from './digit-key-metadata.fixture';
