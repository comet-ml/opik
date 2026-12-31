import axios from 'axios';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { getMostRecentProjectName } from '../src/utils/api-helpers';

vi.mock('axios');

const DEMO = 'Opik Demo Agent Observability';

const suggest = (names: string[]) => {
  vi.mocked(axios.get).mockImplementation((_url, config) =>
    Promise.resolve({
      data: {
        content: names
          .slice(0, (config?.params as { size: number }).size)
          .map((name) => ({ name })),
      },
    }),
  );
  return getMostRecentProjectName('https://www.comet.com/', 'FAKE-KEY', 'ws');
};

describe('getMostRecentProjectName', () => {
  beforeEach(() => vi.clearAllMocks());

  it('suggests the most recent project', async () => {
    expect(await suggest(['my-app', DEMO])).toBe('my-app');
  });

  it('skips the demo projects, however many come first', async () => {
    const demos = [
      'Demo evaluation',
      'Demo chatbot 🤖',
      DEMO,
      'Opik Demo Assistant',
      'Opik Demo Optimizer',
    ];

    expect(await suggest([...demos, 'my-app'])).toBe('my-app');
    expect(await suggest(demos)).toBeNull();
  });

  it('suggests nothing in an empty workspace', async () => {
    expect(await suggest([])).toBeNull();
  });
});
