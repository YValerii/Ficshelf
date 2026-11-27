export type FanficStatus = 'PENDING' | 'PARSING' | 'PARSED_PARTIALLY' | 'PARSED' | 'FAILED';

export type TranslationStatus =
  | 'PENDING'
  | 'TRANSLATING'
  | 'TRANSLATED'
  | 'TRANSLATED_PARTIALLY'
  | 'FAILED'
  /** Stopped on request; what was done is kept. */
  | 'CANCELLED';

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

export type AudioStatus = 'PENDING' | 'GENERATING' | 'READY' | 'READY_PARTIALLY' | 'FAILED' | 'CANCELLED';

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
  /** The site's section, e.g. "Books". */
  category: string | null;
  /** e.g. "Harry Potter". */
  fandom: string | null;
  /** e.g. ["Harry P./Daphne G."]. */
  pairings: string[];
  /** The author marked the story complete. */
  completed: boolean;
  /** When the site says a chapter was last published. */
  siteUpdatedAt: string | null;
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

export interface Facet {
  value: string;
  count: number;
}

/** The values the library's stories have for each filter, most common first. */
export interface FanficFacets {
  categories: Facet[];
  fandoms: Facet[];
  genres: Facet[];
  ratings: Facet[];
  languages: Facet[];
  characters: Facet[];
  pairings: Facet[];
  /** Stories still waiting for their first load, or whose first load failed. */
  notLoaded: number;
}

export type SizeFilter = 'short' | 'medium' | 'long' | 'epic';

export const SIZE_RANGES: Record<SizeFilter, { min?: number; max?: number }> = {
  short: { max: 9_999 },
  medium: { min: 10_000, max: 49_999 },
  long: { min: 50_000, max: 149_999 },
  epic: { min: 150_000 }
};

export type SortField = 'createdAt' | 'siteUpdatedAt' | 'publishedAt' | 'title' | 'words' | 'favs';

/** What the library list is narrowed down to; empty fields don't filter. */
export interface FanficFilter {
  q: string;
  category: string[];
  fandom: string[];
  genre: string[];
  rating: string[];
  language: string[];
  character: string[];
  pairing: string | null;
  hasPairing: boolean | null;
  size: SizeFilter | null;
  completed: boolean | null;
  /** Leave out stories that aren't loaded yet: queued, loading for the first time, or failed. */
  hideNotLoaded: boolean;
  sort: SortField;
}

export const EMPTY_FILTER: FanficFilter = {
  q: '',
  category: [],
  fandom: [],
  genre: [],
  rating: [],
  language: [],
  character: [],
  pairing: null,
  hasPairing: null,
  size: null,
  completed: null,
  hideNotLoaded: false,
  sort: 'createdAt'
};

/** Whether anything besides the sort order narrows the list. */
export function isFiltering(filter: FanficFilter): boolean {
  return (
    filter.q.trim() !== '' ||
    filter.category.length + filter.fandom.length + filter.genre.length > 0 ||
    filter.rating.length + filter.language.length + filter.character.length > 0 ||
    filter.pairing != null ||
    filter.hasPairing != null ||
    filter.size != null ||
    filter.completed != null ||
    filter.hideNotLoaded
  );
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
