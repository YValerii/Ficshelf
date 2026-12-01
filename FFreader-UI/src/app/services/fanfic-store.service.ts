import { computed, DestroyRef, inject, Injectable, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { catchError, EMPTY, filter, finalize, interval, Observable, Subject, switchMap, tap } from 'rxjs';

import {
  Audiobook,
  EMPTY_FILTER,
  Fanfic,
  FanficFacets,
  FanficFilter,
  isFiltering,
  isAudioRunning,
  isStoryBusy,
  isTranslationRunning,
  ReadingPosition,
  StoryState,
  Translation
} from '../models/fanfic.model';
import { FailedSummary, Retried, retryableCount, RetryRequest } from '../models/jobs.model';
import { FanficService } from './fanfic.service';
import { JobsService } from './jobs.service';

const POLL_INTERVAL_MS = 4000;

export const PAGE_SIZE_OPTIONS = [10, 25, 50, 100];
const PAGE_SIZE_KEY = 'ffreader-page-size';
const HIDE_QUEUED_KEY = 'ffreader-hide-queued';

function readSetting(key: string): string | null {
  try {
    return localStorage.getItem(key);
  } catch {
    return null; // Storage can be blocked; the defaults apply.
  }
}

function writeSetting(key: string, value: string): void {
  try {
    localStorage.setItem(key, value);
  } catch {
    // Remembered until the page is reloaded.
  }
}

function savedPageSize(): number {
  const size = Number(readSetting(PAGE_SIZE_KEY));
  return PAGE_SIZE_OPTIONS.includes(size) ? size : PAGE_SIZE_OPTIONS[0];
}

/** Holds the current page of stories and refreshes it while any of them has a job running. */
@Injectable({ providedIn: 'root' })
export class FanficStore {
  private readonly api = inject(FanficService);
  private readonly jobs = inject(JobsService);
  private readonly reload = new Subject<{ silent: boolean }>();

  readonly fanfics = signal<Fanfic[]>([]);
  readonly totalElements = signal(0);
  readonly pageIndex = signal(0);
  readonly pageSize = signal(savedPageSize());
  readonly totalPages = computed(() => Math.max(1, Math.ceil(this.totalElements() / this.pageSize())));
  readonly loading = signal(true);
  readonly failed = signal(false);
  readonly filter = signal<FanficFilter>({
    ...EMPTY_FILTER,
    hideQueued: readSetting(HIDE_QUEUED_KEY) === 'true'
  });
  readonly filtering = computed(() => isFiltering(this.filter()));
  /** What the filter menus offer; refreshed when stories are added, removed or reloaded. */
  readonly facets = signal<FanficFacets | null>(null);
  private readonly reloadFacets = new Subject<void>();
  /** Failed and partly finished stories, translations and audiobooks, for "Retry failed". */
  readonly failedSummary = signal<FailedSummary | null>(null);
  readonly retryableCount = computed(() => retryableCount(this.failedSummary()));

  /** Target languages: fetched afresh on each subscription, as the translator's installed languages can change. */
  readonly translationLanguages$ = this.api.translationLanguages();

  /** Voices of the speech service; fetched afresh each time, as voices get installed. */
  readonly voices$ = this.api.voices();

  private readonly hasActiveJobs = computed(() =>
    this.fanfics().some(
      (f) => isStoryBusy(f) || f.translations.some(isTranslationRunning) || f.audiobooks.some(isAudioRunning)
    )
  );

  constructor() {
    const destroyRef = inject(DestroyRef);

    // switchMap drops an older response that would otherwise overwrite a newer one.
    this.reload
      .pipe(
        switchMap(({ silent }) => this.fetchPage(silent)),
        takeUntilDestroyed(destroyRef)
      )
      .subscribe();

    // Whenever the list is fetched, so the count follows jobs as they fail and are retried.
    this.reload
      .pipe(
        switchMap(() => this.jobs.failedSummary().pipe(catchError(() => EMPTY))),
        takeUntilDestroyed(destroyRef)
      )
      .subscribe((summary) => this.failedSummary.set(summary));

    this.reloadFacets
      .pipe(
        switchMap(() => this.api.facets(this.filter()).pipe(catchError(() => EMPTY))),
        takeUntilDestroyed(destroyRef)
      )
      .subscribe((facets) => this.facets.set(facets));

    interval(POLL_INTERVAL_MS)
      .pipe(
        filter(() => this.hasActiveJobs()),
        takeUntilDestroyed(destroyRef)
      )
      .subscribe(() => this.reload.next({ silent: true }));

    this.refresh();
  }

  refresh(): void {
    this.reload.next({ silent: false });
    this.reloadFacets.next();
  }

  /** Narrows the list down, starting again from the first page. */
  setFilter(filter: FanficFilter): void {
    if (filter.hideQueued !== this.filter().hideQueued) {
      writeSetting(HIDE_QUEUED_KEY, String(filter.hideQueued));
    }
    this.filter.set(filter);
    this.pageIndex.set(0);
    this.reload.next({ silent: false });
    // The menus offer only what the rest of the filter allows: Naruto's characters once Naruto is picked.
    this.reloadFacets.next();
  }

  updateFilter(change: Partial<FanficFilter>): void {
    this.setFilter({ ...this.filter(), ...change });
  }

  /** Keeps the sort order, and whether queued stories are hidden: that is a preference, not a search. */
  clearFilters(): void {
    const { sort, hideQueued } = this.filter();
    this.setFilter({ ...EMPTY_FILTER, sort, hideQueued });
  }

  refreshInfo(id: string): Observable<Fanfic> {
    return this.api.refreshInfo(id).pipe(tap((fanfic) => this.replace({ ...fanfic, checkingForUpdates: true })));
  }

  cancelTranslation(id: string, language: string): Observable<Translation> {
    // The job stops at its next step; polling shows when it has.
    return this.api.cancelTranslation(id, language).pipe(tap(() => this.reload.next({ silent: true })));
  }

  cancelAudiobook(id: string, source: string): Observable<Audiobook> {
    return this.api.cancelAudiobook(id, source).pipe(tap(() => this.reload.next({ silent: true })));
  }

  retryFailed(request: RetryRequest): Observable<Retried> {
    return this.jobs.retryFailed(request).pipe(tap(() => this.refresh()));
  }

  setHideQueued(hide: boolean): void {
    this.updateFilter({ hideQueued: hide });
  }

  /** Narrows the list to one state, or shows every state again when it is picked a second time. */
  toggleState(state: StoryState): void {
    this.updateFilter({ state: this.filter().state === state ? null : state });
  }

  toggleFavoritesOnly(): void {
    this.updateFilter({ favorite: !this.filter().favorite });
  }

  /** Shows the new score at once, and puts the old one back if saving it fails. */
  setMyRating(fanfic: Fanfic, rating: number): Observable<Fanfic> {
    this.replace({ ...fanfic, myRating: rating });
    return this.api.setMyRating(fanfic.id, rating).pipe(
      tap({
        next: (saved) => {
          this.replace(saved);
          this.reloadFacets.next();
          const min = this.filter().minMyRating;
          if (min && rating < min) {
            this.reload.next({ silent: true });
          }
        },
        error: () => this.replace(fanfic)
      })
    );
  }

  /** Shows the new mark at once, and puts the old one back if saving it fails. */
  setFavorite(fanfic: Fanfic, favorite: boolean): Observable<Fanfic> {
    this.replace({ ...fanfic, favorite });
    return this.api.setFavorite(fanfic.id, favorite).pipe(
      tap({
        next: (saved) => {
          this.replace(saved);
          this.reloadFacets.next();
          // A story taken off the favorites no longer belongs in a list of favorites.
          if (!favorite && this.filter().favorite) {
            this.reload.next({ silent: true });
          }
        },
        error: () => this.replace(fanfic)
      })
    );
  }

  /** Another page only needs the list itself; the filter menus stay as they are. */
  setPage(pageIndex: number, pageSize: number): void {
    if (pageSize !== this.pageSize()) {
      writeSetting(PAGE_SIZE_KEY, String(pageSize));
    }
    this.pageIndex.set(Math.max(0, pageIndex));
    this.pageSize.set(pageSize);
    this.reload.next({ silent: false });
  }

  add(url: string): Observable<Fanfic> {
    return this.api.create(url).pipe(
      tap(() => {
        this.pageIndex.set(0);
        this.refresh();
      })
    );
  }

  remove(id: string): Observable<void> {
    return this.api.delete(id).pipe(tap(() => this.refresh()));
  }

  loadMissing(id: string): Observable<Fanfic> {
    return this.api.loadMissing(id).pipe(tap((fanfic) => this.replace(fanfic)));
  }

  reloadStory(id: string): Observable<Fanfic> {
    return this.api.reload(id).pipe(tap((fanfic) => this.replace(fanfic)));
  }

  checkForUpdates(id: string): Observable<Fanfic> {
    return this.api.checkForUpdates(id).pipe(tap((fanfic) => this.replace({ ...fanfic, checkingForUpdates: true })));
  }

  checkAllForUpdates(): Observable<void> {
    return this.api.checkAllForUpdates().pipe(
      tap(() => {
        // Each check is too short-lived to catch by polling alone, so look again a little later.
        setTimeout(() => this.reload.next({ silent: true }), POLL_INTERVAL_MS * 2);
      })
    );
  }

  translate(id: string, language: string): Observable<Translation> {
    return this.api.translate(id, language).pipe(tap((translation) => this.replaceTranslation(id, translation)));
  }

  deleteTranslation(id: string, language: string): Observable<void> {
    return this.api.deleteTranslation(id, language).pipe(tap(() => this.refresh()));
  }

  createAudiobook(id: string, source: string, voice: string | null, speaker: string | null): Observable<Audiobook> {
    return this.api
      .createAudiobook(id, source, voice, speaker)
      .pipe(tap((audiobook) => this.replaceAudiobook(id, audiobook)));
  }

  deleteAudiobook(id: string, source: string): Observable<void> {
    return this.api.deleteAudiobook(id, source).pipe(tap(() => this.refresh()));
  }

  audiobookDownloadUrl(id: string, source: string): string {
    return this.api.audiobookDownloadUrl(id, source);
  }

  voiceSampleUrl(voice: string, speaker: string | null): string {
    return this.api.voiceSampleUrl(voice, speaker);
  }

  /** Shows a saved reading position on the story's card without waiting for a refresh. */
  updateReadingPosition(id: string, position: ReadingPosition): void {
    this.fanfics.update((list) =>
      list.map((f) =>
        f.id !== id
          ? f
          : {
              ...f,
              readingPositions: [...f.readingPositions.filter((p) => p.source !== position.source), position]
            }
      )
    );
  }

  /** Shows a saved listening position on the story's card without waiting for a refresh. */
  updateListeningPosition(id: string, source: string, chapter: number, positionSeconds: number, playbackRate: number): void {
    const listenedAt = new Date().toISOString();
    this.fanfics.update((list) =>
      list.map((f) =>
        f.id !== id
          ? f
          : {
              ...f,
              audiobooks: f.audiobooks.map((a) =>
                a.source !== source
                  ? a
                  : { ...a, lastChapter: chapter, lastPositionSeconds: positionSeconds, playbackRate, lastListenedAt: listenedAt }
              )
            }
      )
    );
  }

  downloadUrl(id: string): string {
    return this.api.downloadUrl(id);
  }

  translationDownloadUrl(id: string, language: string): string {
    return this.api.translationDownloadUrl(id, language);
  }

  downloadAllUrl(id: string): string {
    return this.api.downloadAllUrl(id);
  }

  /** Shows a story's new state right away, which also starts polling if a job began. */
  private replace(fanfic: Fanfic): void {
    this.fanfics.update((list) => list.map((f) => (f.id === fanfic.id ? fanfic : f)));
  }

  private replaceTranslation(id: string, translation: Translation): void {
    this.fanfics.update((list) =>
      list.map((f) => {
        if (f.id !== id) {
          return f;
        }
        const others = f.translations.filter((t) => t.language !== translation.language);
        const translations = [...others, translation].sort((a, b) => a.language.localeCompare(b.language));
        return { ...f, translations };
      })
    );
  }

  private replaceAudiobook(id: string, audiobook: Audiobook): void {
    this.fanfics.update((list) =>
      list.map((f) => {
        if (f.id !== id) {
          return f;
        }
        const others = f.audiobooks.filter((a) => a.source !== audiobook.source);
        return { ...f, audiobooks: sortAudiobooks([...others, audiobook]) };
      })
    );
  }

  private fetchPage(silent: boolean): Observable<unknown> {
    if (!silent) {
      this.loading.set(true);
    }
    return this.api.list(this.pageIndex(), this.pageSize(), this.filter()).pipe(
      tap((page) => {
        // Deleting the only story on the last page leaves this page empty.
        if (page.content.length === 0 && page.page > 0) {
          this.pageIndex.set(Math.max(page.totalPages - 1, 0));
          this.refresh();
          return;
        }
        // A story that started or finished loading changes the counters and the filter menus.
        const before = new Map(this.fanfics().map((f) => [f.id, f.status]));
        if (page.content.some((f) => before.has(f.id) && before.get(f.id) !== f.status)) {
          this.reloadFacets.next();
        }
        this.fanfics.set(page.content);
        this.totalElements.set(page.totalElements);
        this.failed.set(false);
      }),
      catchError(() => {
        // A failed background refresh keeps showing the last good data.
        if (!silent) {
          this.failed.set(true);
        }
        return EMPTY;
      }),
      finalize(() => {
        if (!silent) {
          this.loading.set(false);
        }
      })
    );
  }
}

/** The original first, then translations by language. */
function sortAudiobooks(audiobooks: Audiobook[]): Audiobook[] {
  const key = (a: Audiobook) => (a.source === 'original' ? '' : a.source);
  return audiobooks.sort((a, b) => key(a).localeCompare(key(b)));
}
