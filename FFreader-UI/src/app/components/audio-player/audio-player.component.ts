import { ChangeDetectionStrategy, Component, computed, HostListener, inject, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatDividerModule } from '@angular/material/divider';
import { MatIconModule } from '@angular/material/icon';
import { MatMenuModule } from '@angular/material/menu';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatSliderModule } from '@angular/material/slider';
import { MatTooltipModule } from '@angular/material/tooltip';

import { I18nService } from '../../i18n/i18n.service';
import { AudioPlayerService, PLAYBACK_RATES, SLEEP_MINUTES } from '../../services/audio-player.service';
import { formatClock, formatDuration } from '../../services/time-format';

/** The player docked at the bottom of the page while an audiobook is open. */
@Component({
  selector: 'app-audio-player',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    MatButtonModule,
    MatDividerModule,
    MatIconModule,
    MatMenuModule,
    MatProgressSpinnerModule,
    MatSliderModule,
    MatTooltipModule
  ],
  templateUrl: './audio-player.component.html',
  styleUrl: './audio-player.component.scss'
})
export class AudioPlayerComponent {
  readonly player = inject(AudioPlayerService);
  readonly i18n = inject(I18nService);
  readonly rates = PLAYBACK_RATES;
  readonly sleepMinutes = SLEEP_MINUTES;

  /** While the seek bar is dragged, it shows the drag position instead of the playing one. */
  private readonly scrubbing = signal<number | null>(null);

  readonly displayTime = computed(() => this.scrubbing() ?? this.player.currentTime());
  readonly remaining = computed(() => Math.max(0, this.player.duration() - this.displayTime()) / this.player.rate());
  readonly rateLabel = computed(() => this.formatRate(this.player.rate()));
  readonly playLabel = computed(() => this.i18n.t(this.player.playing() ? 'player.pause' : 'player.play'));

  readonly subtitle = computed(() => {
    const session = this.player.session();
    const chapter = this.player.chapter();
    if (!session || !chapter) {
      return '';
    }
    return this.i18n.t('player.chapterOf', {
      title: chapter.title,
      index: this.player.chapterIndex() + 1,
      count: session.chapters.length
    });
  });

  readonly noticeText = computed(() => {
    switch (this.player.notice()) {
      case 'waitingForNext':
        return this.i18n.t('player.waitingForNext');
      case 'finished':
        return this.i18n.t('player.finished');
      case 'loadFailed':
        return this.i18n.t('player.loadFailed');
      case 'playFailed':
        return this.i18n.t('player.playFailed');
      default:
        return null;
    }
  });

  readonly sleepLabel = computed(() => {
    const timer = this.player.sleepTimer();
    if (!timer) {
      return this.i18n.t('player.sleepTimer');
    }
    return timer.kind === 'chapter'
      ? this.i18n.t('player.sleepEndOfChapter')
      : this.i18n.t('player.sleepIn', { time: formatClock(this.player.sleepRemaining()) });
  });

  readonly volumeIcon = computed(() => {
    if (this.player.muted() || this.player.volume() === 0) {
      return 'volume_off';
    }
    return this.player.volume() < 0.5 ? 'volume_down' : 'volume_up';
  });

  clock(seconds: number): string {
    return formatClock(seconds);
  }

  length(seconds: number): string {
    return formatDuration(seconds, this.i18n);
  }

  formatRate(rate: number): string {
    return `${new Intl.NumberFormat(this.i18n.language(), { maximumFractionDigits: 2 }).format(rate)}×`;
  }

  onScrub(event: Event): void {
    this.scrubbing.set(Number((event.target as HTMLInputElement).value));
  }

  onSeek(event: Event): void {
    this.player.seek(Number((event.target as HTMLInputElement).value));
    this.scrubbing.set(null);
  }

  onVolume(event: Event): void {
    this.player.setVolume(Number((event.target as HTMLInputElement).value));
  }

  seekValueText(): string {
    return this.i18n.t('player.seekValue', {
      current: formatClock(this.displayTime()),
      total: formatClock(this.player.duration())
    });
  }

  /**
   * Space or K play and pause, arrows or J/L skip, N/P change chapter, [ and ] change speed, M mutes.
   * Ignored while typing, and for keys a focused control handles itself.
   */
  @HostListener('document:keydown', ['$event'])
  onKeydown(event: KeyboardEvent): void {
    if (!this.player.session() || event.ctrlKey || event.metaKey || event.altKey || event.defaultPrevented) {
      return;
    }
    const target = event.target as HTMLElement | null;
    const tag = target?.tagName;
    if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || target?.isContentEditable) {
      return;
    }
    if (target?.closest('.cdk-overlay-container')) {
      return; // A dialog or menu is open and has its own keys.
    }
    if (target?.closest('app-reader')) {
      return; // The reader uses Space to scroll and the arrows to turn chapters.
    }
    const onControl = tag === 'BUTTON' || tag === 'A' || target?.getAttribute('role') === 'button';
    const actions: Record<string, () => void> = {
      k: () => this.player.toggle(),
      j: () => this.player.skipBack(),
      l: () => this.player.skipForward(),
      n: () => this.player.next(),
      p: () => this.player.previous(),
      m: () => this.player.toggleMute(),
      '[': () => this.player.nudgeRate(-1),
      ']': () => this.player.nudgeRate(1)
    };
    if (!onControl) {
      Object.assign(actions, {
        ' ': () => this.player.toggle(),
        ArrowLeft: () => this.player.skipBack(),
        ArrowRight: () => this.player.skipForward()
      });
    }
    const action = actions[event.key.length === 1 ? event.key.toLowerCase() : event.key];
    if (action) {
      event.preventDefault();
      action();
    }
  }
}
