import { HttpClient, HttpParams } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { Observable } from 'rxjs';

import { environment } from '../../environments/environment';
import {
  AppliedDefaults,
  Audiobook,
  AudiobookDetail,
  EMPTY_FILTER,
  Fanfic,
  FanficFacets,
  FanficFilter,
  FanficStatus,
  LibrarySettings,
  PageResponse,
  ReaderBook,
  ReaderChapter,
  ReadingPosition,
  SIZE_RANGES,
  StoryState,
  Translation,
  Voice
} from '../models/fanfic.model';

/** The load statuses each counter above the list stands for; "queued" has a filter of its own. */
const STATE_STATUSES: Record<Exclude<StoryState, 'queued'>, FanficStatus[]> = {
  loading: ['PARSING'],
  loaded: ['PARSED', 'PARSED_PARTIALLY'],
  failed: ['FAILED']
};

@Injectable({ providedIn: 'root' })
export class FanficService {
  private readonly http = inject(HttpClient);
  private readonly baseUrl = `${environment.apiBaseUrl}/fanfics`;

  create(url: string): Observable<Fanfic> {
    return this.http.post<Fanfic>(this.baseUrl, { url });
  }

  list(page: number, size: number, filter: FanficFilter = EMPTY_FILTER): Observable<PageResponse<Fanfic>> {
    let params = filterParams(filter).set('page', page).set('size', size);
    const direction = filter.sort === 'title' ? 'asc' : 'desc';
    params = params.set('sort', `${filter.sort},${direction}`);
    return this.http.get<PageResponse<Fanfic>>(this.baseUrl, { params });
  }

  /** What each filter menu offers, given the rest of the filter. */
  facets(filter: FanficFilter = EMPTY_FILTER): Observable<FanficFacets> {
    return this.http.get<FanficFacets>(`${this.baseUrl}/facets`, { params: filterParams(filter) });
  }

  /** Sets the reader's own score, 1 to 10, or clears it with 0. */
  setMyRating(id: string, rating: number): Observable<Fanfic> {
    const url = `${this.baseUrl}/${id}/rating`;
    return rating > 0 ? this.http.put<Fanfic>(url, { rating }) : this.http.delete<Fanfic>(url);
  }

  /** Marks the story as a favorite, or takes it off the favorites. */
  setFavorite(id: string, favorite: boolean): Observable<Fanfic> {
    const url = `${this.baseUrl}/${id}/favorite`;
    return favorite ? this.http.put<Fanfic>(url, null) : this.http.delete<Fanfic>(url);
  }

  /** Reloads only the story's name, description, tags and counts. */
  refreshInfo(id: string): Observable<Fanfic> {
    return this.http.post<Fanfic>(`${this.baseUrl}/${id}/refresh-info`, null);
  }

  get(id: string): Observable<Fanfic> {
    return this.http.get<Fanfic>(`${this.baseUrl}/${id}`);
  }

  delete(id: string): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/${id}`);
  }

  /** Loads only the missing chapters, such as newly published ones. */
  loadMissing(id: string): Observable<Fanfic> {
    return this.http.post<Fanfic>(`${this.baseUrl}/${id}/update`, null);
  }

  /** Deletes the chapters and PDF, then loads the whole story again. */
  reload(id: string): Observable<Fanfic> {
    return this.http.post<Fanfic>(`${this.baseUrl}/${id}/reload`, null);
  }

  checkForUpdates(id: string): Observable<Fanfic> {
    return this.http.post<Fanfic>(`${this.baseUrl}/${id}/check-updates`, null);
  }

  checkAllForUpdates(): Observable<void> {
    return this.http.post<void>(`${this.baseUrl}/check-updates`, null);
  }

  translationLanguages(): Observable<string[]> {
    return this.http.get<string[]>(`${environment.apiBaseUrl}/translations/languages`);
  }

  translate(id: string, language: string): Observable<Translation> {
    return this.http.post<Translation>(`${this.baseUrl}/${id}/translations`, { language });
  }

  cancelTranslation(id: string, language: string): Observable<Translation> {
    return this.http.post<Translation>(`${this.baseUrl}/${id}/translations/${encodeURIComponent(language)}/cancel`, null);
  }

  deleteTranslation(id: string, language: string): Observable<void> {
    return this.http.delete<void>(`${this.baseUrl}/${id}/translations/${encodeURIComponent(language)}`);
  }

  settings(): Observable<LibrarySettings> {
    return this.http.get<LibrarySettings>(`${environment.apiBaseUrl}/settings`);
  }

  saveSettings(settings: LibrarySettings): Observable<LibrarySettings> {
    return this.http.put<LibrarySettings>(`${environment.apiBaseUrl}/settings`, settings);
  }

  applyDefaultsToLibrary(): Observable<AppliedDefaults> {
    return this.http.post<AppliedDefaults>(`${environment.apiBaseUrl}/settings/apply`, null);
  }

  readerBook(id: string, source: string): Observable<ReaderBook> {
    return this.http.get<ReaderBook>(this.readUrl(id, source));
  }

  readerChapter(id: string, source: string, chapter: number): Observable<ReaderChapter> {
    return this.http.get<ReaderChapter>(`${this.readUrl(id, source)}/chapters/${chapter}`);
  }

  saveReadingPosition(id: string, source: string, chapter: number, paragraph: number, progress: number): Observable<ReadingPosition> {
    return this.http.put<ReadingPosition>(`${this.readUrl(id, source)}/position`, { chapter, paragraph, progress });
  }

  /** Saves the reading position with a request that outlives the page, for when it is being closed. */
  saveReadingPositionOnExit(id: string, source: string, chapter: number, paragraph: number, progress: number): void {
    try {
      void fetch(`${this.readUrl(id, source)}/position`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ chapter, paragraph, progress }),
        keepalive: true
      }).catch(() => undefined);
    } catch {
      // Nothing more can be done while the page closes.
    }
  }

  private readUrl(id: string, source: string): string {
    return `${this.baseUrl}/${id}/read/${encodeURIComponent(source)}`;
  }

  voices(): Observable<Voice[]> {
    return this.http.get<Voice[]>(`${environment.apiBaseUrl}/audio/voices`);
  }

  voiceSampleUrl(voice: string, speaker: string | null): string {
    const query = speaker ? `?speaker=${encodeURIComponent(speaker)}` : '';
    return `${environment.apiBaseUrl}/audio/voices/${encodeURIComponent(voice)}/sample${query}`;
  }

  createAudiobook(id: string, source: string, voice: string | null, speaker: string | null): Observable<Audiobook> {
    return this.http.post<Audiobook>(`${this.baseUrl}/${id}/audio`, { source, voice, speaker });
  }

  audiobook(id: string, source: string): Observable<AudiobookDetail> {
    return this.http.get<AudiobookDetail>(this.audioUrl(id, source));
  }

  cancelAudiobook(id: string, source: string): Observable<Audiobook> {
    return this.http.post<Audiobook>(`${this.audioUrl(id, source)}/cancel`, null);
  }

  deleteAudiobook(id: string, source: string): Observable<void> {
    return this.http.delete<void>(this.audioUrl(id, source));
  }

  savePosition(id: string, source: string, chapter: number, positionSeconds: number, playbackRate: number): Observable<void> {
    return this.http.put<void>(`${this.audioUrl(id, source)}/position`, { chapter, positionSeconds, playbackRate });
  }

  /** Saves the position with a request that outlives the page, for when it is being closed. */
  savePositionOnExit(id: string, source: string, chapter: number, positionSeconds: number, playbackRate: number): void {
    try {
      void fetch(`${this.audioUrl(id, source)}/position`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ chapter, positionSeconds, playbackRate }),
        keepalive: true
      }).catch(() => undefined);
    } catch {
      // Nothing more can be done while the page closes.
    }
  }

  /** The chapter's MP3; `version` makes the browser fetch it again after a new voice rewrote it. */
  chapterAudioUrl(id: string, source: string, chapter: number, version?: string | null): string {
    const query = version ? `?v=${encodeURIComponent(version)}` : '';
    return `${this.audioUrl(id, source)}/chapters/${chapter}${query}`;
  }

  chapterDownloadUrl(id: string, source: string, chapter: number): string {
    return `${this.audioUrl(id, source)}/chapters/${chapter}?download=true`;
  }

  audiobookDownloadUrl(id: string, source: string): string {
    return `${this.audioUrl(id, source)}/download`;
  }

  private audioUrl(id: string, source: string): string {
    return `${this.baseUrl}/${id}/audio/${encodeURIComponent(source)}`;
  }

  downloadUrl(id: string): string {
    return `${this.baseUrl}/${id}/download`;
  }

  translationDownloadUrl(id: string, language: string): string {
    return `${this.baseUrl}/${id}/translations/${encodeURIComponent(language)}/download`;
  }

  downloadAllUrl(id: string): string {
    return `${this.baseUrl}/${id}/download/all`;
  }
}

/** The filter as query parameters, the same for the list and for the filter menus. */
function filterParams(filter: FanficFilter): HttpParams {
  let params = new HttpParams();
  const add = (name: string, values: string[]) => values.forEach((v) => (params = params.append(name, v)));
  if (filter.q.trim()) {
    params = params.set('q', filter.q.trim());
  }
  add('category', filter.category);
  add('fandom', filter.fandom);
  add('genre', filter.genre);
  add('rating', filter.rating);
  add('language', filter.language);
  add('character', filter.character);
  if (filter.pairing) {
    params = params.set('pairing', filter.pairing);
  }
  if (filter.hasPairing != null) {
    params = params.set('hasPairing', filter.hasPairing);
  }
  if (filter.size) {
    const { min, max } = SIZE_RANGES[filter.size];
    if (min != null) {
      params = params.set('minWords', min);
    }
    if (max != null) {
      params = params.set('maxWords', max);
    }
  }
  if (filter.completed != null) {
    params = params.set('completed', filter.completed);
  }
  if (filter.state === 'queued') {
    params = params.set('queued', true);
  } else if (filter.hideQueued) {
    params = params.set('queued', false);
  }
  if (filter.state && filter.state !== 'queued') {
    STATE_STATUSES[filter.state].forEach((s) => (params = params.append('status', s)));
  }
  if (filter.favorite) {
    params = params.set('favorite', true);
  }
  if (filter.crossover != null) {
    params = params.set('crossover', filter.crossover);
  }
  if (filter.minMyRating) {
    params = params.set('minMyRating', filter.minMyRating);
  }
  return params;
}
