import { HttpClient } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { Observable } from 'rxjs';

import { environment } from '../../environments/environment';
import {
  AppliedDefaults,
  Audiobook,
  AudiobookDetail,
  Fanfic,
  LibrarySettings,
  PageResponse,
  ReaderBook,
  ReaderChapter,
  ReadingPosition,
  Translation,
  Voice
} from '../models/fanfic.model';

@Injectable({ providedIn: 'root' })
export class FanficService {
  private readonly http = inject(HttpClient);
  private readonly baseUrl = `${environment.apiBaseUrl}/fanfics`;

  create(url: string): Observable<Fanfic> {
    return this.http.post<Fanfic>(this.baseUrl, { url });
  }

  list(page: number, size: number): Observable<PageResponse<Fanfic>> {
    return this.http.get<PageResponse<Fanfic>>(this.baseUrl, {
      params: { page, size }
    });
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
