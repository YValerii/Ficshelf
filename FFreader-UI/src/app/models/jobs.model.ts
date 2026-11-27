export type JobType =
  | 'LOAD'
  | 'UPDATE'
  | 'RELOAD'
  | 'CHECK'
  | 'CHECK_ALL'
  | 'REFRESH_INFO'
  | 'TRANSLATE'
  | 'NARRATE'
  | 'DELETE'
  | 'RETRY_FAILED';

export type JobOutcome = 'RUNNING' | 'SUCCEEDED' | 'PARTIAL' | 'FAILED' | 'CANCELLED' | 'INTERRUPTED';

export const JOB_TYPES: JobType[] = [
  'LOAD',
  'UPDATE',
  'RELOAD',
  'CHECK',
  'CHECK_ALL',
  'REFRESH_INFO',
  'TRANSLATE',
  'NARRATE',
  'DELETE',
  'RETRY_FAILED'
];

/** One run of a background job. */
export interface JobRun {
  id: string;
  type: JobType;
  outcome: JobOutcome;
  fanficId: string | null;
  fanficTitle: string | null;
  /** False once the story was deleted. */
  storyExists: boolean;
  /** A translation's language, or an audiobook's source ("original" or a language). */
  target: string | null;
  startedAt: string;
  finishedAt: string | null;
  durationMs: number | null;
  /** Chapters, or stories for a check of the whole library and a retry of failed jobs. */
  done: number | null;
  total: number | null;
  failed: number | null;
  message: string | null;
}

export interface HistoryQuery {
  type: JobType[];
  outcome: JobOutcome[];
  q: string;
  page: number;
  size: number;
}

export interface FailedCounts {
  failed: number;
  partial: number;
}

/** What failed or finished partly, as it is now. */
export interface FailedSummary {
  stories: FailedCounts;
  translations: FailedCounts;
  audiobooks: FailedCounts;
}

export interface RetryRequest {
  stories: boolean;
  translations: boolean;
  audiobooks: boolean;
  includePartial: boolean;
}

export interface Retried {
  stories: number;
  translations: number;
  audiobooks: number;
  skipped: number;
}

/** Background jobs queued or running now, per stage, in the order they run. */
export interface QueueStatus {
  /** Stories whose details (title, tags, chapter count) are still to be read. */
  metadata: number;
  /** Stories whose chapters are still to be loaded. */
  content: number;
  translation: number;
  audio: number;
  total: number;
}

/** How many things a retry would cover. */
export function retryableCount(summary: FailedSummary | null, includePartial = true): number {
  if (!summary) {
    return 0;
  }
  return [summary.stories, summary.translations, summary.audiobooks].reduce(
    (sum, c) => sum + c.failed + (includePartial ? c.partial : 0),
    0
  );
}
