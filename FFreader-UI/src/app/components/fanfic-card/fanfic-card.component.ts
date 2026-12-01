import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, inject, input, output } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatDividerModule } from '@angular/material/divider';
import { MatIconModule } from '@angular/material/icon';
import { MatMenuModule } from '@angular/material/menu';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatTooltipModule } from '@angular/material/tooltip';

import { I18nService } from '../../i18n/i18n.service';
import {
  Audiobook,
  Fanfic,
  fandomsOf,
  FanficFilter,
  isAudioRunning,
  isPlayable,
  isStoryBusy,
  isTranslationRunning,
  ORIGINAL_SOURCE,
  ReadingPosition,
  Translation
} from '../../models/fanfic.model';
import { AudioPlayerService } from '../../services/audio-player.service';
import { ReaderState } from '../../services/reader-state.service';
import { FanficStore } from '../../services/fanfic-store.service';
import { formatDuration } from '../../services/time-format';
import { StatusBadgeComponent } from '../status-badge/status-badge.component';

export type FanficActionType =
  | 'favorite'
  | 'rate'
  | 'loadMissing'
  | 'checkUpdates'
  | 'reload'
  | 'delete'
  | 'translate'
  | 'translateLanguage'
  | 'deleteTranslation'
  | 'audio'
  | 'regenerateAudio'
  | 'deleteAudio'
  | 'refreshInfo'
  | 'cancelTranslation'
  | 'cancelAudio';

export interface FanficAction {
  type: FanficActionType;
  fanfic: Fanfic;
  /** For translation actions: the target language. */
  language?: string;
  /** For audio actions: "original" or a translation's language. */
  source?: string;
  /** For "rate": the reader's score, 1 to 10, or 0 to clear it. */
  rating?: number;
}

interface DownloadFile {
  label: string;
  icon: string;
  url: string;
}

const AUDIO_ICONS: Record<Audiobook['status'], string> = {
  PENDING: 'schedule',
  GENERATING: 'sync',
  READY: 'headphones',
  READY_PARTIALLY: 'warning',
  FAILED: 'error',
  CANCELLED: 'stop_circle'
};

const TRANSLATION_ICONS: Record<Translation['status'], string> = {
  PENDING: 'schedule',
  TRANSLATING: 'sync',
  TRANSLATED: 'check_circle',
  TRANSLATED_PARTIALLY: 'warning',
  FAILED: 'error',
  CANCELLED: 'stop_circle'
};

@Component({
  selector: 'app-fanfic-card',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    DatePipe,
    MatButtonModule,
    MatDividerModule,
    MatIconModule,
    MatMenuModule,
    MatProgressBarModule,
    MatTooltipModule,
    StatusBadgeComponent
  ],
  templateUrl: './fanfic-card.component.html',
  styleUrl: './fanfic-card.component.scss'
})
export class FanficCardComponent {
  private readonly store = inject(FanficStore);
  readonly player = inject(AudioPlayerService);
  protected readonly Math = Math;
  private readonly reader = inject(ReaderState);
  readonly i18n = inject(I18nService);

  readonly fanfic = input.required<Fanfic>();
  readonly action = output<FanficAction>();

  readonly busy = computed(() => isStoryBusy(this.fanfic()));
  readonly loading = computed(() => ['PENDING', 'PARSING'].includes(this.fanfic().status));
  /** Translations and narration run beside each other, but hold back jobs that change the story. */
  readonly translationBusy = computed(
    () => this.fanfic().translations.some(isTranslationRunning) || this.fanfic().audiobooks.some(isAudioRunning)
  );

  /** The content rating has a chip of its own, beside the fandoms. */
  readonly tags = computed(() => {
    const { language, genre } = this.fanfic();
    return [language, genre].filter(Boolean).join(' · ');
  });

  /** One fandom, or each fandom of a crossover. */
  readonly fandoms = computed(() => fandomsOf(this.fanfic().fandom));

  readonly scores = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10];

  rate(rating: number): void {
    this.action.emit({ type: 'rate', fanfic: this.fanfic(), rating: this.fanfic().myRating === rating ? 0 : rating });
  }

  /** Colours a score: low, middling, good, great. */
  scoreLevel(score: number): string {
    return score <= 4 ? 'low' : score <= 6 ? 'mid' : score <= 8 ? 'good' : 'great';
  }

  readonly chapters = computed(() => {
    const { loadedChaptersCount: loaded, chaptersCount: total } = this.fanfic();
    if (total == null) {
      return null;
    }
    return loaded != null && loaded !== total
      ? this.i18n.t('card.chaptersOf', { loaded, count: total })
      : this.i18n.t('card.chapters', { count: total });
  });

  /** Determinate progress while chapters load; null before the chapter count is known. */
  readonly progress = computed(() => {
    const { status, loadedChaptersCount, chaptersCount } = this.fanfic();
    if (status !== 'PARSING' || !chaptersCount) {
      return null;
    }
    const loaded = loadedChaptersCount ?? 0;
    return {
      current: Math.min(loaded + 1, chaptersCount),
      total: chaptersCount,
      percent: Math.round((loaded / chaptersCount) * 100)
    };
  });

  /** Offers to load chapters the site has but the library doesn't. */
  readonly updateBanner = computed(() => {
    const story = this.fanfic();
    if (this.loading()) {
      return null;
    }
    if (story.newChaptersCount > 0) {
      return {
        icon: 'new_releases',
        text: this.i18n.t('card.newChapters', { count: story.newChaptersCount }),
        action: this.i18n.t('card.loadNew')
      };
    }
    if (story.missingChaptersCount > 0 && story.status !== 'PARSED') {
      return {
        icon: 'downloading',
        text: this.i18n.t('card.missingChapters', { count: story.missingChaptersCount }),
        action: this.i18n.t('card.loadMissing')
      };
    }
    return null;
  });

  readonly checkedLabel = computed(() => {
    const story = this.fanfic();
    if (story.checkingForUpdates) {
      return this.i18n.t('card.checking');
    }
    return story.lastCheckedAt ? this.i18n.t('card.checked', { time: this.i18n.timeAgo(story.lastCheckedAt) }) : null;
  });

  readonly files = computed<DownloadFile[]>(() => {
    const story = this.fanfic();
    const files: DownloadFile[] = [];
    if (story.downloadReady) {
      files.push({ label: this.i18n.t('card.downloadOriginal'), icon: 'menu_book', url: this.store.downloadUrl(story.id) });
    }
    for (const translation of story.translations) {
      if (translation.downloadReady) {
        files.push({
          label: this.i18n.languageName(translation.language),
          icon: 'translate',
          url: this.store.translationDownloadUrl(story.id, translation.language)
        });
      }
    }
    for (const audiobook of story.audiobooks) {
      if (isPlayable(audiobook)) {
        files.push({
          label: this.i18n.t('card.audioFile', { edition: this.editionName(audiobook) }),
          icon: 'headphones',
          url: this.store.audiobookDownloadUrl(story.id, audiobook.source)
        });
      }
    }
    return files;
  });

  readonly downloadAllUrl = computed(() => this.store.downloadAllUrl(this.fanfic().id));

  readonly canTranslate = computed(() => {
    const story = this.fanfic();
    return this.loading() || (story.loadedChaptersCount ?? 0) > 0;
  });

  /** Narration needs text: loaded chapters, or a translation. */
  readonly canNarrate = computed(() => {
    const story = this.fanfic();
    return (story.loadedChaptersCount ?? 0) > 0 || story.translations.some((t) => t.translatedChaptersCount > 0);
  });

  /** The audiobook listened to most recently, to resume with one click. */
  readonly resumable = computed(() => {
    const playable = this.fanfic().audiobooks.filter(isPlayable);
    const listened = playable
      .filter((a) => a.lastListenedAt)
      .sort((a, b) => b.lastListenedAt!.localeCompare(a.lastListenedAt!));
    return listened[0] ?? playable[0] ?? null;
  });

  /** Editions with text to read: the original and translated ones, each with where reading stopped. */
  readonly readable = computed(() => {
    const story = this.fanfic();
    const position = (source: string) => story.readingPositions.find((p) => p.source === source) ?? null;
    const editions: { source: string; label: string; position: ReadingPosition | null }[] = [];
    if ((story.loadedChaptersCount ?? 0) > 0) {
      editions.push({ source: ORIGINAL_SOURCE, label: this.i18n.t('audio.original'), position: position(ORIGINAL_SOURCE) });
    }
    for (const t of story.translations) {
      if (t.translatedChaptersCount > 0) {
        editions.push({ source: t.language, label: this.i18n.languageName(t.language), position: position(t.language) });
      }
    }
    return editions;
  });

  /** The edition read most recently, for "Continue reading" and the progress shown on the card. */
  readonly lastRead = computed(() => {
    const read = this.readable().filter((e) => e.position);
    return read.sort((a, b) => b.position!.updatedAt.localeCompare(a.position!.updatedAt))[0] ?? null;
  });

  /** Shows only stories like this one in some respect, such as its fandom or a pairing. */
  filterBy(change: Partial<FanficFilter>): void {
    this.store.updateFilter(change);
    window.scrollTo({ top: 0, behavior: 'smooth' });
  }

  translationTooltip(translation: Translation): string {
    if (translation.errorMessage) {
      return translation.errorMessage;
    }
    if (translation.status === 'CANCELLED') {
      return this.i18n.t('card.translationStopped', {
        done: translation.translatedChaptersCount,
        total: translation.totalChapters
      });
    }
    return translation.outdated ? this.i18n.t('card.translationOutdated') : '';
  }

  read(source: string): void {
    this.reader.open(this.fanfic(), source);
  }

  readingLabel(position: ReadingPosition | null): string {
    if (!position) {
      return this.i18n.t('card.notStarted');
    }
    return this.i18n.t('card.readingAt', { chapter: position.chapter, percent: Math.round(position.progress * 100) });
  }

  emit(type: FanficActionType, language?: string): void {
    this.action.emit({ type, fanfic: this.fanfic(), language });
  }

  emitAudio(type: FanficActionType, source?: string): void {
    this.action.emit({ type, fanfic: this.fanfic(), source });
  }

  play(audiobook: Audiobook, fromStart = false): void {
    this.player.open(this.fanfic(), audiobook, { fromStart });
  }

  /** The main audio button: resume, or open the narration dialog. */
  listen(): void {
    const audiobook = this.resumable();
    if (audiobook) {
      if (this.isPlayingNow(audiobook)) {
        this.player.pause();
      } else {
        this.play(audiobook);
      }
    } else {
      this.emitAudio('audio');
    }
  }

  isPlayingNow(audiobook: Audiobook): boolean {
    return this.player.isCurrent(this.fanfic().id, audiobook.source) && this.player.playing();
  }

  audioIcon(audiobook: Audiobook): string {
    if (this.isPlayingNow(audiobook)) {
      return 'graphic_eq';
    }
    return audiobook.outdated ? 'update' : AUDIO_ICONS[audiobook.status];
  }

  editionName(audiobook: Audiobook): string {
    return audiobook.source === ORIGINAL_SOURCE
      ? this.i18n.t('audio.original')
      : this.i18n.languageName(audiobook.source);
  }

  /** "3 of 12" while narrating, otherwise the length; plus how far the listener got. */
  audioDetail(audiobook: Audiobook): string {
    if (isAudioRunning(audiobook) && audiobook.totalChapters > 0) {
      return this.i18n.t('card.translationProgress', {
        done: audiobook.generatedChaptersCount,
        total: audiobook.totalChapters
      });
    }
    return audiobook.durationSeconds > 0 ? formatDuration(audiobook.durationSeconds, this.i18n) : '';
  }

  /** Where listening stopped, e.g. "Chapter 4 of 12". */
  audioPosition(audiobook: Audiobook): string | null {
    if (audiobook.lastChapter == null) {
      return null;
    }
    return this.i18n.t('card.audioPosition', { chapter: audiobook.lastChapter, total: audiobook.generatedChaptersCount });
  }

  audioLabel(audiobook: Audiobook): string {
    return this.i18n.t('card.audioActions', {
      edition: this.editionName(audiobook),
      status: this.i18n.t(`audioStatus.${audiobook.status}`)
    });
  }

  audioTooltip(audiobook: Audiobook): string {
    if (audiobook.errorMessage) {
      return audiobook.errorMessage;
    }
    if (audiobook.status === 'CANCELLED') {
      return this.i18n.t('card.audioStopped', { done: audiobook.generatedChaptersCount, total: audiobook.totalChapters });
    }
    if (audiobook.outdated) {
      return this.i18n.t('card.audioOutdated');
    }
    return this.audioPosition(audiobook) ?? '';
  }

  isPlayable(audiobook: Audiobook): boolean {
    return isPlayable(audiobook);
  }

  isAudioRunning(audiobook: Audiobook): boolean {
    return isAudioRunning(audiobook);
  }

  audioDownloadUrl(audiobook: Audiobook): string {
    return this.store.audiobookDownloadUrl(this.fanfic().id, audiobook.source);
  }

  translationIcon(translation: Translation): string {
    return TRANSLATION_ICONS[translation.status];
  }

  translationDetail(translation: Translation): string | null {
    if (isTranslationRunning(translation) && translation.totalChapters > 0) {
      return this.i18n.t('card.translationProgress', {
        done: translation.translatedChaptersCount,
        total: translation.totalChapters
      });
    }
    return null;
  }

  translationLabel(translation: Translation): string {
    return this.i18n.t('card.translationActions', {
      language: this.i18n.languageName(translation.language),
      status: this.i18n.t(`translationStatus.${translation.status}`)
    });
  }

  isRunning(translation: Translation): boolean {
    return isTranslationRunning(translation);
  }

  translationDownloadUrl(translation: Translation): string {
    return this.store.translationDownloadUrl(this.fanfic().id, translation.language);
  }
}
