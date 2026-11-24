export type FanficStatus = 'PENDING' | 'PARSING' | 'PARSED_PARTIALLY' | 'PARSED' | 'FAILED';

export type TranslationStatus = 'PENDING' | 'TRANSLATING' | 'TRANSLATED' | 'TRANSLATED_PARTIALLY' | 'FAILED';

export interface Translation {
  /** ISO 639-1 code, e.g. "uk". */
  language: string;
  status: TranslationStatus;
  translatedChaptersCount: number;
  /** Chapters of the story loaded so far, which is what a translation covers. */
  totalChapters: number;
  downloadReady: boolean;
  /** Finished, but the story has gained chapters this translation lacks. */
  outdated: boolean;
  errorMessage: string | null;
  updatedAt: string | null;
}

export type AudioStatus = 'PENDING' | 'GENERATING' | 'READY' | 'READY_PARTIALLY' | 'FAILED';

/** "original", or the language code of the translation an audiobook reads. */
export type AudioSource = string;

export const ORIGINAL_SOURCE = 'original';

export interface Audiobook {
  source: AudioSource;
  /** The spoken language. */
  language: string;
  voice: string;
  speaker: string | null;
  status: AudioStatus;
  generatedChaptersCount: number;
  /** Chapters of its text, which is what it covers when complete. */
  totalChapters: number;
  durationSeconds: number;
  /** Finished, but its text has gained chapters it lacks. */
  outdated: boolean;
  errorMessage: string | null;
  updatedAt: string | null;
  /** Where the listener stopped; null if never played. */
  lastChapter: number | null;
  lastPositionSeconds: number | null;
  playbackRate: number | null;
  lastListenedAt: string | null;
}

export interface AudioChapter {
  number: number;
  /** The spoken heading, e.g. "Chapter 3". */
  title: string;
  durationSeconds: number;
  sizeBytes: number;
}

export interface AudiobookDetail {
  audiobook: Audiobook;
  chapters: AudioChapter[];
}

export interface Voice {
  id: string;
  /** ISO 639-1 code. */
  language: string;
  locale: string;
  languageName: string | null;
  nativeLanguageName: string | null;
  country: string | null;
  name: string;
  quality: string;
  speakers: string[];
  isDefault: boolean;
  /** Downloaded already, so it starts at once. */
  installed: boolean;
}

export interface ReadingPosition {
  /** "original", or a translation's language code. */
  source: string;
  chapter: number;
  /** The first paragraph on screen, from 0 within the chapter. */
  paragraph: number;
  /** Through the whole edition, 0 to 1. */
  progress: number;
  updatedAt: string;
}

export interface ReaderChapterHeading {
  number: number;
  /** "Chapter 3" in the edition's language. */
  heading: string;
  /** The chapter's own name, if it has one. */
  title: string | null;
}

export interface ReaderBook {
  source: string;
  language: string;
  title: string | null;
  chapters: ReaderChapterHeading[];
  position: ReadingPosition | null;
}

export interface ReaderChapter {
  number: number;
  heading: string;
  title: string | null;
  paragraphs: string[];
}

/** The library's defaults for newly added stories. */
export interface LibrarySettings {
  translateLanguages: string[];
  narrate: boolean;
}

export interface AppliedDefaults {
  translations: number;
  audiobooks: number;
}

export interface Fanfic {
  id: string;
  sourceUrl: string;
  externalId: string;
  title: string | null;
  description: string | null;
  rating: string | null;
  language: string | null;
  genre: string | null;
  characters: string | null;
  chaptersCount: number | null;
  loadedChaptersCount: number | null;
  words: number | null;
  reviews: number | null;
  favs: number | null;
  follows: number | null;
  publishedAt: string | null;
  status: FanficStatus;
  errorMessage: string | null;
  downloadReady: boolean;
  createdAt: string;
  updatedAt: string | null;
  /** Chapters the site reported at the last check. */
  remoteChaptersCount: number | null;
  /** Chapters published since the story was loaded. */
  newChaptersCount: number;
  /** Chapters not loaded yet, whether new or failed before. */
  missingChaptersCount: number;
  lastCheckedAt: string | null;
  updateCheckError: string | null;
  checkingForUpdates: boolean;
  translations: Translation[];
  audiobooks: Audiobook[];
  /** Where reading stopped in each edition that was opened in the reader. */
  readingPositions: ReadingPosition[];
}

export interface PageResponse<T> {
  content: T[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  last: boolean;
}

export function isStoryBusy(fanfic: Fanfic): boolean {
  return fanfic.status === 'PENDING' || fanfic.status === 'PARSING' || fanfic.checkingForUpdates;
}

export function isTranslationRunning(translation: Translation): boolean {
  return translation.status === 'PENDING' || translation.status === 'TRANSLATING';
}

export function isAudioRunning(audiobook: Audiobook): boolean {
  return audiobook.status === 'PENDING' || audiobook.status === 'GENERATING';
}

/** Something to listen to already, even while the rest is being narrated. */
export function isPlayable(audiobook: Audiobook): boolean {
  return audiobook.generatedChaptersCount > 0;
}
