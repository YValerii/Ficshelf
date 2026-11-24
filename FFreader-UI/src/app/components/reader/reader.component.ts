import {
  afterNextRender,
  ChangeDetectionStrategy,
  Component,
  computed,
  DestroyRef,
  effect,
  ElementRef,
  inject,
  Injector,
  signal,
  untracked,
  viewChild
} from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatDividerModule } from '@angular/material/divider';
import { MatIconModule } from '@angular/material/icon';
import { MatMenuModule } from '@angular/material/menu';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatTooltipModule } from '@angular/material/tooltip';
import { Subscription } from 'rxjs';

import { I18nService } from '../../i18n/i18n.service';
import { isPlayable, ORIGINAL_SOURCE, ReaderBook, ReaderChapter } from '../../models/fanfic.model';
import { AudioPlayerService } from '../../services/audio-player.service';
import { FanficStore } from '../../services/fanfic-store.service';
import { FanficService } from '../../services/fanfic.service';
import { ReaderState, ReaderTarget } from '../../services/reader-state.service';

export type ReaderTheme = 'auto' | 'light' | 'sepia' | 'dark';
export type ReaderFont = 'serif' | 'sans';

interface ReaderPrefs {
  fontSize: number;
  font: ReaderFont;
  theme: ReaderTheme;
  lineHeight: number;
}

const PREFS_KEY = 'ffreader-reader';
const DEFAULT_PREFS: ReaderPrefs = { fontSize: 19, font: 'serif', theme: 'auto', lineHeight: 1.7 };
const MIN_FONT = 14;
const MAX_FONT = 30;
const SAVE_DELAY_MS = 1500;
/** A paragraph counts as being read once it reaches this far below the top bar. */
const READ_LINE_PX = 24;

/** Reads an edition of a story in the app, and resumes where reading stopped. */
@Component({
  selector: 'app-reader',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    MatButtonModule,
    MatDividerModule,
    MatIconModule,
    MatMenuModule,
    MatProgressBarModule,
    MatProgressSpinnerModule,
    MatTooltipModule
  ],
  templateUrl: './reader.component.html',
  styleUrl: './reader.component.scss',
  host: {
    '[class.is-open]': '!!state.target()',
    '[class.with-player]': '!!player.session()',
    '[attr.data-theme]': 'prefs().theme',
    '[attr.data-font]': 'prefs().font',
    '[style.--reader-font-size.px]': 'prefs().fontSize',
    '[style.--reader-line-height]': 'prefs().lineHeight',
    '(keydown)': 'onKeydown($event)'
  }
})
export class ReaderComponent {
  readonly state = inject(ReaderState);
  readonly player = inject(AudioPlayerService);
  readonly i18n = inject(I18nService);
  private readonly api = inject(FanficService);
  private readonly store = inject(FanficStore);
  private readonly injector = inject(Injector);

  private readonly scroller = viewChild<ElementRef<HTMLElement>>('scroller');

  readonly book = signal<ReaderBook | null>(null);
  readonly chapter = signal<ReaderChapter | null>(null);
  readonly chapterIndex = signal(0);
  readonly loading = signal(false);
  readonly failed = signal(false);
  /** Through the chapter on screen, 0 to 1. */
  readonly chapterProgress = signal(0);
  readonly prefs = signal<ReaderPrefs>(loadPrefs());

  readonly target = computed(() => this.state.target());
  readonly progress = computed(() => {
    const count = this.book()?.chapters.length ?? 0;
    return count ? Math.min(1, (this.chapterIndex() + this.chapterProgress()) / count) : 0;
  });
  readonly hasPrevious = computed(() => this.chapterIndex() > 0);
  readonly hasNext = computed(() => this.chapterIndex() < (this.book()?.chapters.length ?? 0) - 1);
  readonly editionLabel = computed(() => {
    const source = this.target()?.source;
    if (!source) {
      return '';
    }
    return source === ORIGINAL_SOURCE ? this.i18n.t('audio.original') : this.i18n.languageName(source);
  });
  /** The audiobook of this edition, when it has something to play. */
  readonly audiobook = computed(() => {
    const target = this.target();
    const fanfic = target && this.store.fanfics().find((f) => f.id === target.fanfic.id);
    const audiobook = (fanfic ?? target?.fanfic)?.audiobooks.find((a) => a.source === target?.source);
    return audiobook && isPlayable(audiobook) ? audiobook : null;
  });

  private loadSubscription: Subscription | null = null;
  private saveTimer: ReturnType<typeof setTimeout> | null = null;
  private scrollFrame = 0;
  /** The paragraph at the top of the screen. */
  private paragraph = 0;
  /** Until the saved position has been scrolled to, scrolling isn't the reader's doing. */
  private restoring = false;
  private dirty = false;

  constructor() {
    effect(() => {
      const target = this.state.target();
      untracked(() => (target ? this.start(target) : this.stop()));
    });

    const onHide = () => {
      if (document.visibilityState === 'hidden') {
        this.save(true);
      }
    };
    const onPageHide = () => this.save(true);
    document.addEventListener('visibilitychange', onHide);
    window.addEventListener('pagehide', onPageHide);
    inject(DestroyRef).onDestroy(() => {
      document.removeEventListener('visibilitychange', onHide);
      window.removeEventListener('pagehide', onPageHide);
      this.stop();
    });
  }

  close(): void {
    this.state.close();
  }

  retry(): void {
    const target = this.target();
    if (target) {
      this.start(target);
    }
  }

  goTo(index: number): void {
    const book = this.book();
    if (!book || index < 0 || index >= book.chapters.length) {
      return;
    }
    this.save();
    this.loadChapter(index, 0);
  }

  previous(): void {
    this.goTo(this.chapterIndex() - 1);
  }

  next(): void {
    this.goTo(this.chapterIndex() + 1);
  }

  /** Plays this edition's audiobook from the start of the chapter on screen. */
  listen(): void {
    const target = this.target();
    const audiobook = this.audiobook();
    const chapter = this.chapter();
    if (target && audiobook && chapter) {
      const fanfic = this.store.fanfics().find((f) => f.id === target.fanfic.id) ?? target.fanfic;
      const narrated = chapter.number <= audiobook.generatedChaptersCount;
      this.player.open(fanfic, audiobook, narrated ? { chapter: chapter.number } : {});
    }
  }

  changeFontSize(delta: number): void {
    this.updatePrefs({ fontSize: Math.min(MAX_FONT, Math.max(MIN_FONT, this.prefs().fontSize + delta)) });
  }

  setFont(font: ReaderFont): void {
    this.updatePrefs({ font });
  }

  setTheme(theme: ReaderTheme): void {
    this.updatePrefs({ theme });
  }

  setLineHeight(lineHeight: number): void {
    this.updatePrefs({ lineHeight });
  }

  onScroll(): void {
    if (this.scrollFrame) {
      return;
    }
    this.scrollFrame = requestAnimationFrame(() => {
      this.scrollFrame = 0;
      this.measure();
      if (!this.restoring) {
        this.dirty = true;
        this.scheduleSave();
      }
    });
  }

  onKeydown(event: KeyboardEvent): void {
    if (event.ctrlKey || event.metaKey || event.altKey) {
      return;
    }
    if ((event.target as HTMLElement | null)?.closest('.cdk-overlay-container')) {
      return;
    }
    if (event.key === 'Escape') {
      event.preventDefault();
      this.close();
    } else if (event.key === 'ArrowLeft' && this.hasPrevious()) {
      event.preventDefault();
      this.previous();
    } else if (event.key === 'ArrowRight' && this.hasNext()) {
      event.preventDefault();
      this.next();
    }
  }

  percent(value: number): string {
    return new Intl.NumberFormat(this.i18n.language(), { style: 'percent', maximumFractionDigits: 0 }).format(value);
  }

  // ---- loading ------------------------------------------------------------

  private start(target: ReaderTarget): void {
    this.stop();
    document.body.classList.add('reader-open');
    this.book.set(null);
    this.chapter.set(null);
    this.failed.set(false);
    this.loading.set(true);
    this.loadSubscription = this.api.readerBook(target.fanfic.id, target.source).subscribe({
      next: (book) => {
        this.book.set(book);
        if (book.chapters.length === 0) {
          this.loading.set(false);
          return;
        }
        let index = 0;
        let paragraph = 0;
        const saved = book.position;
        if (saved) {
          const found = book.chapters.findIndex((c) => c.number === saved.chapter);
          if (found >= 0) {
            index = found;
            paragraph = saved.paragraph;
          }
        }
        this.loadChapter(index, paragraph);
      },
      error: () => {
        this.loading.set(false);
        this.failed.set(true);
      }
    });
  }

  private loadChapter(index: number, paragraph: number): void {
    const target = this.target();
    const book = this.book();
    if (!target || !book) {
      return;
    }
    this.loadSubscription?.unsubscribe();
    this.loading.set(true);
    this.failed.set(false);
    this.restoring = true;
    this.loadSubscription = this.api.readerChapter(target.fanfic.id, target.source, book.chapters[index].number).subscribe({
      next: (chapter) => {
        this.chapterIndex.set(index);
        this.chapter.set(chapter);
        this.loading.set(false);
        this.paragraph = Math.min(paragraph, Math.max(0, chapter.paragraphs.length - 1));
        afterNextRender(() => this.restore(this.paragraph), { injector: this.injector });
      },
      error: () => {
        this.loading.set(false);
        this.failed.set(true);
        this.restoring = false;
      }
    });
  }

  /** Scrolls to the paragraph reading stopped at, then starts tracking. */
  private restore(paragraph: number): void {
    const scroller = this.scroller()?.nativeElement;
    if (!scroller) {
      this.restoring = false;
      return;
    }
    const element = paragraph > 0 ? scroller.querySelector<HTMLElement>(`[data-p="${paragraph}"]`) : null;
    scroller.scrollTop = element ? element.offsetTop - READ_LINE_PX : 0;
    scroller.focus({ preventScroll: true });
    this.measure();
    // A new chapter is a new position, even before any scrolling.
    this.dirty = true;
    this.save();
    // Scroll events from the jump above arrive a frame later.
    requestAnimationFrame(() => requestAnimationFrame(() => (this.restoring = false)));
  }

  private stop(): void {
    this.save();
    this.loadSubscription?.unsubscribe();
    this.loadSubscription = null;
    if (this.saveTimer) {
      clearTimeout(this.saveTimer);
      this.saveTimer = null;
    }
    document.body.classList.remove('reader-open');
  }

  // ---- position ------------------------------------------------------------

  /** Finds the paragraph at the top of the screen, and how far through the chapter that is. */
  private measure(): void {
    const scroller = this.scroller()?.nativeElement;
    if (!scroller) {
      return;
    }
    const scrollable = scroller.scrollHeight - scroller.clientHeight;
    this.chapterProgress.set(scrollable > 0 ? Math.min(1, scroller.scrollTop / scrollable) : 1);
    const line = scroller.scrollTop + READ_LINE_PX + 1;
    const paragraphs = scroller.querySelectorAll<HTMLElement>('[data-p]');
    // Binary search: the last paragraph that starts above the reading line.
    let low = 0;
    let high = paragraphs.length - 1;
    let found = 0;
    while (low <= high) {
      const mid = (low + high) >> 1;
      if (paragraphs[mid].offsetTop <= line) {
        found = mid;
        low = mid + 1;
      } else {
        high = mid - 1;
      }
    }
    this.paragraph = found;
  }

  private scheduleSave(): void {
    if (this.saveTimer) {
      clearTimeout(this.saveTimer);
    }
    this.saveTimer = setTimeout(() => {
      this.saveTimer = null;
      this.save();
    }, SAVE_DELAY_MS);
  }

  private save(onExit = false): void {
    const target = this.target();
    const chapter = this.chapter();
    if (!target || !chapter || !this.dirty || this.restoring) {
      return;
    }
    this.dirty = false;
    const progress = Math.round(this.progress() * 10000) / 10000;
    const { id } = target.fanfic;
    if (onExit) {
      this.api.saveReadingPositionOnExit(id, target.source, chapter.number, this.paragraph, progress);
      return;
    }
    this.store.updateReadingPosition(id, {
      source: target.source,
      chapter: chapter.number,
      paragraph: this.paragraph,
      progress,
      updatedAt: new Date().toISOString()
    });
    this.api.saveReadingPosition(id, target.source, chapter.number, this.paragraph, progress).subscribe({
      error: () => (this.dirty = true) // Tried again with the next save.
    });
  }

  private updatePrefs(change: Partial<ReaderPrefs>): void {
    // Keep the same paragraph at the top when the text reflows.
    const paragraph = this.paragraph;
    this.prefs.update((p) => ({ ...p, ...change }));
    try {
      localStorage.setItem(PREFS_KEY, JSON.stringify(this.prefs()));
    } catch {
      // Storage can be blocked; the change still applies for this visit.
    }
    this.restoring = true;
    afterNextRender(
      () => {
        const element = this.scroller()?.nativeElement.querySelector<HTMLElement>(`[data-p="${paragraph}"]`);
        const scroller = this.scroller()?.nativeElement;
        if (scroller && element) {
          scroller.scrollTop = element.offsetTop - READ_LINE_PX;
        }
        requestAnimationFrame(() => (this.restoring = false));
      },
      { injector: this.injector }
    );
  }
}

function loadPrefs(): ReaderPrefs {
  try {
    const stored = JSON.parse(localStorage.getItem(PREFS_KEY) ?? 'null') as Partial<ReaderPrefs> | null;
    if (!stored) {
      return DEFAULT_PREFS;
    }
    return {
      fontSize: typeof stored.fontSize === 'number' ? Math.min(MAX_FONT, Math.max(MIN_FONT, stored.fontSize)) : DEFAULT_PREFS.fontSize,
      font: stored.font === 'sans' ? 'sans' : 'serif',
      theme: (['auto', 'light', 'sepia', 'dark'] as const).find((t) => t === stored.theme) ?? 'auto',
      lineHeight: typeof stored.lineHeight === 'number' ? stored.lineHeight : DEFAULT_PREFS.lineHeight
    };
  } catch {
    return DEFAULT_PREFS;
  }
}
