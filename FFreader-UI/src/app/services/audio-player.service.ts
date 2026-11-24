import { computed, DestroyRef, inject, Injectable, signal } from '@angular/core';
import { Subscription, timer } from 'rxjs';

import { I18nService } from '../i18n/i18n.service';
import { AudioChapter, Audiobook, AudiobookDetail, Fanfic, isAudioRunning, ORIGINAL_SOURCE } from '../models/fanfic.model';
import { FanficStore } from './fanfic-store.service';
import { FanficService } from './fanfic.service';

export const PLAYBACK_RATES = [0.75, 1, 1.1, 1.25, 1.5, 1.75, 2, 2.5, 3] as const;
export const SLEEP_MINUTES = [5, 15, 30, 45, 60] as const;

const MIN_RATE = 0.5;
const MAX_RATE = 3;
const SKIP_BACK_SECONDS = 10;
const SKIP_FORWARD_SECONDS = 30;
/** Resuming a few seconds early helps pick up the thread. */
const RESUME_REWIND_SECONDS = 3;
/** Going back within this much of a chapter's start goes to the previous chapter, like music players. */
const PREVIOUS_RESTART_SECONDS = 3;
const SAVE_INTERVAL_MS = 15_000;
const REFRESH_WHILE_GENERATING_MS = 20_000;
const SLEEP_FADE_MS = 8_000;
const RATE_STORAGE_KEY = 'ffreader-playback-rate';
const VOLUME_STORAGE_KEY = 'ffreader-volume';

export interface PlayerSession {
  fanficId: string;
  storyTitle: string;
  source: string;
  /** "Original" or the translation's language, in the interface language. */
  editionLabel: string;
  audiobook: Audiobook;
  chapters: AudioChapter[];
}

export type SleepTimer = { kind: 'minutes'; endsAt: number; minutes: number } | { kind: 'chapter' } | null;

interface PendingSave {
  fanficId: string;
  source: string;
  chapter: number;
  position: number;
  rate: number;
}

export type PlayerNotice = 'waitingForNext' | 'finished' | 'loadFailed' | 'playFailed' | null;

/**
 * Plays audiobooks: one at a time, across the whole app, so listening continues while browsing.
 * Remembers where each one was left, on the server, so it resumes there on any device.
 */
@Injectable({ providedIn: 'root' })
export class AudioPlayerService {
  private readonly api = inject(FanficService);
  private readonly store = inject(FanficStore);
  private readonly i18n = inject(I18nService);
  private readonly audio = new Audio();

  readonly session = signal<PlayerSession | null>(null);
  readonly chapterIndex = signal(0);
  readonly playing = signal(false);
  readonly buffering = signal(false);
  readonly currentTime = signal(0);
  readonly duration = signal(0);
  readonly rate = signal(this.storedNumber(RATE_STORAGE_KEY, 1, MIN_RATE, MAX_RATE));
  readonly volume = signal(this.storedNumber(VOLUME_STORAGE_KEY, 1, 0, 1));
  readonly muted = signal(false);
  readonly sleepTimer = signal<SleepTimer>(null);
  readonly sleepRemaining = signal(0);
  readonly notice = signal<PlayerNotice>(null);
  readonly opening = signal(false);

  readonly chapter = computed(() => this.session()?.chapters[this.chapterIndex()] ?? null);
  readonly hasPrevious = computed(() => this.chapterIndex() > 0 || this.currentTime() > PREVIOUS_RESTART_SECONDS);
  readonly hasNext = computed(() => {
    const session = this.session();
    return !!session && this.chapterIndex() < session.chapters.length - 1;
  });
  /** Listening progress through the whole book, 0 to 1. */
  readonly bookProgress = computed(() => {
    const session = this.session();
    if (!session) {
      return 0;
    }
    const total = session.chapters.reduce((sum, c) => sum + c.durationSeconds, 0);
    const before = session.chapters.slice(0, this.chapterIndex()).reduce((sum, c) => sum + c.durationSeconds, 0);
    return total > 0 ? Math.min(1, (before + this.currentTime()) / total) : 0;
  });
  /** Time left in the book at the current speed. */
  readonly bookRemaining = computed(() => {
    const session = this.session();
    if (!session) {
      return 0;
    }
    const after = session.chapters.slice(this.chapterIndex() + 1).reduce((sum, c) => sum + c.durationSeconds, 0);
    return (Math.max(0, this.duration() - this.currentTime()) + after) / this.rate();
  });

  private lastSavedAt = 0;
  private saving = false;
  private queuedSave: PendingSave | null = null;
  private openSubscription: Subscription | null = null;
  private refreshSubscription: Subscription | null = null;
  private sleepTimeout: ReturnType<typeof setTimeout> | null = null;
  private sleepTicker: ReturnType<typeof setInterval> | null = null;
  private fadeInterval: ReturnType<typeof setInterval> | null = null;
  private pendingSeek: number | null = null;

  constructor() {
    this.audio.preload = 'auto';
    this.audio.volume = this.volume();
    this.listen('play', () => this.playing.set(true));
    this.listen('pause', () => {
      this.playing.set(false);
      this.savePosition();
    });
    this.listen('playing', () => this.buffering.set(false));
    this.listen('waiting', () => this.buffering.set(true));
    this.listen('timeupdate', () => this.onTimeUpdate());
    this.listen('durationchange', () => this.duration.set(Number.isFinite(this.audio.duration) ? this.audio.duration : 0));
    this.listen('loadedmetadata', () => this.applyPendingSeek());
    this.listen('ended', () => this.onEnded());
    this.listen('error', () => {
      if (this.session() && this.audio.src) {
        this.buffering.set(false);
        this.playing.set(false);
        this.notice.set('loadFailed');
      }
    });

    // The page may close at any moment on mobile; this is the last chance to save.
    const onHide = () => {
      if (document.visibilityState === 'hidden') {
        this.savePosition(true);
      }
    };
    document.addEventListener('visibilitychange', onHide);
    window.addEventListener('pagehide', () => this.savePosition(true));
    this.setUpMediaSession();

    inject(DestroyRef).onDestroy(() => {
      document.removeEventListener('visibilitychange', onHide);
      this.close();
    });
  }

  /**
   * Opens an audiobook and starts playing: at the given chapter, or where it was left.
   *
   * @param fromStart ignore the saved position
   */
  open(fanfic: Fanfic, audiobook: Audiobook, options: { chapter?: number; fromStart?: boolean } = {}): void {
    const current = this.session();
    if (current?.fanficId === fanfic.id && current.source === audiobook.source && options.chapter == null && !options.fromStart) {
      this.play();
      return;
    }
    this.savePosition();
    this.openSubscription?.unsubscribe();
    this.opening.set(true);
    this.notice.set(null);
    this.openSubscription = this.api.audiobook(fanfic.id, audiobook.source).subscribe({
      next: (detail) => {
        this.opening.set(false);
        this.start(fanfic, detail, options);
      },
      error: () => {
        this.opening.set(false);
        this.notice.set('loadFailed');
      }
    });
  }

  /** Whether this audiobook is the one loaded in the player. */
  isCurrent(fanficId: string, source: string): boolean {
    const session = this.session();
    return session?.fanficId === fanficId && session.source === source;
  }

  play(): void {
    this.notice.set(null);
    this.audio.play().catch((err: unknown) => {
      // Autoplay rules can refuse until the user interacts; the play button then works.
      if (err instanceof DOMException && err.name === 'AbortError') {
        return;
      }
      this.playing.set(false);
      if (!(err instanceof DOMException && err.name === 'NotAllowedError')) {
        this.notice.set('playFailed');
      }
    });
  }

  pause(): void {
    this.audio.pause();
  }

  toggle(): void {
    if (this.audio.paused) {
      this.play();
    } else {
      this.pause();
    }
  }

  seek(seconds: number): void {
    const target = Math.max(0, Math.min(seconds, this.duration() || seconds));
    this.audio.currentTime = target;
    this.currentTime.set(target);
    this.savePosition();
  }

  skip(seconds: number): void {
    const target = this.audio.currentTime + seconds;
    if (target < 0 && this.chapterIndex() > 0) {
      // Skipping back past the start continues at the end of the previous chapter.
      const previous = this.session()!.chapters[this.chapterIndex() - 1];
      this.goToChapter(this.chapterIndex() - 1, Math.max(0, previous.durationSeconds + target), !this.audio.paused);
      return;
    }
    if (this.duration() > 0 && target >= this.duration()) {
      if (this.hasNext()) {
        this.goToChapter(this.chapterIndex() + 1, 0, !this.audio.paused);
      } else {
        this.seek(this.duration() - 0.5);
      }
      return;
    }
    this.seek(target);
  }

  skipBack(): void {
    this.skip(-SKIP_BACK_SECONDS);
  }

  skipForward(): void {
    this.skip(SKIP_FORWARD_SECONDS);
  }

  previous(): void {
    if (this.audio.currentTime > PREVIOUS_RESTART_SECONDS || this.chapterIndex() === 0) {
      this.seek(0);
    } else {
      this.goToChapter(this.chapterIndex() - 1, 0, !this.audio.paused);
    }
  }

  next(): void {
    if (this.hasNext()) {
      this.goToChapter(this.chapterIndex() + 1, 0, !this.audio.paused);
    }
  }

  playChapter(index: number): void {
    this.goToChapter(index, 0, true);
  }

  setRate(rate: number): void {
    this.applyRate(rate);
    this.remember(RATE_STORAGE_KEY, this.rate());
    this.savePosition();
  }

  /** Small steps, for keyboard shortcuts. */
  nudgeRate(direction: 1 | -1): void {
    this.setRate(this.rate() + direction * 0.05);
  }

  setVolume(volume: number): void {
    const clamped = Math.min(1, Math.max(0, volume));
    this.volume.set(clamped);
    this.audio.volume = clamped;
    if (clamped > 0 && this.muted()) {
      this.toggleMute();
    }
    this.remember(VOLUME_STORAGE_KEY, clamped);
  }

  toggleMute(): void {
    this.muted.update((m) => !m);
    this.audio.muted = this.muted();
  }

  /** Pauses after the given minutes, or at the end of the chapter; null turns the timer off. */
  setSleepTimer(minutes: number | 'chapter' | null): void {
    this.clearSleepTimer();
    if (minutes === null) {
      return;
    }
    if (minutes === 'chapter') {
      this.sleepTimer.set({ kind: 'chapter' });
      return;
    }
    const endsAt = Date.now() + minutes * 60_000;
    this.sleepTimer.set({ kind: 'minutes', endsAt, minutes });
    this.sleepRemaining.set(minutes * 60);
    this.sleepTicker = setInterval(() => this.sleepRemaining.set(Math.max(0, Math.round((endsAt - Date.now()) / 1000))), 1000);
    this.sleepTimeout = setTimeout(() => this.fadeOutAndPause(), Math.max(0, minutes * 60_000 - SLEEP_FADE_MS));
  }

  close(): void {
    this.savePosition();
    this.openSubscription?.unsubscribe();
    this.refreshSubscription?.unsubscribe();
    this.clearSleepTimer();
    this.audio.pause();
    this.audio.removeAttribute('src');
    this.audio.load();
    this.session.set(null);
    this.playing.set(false);
    this.buffering.set(false);
    this.currentTime.set(0);
    this.duration.set(0);
    this.notice.set(null);
    if ('mediaSession' in navigator) {
      navigator.mediaSession.metadata = null;
    }
  }

  chapterDownloadUrl(chapter: AudioChapter): string {
    const session = this.session()!;
    return this.api.chapterDownloadUrl(session.fanficId, session.source, chapter.number);
  }

  downloadAllUrl(): string {
    const session = this.session()!;
    return this.api.audiobookDownloadUrl(session.fanficId, session.source);
  }

  // ---- internals ----------------------------------------------------------

  private start(fanfic: Fanfic, detail: AudiobookDetail, options: { chapter?: number; fromStart?: boolean }): void {
    if (detail.chapters.length === 0) {
      this.notice.set('waitingForNext');
      return;
    }
    const audiobook = detail.audiobook;
    this.session.set({
      fanficId: fanfic.id,
      storyTitle: fanfic.title ?? fanfic.sourceUrl,
      source: audiobook.source,
      editionLabel:
        audiobook.source === ORIGINAL_SOURCE ? this.i18n.t('audio.original') : this.i18n.languageName(audiobook.source),
      audiobook,
      chapters: detail.chapters
    });
    // Each book keeps its own speed; a new one starts at the speed used last.
    if (audiobook.playbackRate) {
      this.applyRate(audiobook.playbackRate);
    }

    let index = 0;
    let position = 0;
    if (options.chapter != null) {
      index = Math.max(0, detail.chapters.findIndex((c) => c.number === options.chapter));
    } else if (!options.fromStart && audiobook.lastChapter != null) {
      const saved = detail.chapters.findIndex((c) => c.number === audiobook.lastChapter);
      if (saved >= 0) {
        index = saved;
        position = Math.max(0, (audiobook.lastPositionSeconds ?? 0) - RESUME_REWIND_SECONDS);
        // Finished that chapter: carry on with the next one.
        if (position >= detail.chapters[saved].durationSeconds - RESUME_REWIND_SECONDS - 1) {
          if (saved + 1 < detail.chapters.length) {
            index = saved + 1;
          }
          position = 0;
        }
      }
    }
    this.goToChapter(index, position, true);
    this.watchWhileGenerating();
  }

  private goToChapter(index: number, position: number, autoplay: boolean): void {
    const session = this.session();
    if (!session) {
      return;
    }
    this.chapterIndex.set(index);
    this.currentTime.set(position);
    this.duration.set(session.chapters[index].durationSeconds);
    this.pendingSeek = position > 0 ? position : null;
    const version = `${session.audiobook.voice}|${session.audiobook.speaker ?? ''}`;
    this.audio.src = this.api.chapterAudioUrl(session.fanficId, session.source, session.chapters[index].number, version);
    this.audio.playbackRate = this.rate();
    this.audio.defaultPlaybackRate = this.rate();
    this.buffering.set(true);
    this.updateMediaMetadata();
    this.savePosition(false, position);
    if (autoplay) {
      this.play();
    }
  }

  private applyRate(rate: number): void {
    const clamped = Math.round(Math.min(MAX_RATE, Math.max(MIN_RATE, rate)) * 100) / 100;
    this.rate.set(clamped);
    this.audio.playbackRate = clamped;
    this.audio.defaultPlaybackRate = clamped;
    this.updatePositionState();
  }

  private applyPendingSeek(): void {
    if (this.pendingSeek != null) {
      this.audio.currentTime = this.pendingSeek;
      this.pendingSeek = null;
    }
    this.audio.playbackRate = this.rate();
  }

  private onTimeUpdate(): void {
    this.currentTime.set(this.audio.currentTime);
    if (this.playing() && Date.now() - this.lastSavedAt > SAVE_INTERVAL_MS) {
      this.savePosition();
    }
    this.updatePositionState();
  }

  private onEnded(): void {
    if (this.sleepTimer()?.kind === 'chapter') {
      this.clearSleepTimer();
      this.savePosition();
      return;
    }
    if (this.hasNext()) {
      this.goToChapter(this.chapterIndex() + 1, 0, true);
      return;
    }
    const session = this.session();
    if (session && isAudioRunning(session.audiobook)) {
      this.notice.set('waitingForNext');
      // Picks the next chapter up as soon as it is narrated.
      this.refresh(true);
    } else {
      this.notice.set('finished');
    }
    this.savePosition();
  }

  /** While the audiobook is still being narrated, new chapters join the playlist as they finish. */
  private watchWhileGenerating(): void {
    this.refreshSubscription?.unsubscribe();
    this.refreshSubscription = timer(REFRESH_WHILE_GENERATING_MS, REFRESH_WHILE_GENERATING_MS).subscribe(() => {
      const session = this.session();
      if (!session || !isAudioRunning(session.audiobook)) {
        this.refreshSubscription?.unsubscribe();
        return;
      }
      this.refresh(false);
    });
  }

  private refresh(continueIfWaiting: boolean): void {
    const session = this.session();
    if (!session) {
      return;
    }
    this.api.audiobook(session.fanficId, session.source).subscribe({
      next: (detail) => {
        const current = this.session();
        if (!current || current.fanficId !== session.fanficId || current.source !== session.source) {
          return;
        }
        this.session.set({ ...current, audiobook: detail.audiobook, chapters: detail.chapters });
        if ((continueIfWaiting || this.notice() === 'waitingForNext') && this.hasNext() && this.audio.ended) {
          this.notice.set(null);
          this.goToChapter(this.chapterIndex() + 1, 0, true);
        } else if (this.notice() === 'waitingForNext' && !isAudioRunning(detail.audiobook)) {
          this.notice.set('finished');
        }
      }
    });
  }

  /**
   * @param at the position to save, when the element can't report it yet (a chapter's file is still loading)
   */
  private savePosition(onExit = false, at?: number): void {
    const session = this.session();
    const chapter = this.chapter();
    if (!session || !chapter) {
      return;
    }
    this.lastSavedAt = Date.now();
    const position = Math.round((at ?? this.pendingSeek ?? this.audio.currentTime) * 10) / 10;
    const save: PendingSave = {
      fanficId: session.fanficId,
      source: session.source,
      chapter: chapter.number,
      position,
      rate: this.rate()
    };
    if (onExit) {
      this.api.savePositionOnExit(save.fanficId, save.source, save.chapter, save.position, save.rate);
      return;
    }
    this.store.updateListeningPosition(save.fanficId, save.source, save.chapter, save.position, save.rate);
    this.send(save);
  }

  /**
   * One save at a time, so they reach the server in order: at the end of a chapter, the pause there and
   * the start of the next one are saved moments apart, and the earlier must not land last.
   */
  private send(save: PendingSave): void {
    if (this.saving) {
      this.queuedSave = save; // Only the latest matters.
      return;
    }
    this.saving = true;
    this.api.savePosition(save.fanficId, save.source, save.chapter, save.position, save.rate).subscribe({
      error: () => this.sent(), // A missed save is made good by the next one.
      complete: () => this.sent()
    });
  }

  private sent(): void {
    this.saving = false;
    const next = this.queuedSave;
    this.queuedSave = null;
    if (next) {
      this.send(next);
    }
  }

  private fadeOutAndPause(): void {
    const startVolume = this.audio.volume;
    const steps = 40;
    let step = 0;
    this.fadeInterval = setInterval(() => {
      step++;
      this.audio.volume = Math.max(0, startVolume * (1 - step / steps));
      if (step >= steps) {
        this.pause();
        this.audio.volume = this.volume();
        this.clearSleepTimer();
      }
    }, SLEEP_FADE_MS / steps);
  }

  private clearSleepTimer(): void {
    if (this.sleepTimeout) {
      clearTimeout(this.sleepTimeout);
    }
    if (this.sleepTicker) {
      clearInterval(this.sleepTicker);
    }
    if (this.fadeInterval) {
      clearInterval(this.fadeInterval);
      this.audio.volume = this.volume();
    }
    this.sleepTimeout = this.sleepTicker = this.fadeInterval = null;
    this.sleepTimer.set(null);
    this.sleepRemaining.set(0);
  }

  // ---- Media Session: lock screen, notification and headset controls ------

  private setUpMediaSession(): void {
    if (!('mediaSession' in navigator)) {
      return;
    }
    const handlers: [MediaSessionAction, MediaSessionActionHandler][] = [
      ['play', () => this.play()],
      ['pause', () => this.pause()],
      ['stop', () => this.pause()],
      ['seekbackward', (d) => this.skip(-(d.seekOffset ?? SKIP_BACK_SECONDS))],
      ['seekforward', (d) => this.skip(d.seekOffset ?? SKIP_FORWARD_SECONDS)],
      ['seekto', (d) => d.seekTime != null && this.seek(d.seekTime)],
      ['previoustrack', () => this.previous()],
      ['nexttrack', () => this.next()]
    ];
    for (const [action, handler] of handlers) {
      try {
        navigator.mediaSession.setActionHandler(action, handler);
      } catch {
        // Not every browser supports every action.
      }
    }
  }

  private updateMediaMetadata(): void {
    const session = this.session();
    const chapter = this.chapter();
    if (!('mediaSession' in navigator) || !session || !chapter || typeof MediaMetadata === 'undefined') {
      return;
    }
    navigator.mediaSession.metadata = new MediaMetadata({
      title: chapter.title,
      artist: session.storyTitle,
      album: `${session.storyTitle} · ${session.editionLabel}`
    });
  }

  private updatePositionState(): void {
    if (!('mediaSession' in navigator) || !navigator.mediaSession.setPositionState) {
      return;
    }
    const duration = this.duration();
    if (!duration || !Number.isFinite(duration)) {
      return;
    }
    try {
      navigator.mediaSession.setPositionState({
        duration,
        playbackRate: this.rate(),
        position: Math.min(this.audio.currentTime, duration)
      });
    } catch {
      // Ignored: the browser rejects states it considers inconsistent mid-seek.
    }
  }

  private listen(event: string, handler: () => void): void {
    this.audio.addEventListener(event, handler);
  }

  private storedNumber(key: string, fallback: number, min: number, max: number): number {
    try {
      const value = Number(localStorage.getItem(key));
      return localStorage.getItem(key) != null && Number.isFinite(value) && value >= min && value <= max ? value : fallback;
    } catch {
      return fallback;
    }
  }

  private remember(key: string, value: number): void {
    try {
      localStorage.setItem(key, String(value));
    } catch {
      // Storage can be blocked; the setting still applies for this visit.
    }
  }
}
