import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormControl, ReactiveFormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatChipsModule } from '@angular/material/chips';
import { MatDialog } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { MatMenuModule } from '@angular/material/menu';
import { MatPaginatorIntl, MatPaginatorModule, PageEvent } from '@angular/material/paginator';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatTooltipModule } from '@angular/material/tooltip';
import { Router } from '@angular/router';
import { catchError, debounceTime, distinctUntilChanged, EMPTY, filter, interval, Observable, Subject, switchMap, tap } from 'rxjs';

import { ConfirmDialogComponent, ConfirmDialogData } from '../../components/confirm-dialog/confirm-dialog.component';
import { httpErrorKey } from '../../i18n/http-error';
import { I18nService } from '../../i18n/i18n.service';
import { MessageKey } from '../../i18n/messages.en';
import { HistoryPaginatorIntl } from '../../i18n/paginator-intl';
import { EMPTY_FILTER, ORIGINAL_SOURCE } from '../../models/fanfic.model';
import { JOB_TYPES, JobOutcome, JobRun, JobType } from '../../models/jobs.model';
import { FanficStore } from '../../services/fanfic-store.service';
import { JobsService } from '../../services/jobs.service';
import { RetryFailedService } from '../../services/retry-failed.service';

const POLL_INTERVAL_MS = 4000;

/** Quick views over outcomes; "problems" is what someone usually comes here for. */
type OutcomeView = 'all' | 'problems' | 'running' | 'succeeded' | 'cancelled';

const OUTCOMES: Record<OutcomeView, JobOutcome[]> = {
  all: [],
  problems: ['FAILED', 'PARTIAL', 'INTERRUPTED'],
  running: ['RUNNING'],
  succeeded: ['SUCCEEDED'],
  cancelled: ['CANCELLED']
};

const OUTCOME_ICONS: Record<JobOutcome, string> = {
  RUNNING: 'progress_activity',
  SUCCEEDED: 'check_circle',
  PARTIAL: 'warning',
  FAILED: 'error',
  CANCELLED: 'stop_circle',
  INTERRUPTED: 'power_off'
};

const TYPE_ICONS: Record<JobType, string> = {
  LOAD: 'download',
  UPDATE: 'downloading',
  RELOAD: 'restart_alt',
  CHECK: 'sync',
  CHECK_ALL: 'sync',
  REFRESH_INFO: 'info',
  TRANSLATE: 'translate',
  NARRATE: 'headphones',
  DELETE: 'delete',
  RETRY_FAILED: 'replay'
};

/** Jobs that one click can run again for the same story. Narration needs its voice, so it's retried from the card. */
const RETRYABLE: JobType[] = ['LOAD', 'UPDATE', 'RELOAD', 'CHECK', 'REFRESH_INFO', 'TRANSLATE'];

interface Row {
  run: JobRun;
  /** Set on the first run of each day, for a heading above it. */
  day: string | null;
}

/** What background jobs did: when, for which story, and how they ended. */
@Component({
  selector: 'app-history-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    DatePipe,
    ReactiveFormsModule,
    MatButtonModule,
    MatChipsModule,
    MatIconModule,
    MatMenuModule,
    MatPaginatorModule,
    MatProgressBarModule,
    MatTooltipModule
  ],
  providers: [{ provide: MatPaginatorIntl, useClass: HistoryPaginatorIntl }],
  templateUrl: './history-page.component.html',
  styleUrl: './history-page.component.scss'
})
export class HistoryPageComponent {
  private readonly api = inject(JobsService);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);
  private readonly router = inject(Router);
  private readonly retryFailed = inject(RetryFailedService);

  readonly i18n = inject(I18nService);
  readonly store = inject(FanficStore);

  readonly views: OutcomeView[] = ['all', 'problems', 'running', 'succeeded', 'cancelled'];
  readonly types = JOB_TYPES;
  readonly pageSizeOptions = [25, 50, 100];

  readonly view = signal<OutcomeView>('all');
  readonly typeFilter = signal<JobType[]>([]);
  readonly search = new FormControl('', { nonNullable: true });
  private readonly q = signal('');
  readonly pageIndex = signal(0);
  readonly pageSize = signal(25);

  readonly runs = signal<JobRun[]>([]);
  readonly totalElements = signal(0);
  readonly loading = signal(true);
  readonly failed = signal(false);
  /** Messages opened in full. */
  readonly expanded = signal<ReadonlySet<string>>(new Set());

  readonly filtering = computed(() => this.view() !== 'all' || this.typeFilter().length > 0 || this.q() !== '');
  readonly hasRunning = computed(() => this.runs().some((r) => r.outcome === 'RUNNING'));

  readonly rows = computed<Row[]>(() => {
    let previous: string | null = null;
    return this.runs().map((run) => {
      const day = new Date(run.startedAt).toDateString();
      const row = { run, day: day !== previous ? this.dayLabel(run.startedAt) : null };
      previous = day;
      return row;
    });
  });

  private readonly reload = new Subject<{ silent: boolean }>();

  constructor() {
    const destroyRef = inject(DestroyRef);

    this.reload
      .pipe(
        switchMap(({ silent }) => this.fetch(silent)),
        takeUntilDestroyed(destroyRef)
      )
      .subscribe();

    this.search.valueChanges
      .pipe(debounceTime(300), distinctUntilChanged(), takeUntilDestroyed(destroyRef))
      .subscribe((q) => {
        this.q.set(q.trim());
        this.firstPage();
      });

    // Running jobs finish on their own; keep their rows current.
    interval(POLL_INTERVAL_MS)
      .pipe(
        filter(() => this.hasRunning()),
        takeUntilDestroyed(destroyRef)
      )
      .subscribe(() => this.reload.next({ silent: true }));

    this.reload.next({ silent: false });
    this.store.refresh();
  }

  setView(view: OutcomeView): void {
    this.view.set(view);
    this.firstPage();
  }

  toggleType(type: JobType): void {
    this.typeFilter.update((types) => (types.includes(type) ? types.filter((t) => t !== type) : [...types, type]));
    this.firstPage();
  }

  clearFilters(): void {
    this.view.set('all');
    this.typeFilter.set([]);
    this.search.setValue('', { emitEvent: false });
    this.q.set('');
    this.firstPage();
  }

  onPage(event: PageEvent): void {
    this.pageIndex.set(event.pageIndex);
    this.pageSize.set(event.pageSize);
    this.reload.next({ silent: false });
  }

  refresh(): void {
    this.reload.next({ silent: false });
    this.store.refresh();
  }

  toggleMessage(id: string): void {
    this.expanded.update((ids) => {
      const next = new Set(ids);
      if (!next.delete(id)) {
        next.add(id);
      }
      return next;
    });
  }

  openRetryFailed(): void {
    this.retryFailed.open().subscribe({
      next: () => setTimeout(() => this.reload.next({ silent: true }), 500),
      error: () => undefined
    });
  }

  canRetry(run: JobRun): boolean {
    return (
      run.storyExists &&
      !!run.fanficId &&
      RETRYABLE.includes(run.type) &&
      (run.outcome === 'FAILED' || run.outcome === 'PARTIAL' || run.outcome === 'INTERRUPTED')
    );
  }

  /** Runs the same job again for the same story. */
  retry(run: JobRun): void {
    const id = run.fanficId;
    if (!id) {
      return;
    }
    let action: Observable<unknown>;
    switch (run.type) {
      case 'CHECK':
        action = this.store.checkForUpdates(id);
        break;
      case 'REFRESH_INFO':
        action = this.store.refreshInfo(id);
        break;
      case 'TRANSLATE':
        if (!run.target) {
          return;
        }
        action = this.store.translate(id, run.target);
        break;
      default:
        // A failed load, update or reload continues with the chapters it is missing.
        action = this.store.loadMissing(id);
    }
    action.subscribe({
      next: () => {
        this.notify(this.i18n.t('notify.retryQueued'));
        setTimeout(() => this.reload.next({ silent: true }), 500);
      },
      error: (err) => this.notify(this.i18n.t(httpErrorKey(err)))
    });
  }

  /** Opens the library narrowed down to this story. */
  showStory(run: JobRun): void {
    if (!run.fanficTitle) {
      return;
    }
    this.store.setFilter({ ...EMPTY_FILTER, sort: this.store.filter().sort, q: run.fanficTitle });
    this.router.navigateByUrl('/');
  }

  clearHistory(): void {
    this.dialog
      .open(ConfirmDialogComponent, {
        data: {
          title: this.i18n.t('history.clearTitle'),
          message: this.i18n.t('history.clearMessage'),
          confirmLabel: this.i18n.t('history.clear'),
          icon: 'delete_sweep',
          destructive: true
        } satisfies ConfirmDialogData,
        width: '440px',
        maxWidth: 'calc(100vw - 32px)'
      })
      .afterClosed()
      .pipe(
        filter((confirmed) => confirmed === true),
        switchMap(() => this.api.clearHistory())
      )
      .subscribe({
        next: () => {
          this.notify(this.i18n.t('notify.historyCleared'));
          this.firstPage();
        },
        error: (err) => this.notify(this.i18n.t(httpErrorKey(err)))
      });
  }

  // ---- labels ---------------------------------------------------------------

  outcomeIcon(outcome: JobOutcome): string {
    return OUTCOME_ICONS[outcome];
  }

  typeIcon(type: JobType): string {
    return TYPE_ICONS[type];
  }

  typeLabel(type: JobType): string {
    return this.i18n.t(`jobType.${type}` as MessageKey);
  }

  outcomeLabel(outcome: JobOutcome): string {
    return this.i18n.t(`jobOutcome.${outcome}` as MessageKey);
  }

  viewLabel(view: OutcomeView): string {
    return this.i18n.t(`history.view.${view}` as MessageKey);
  }

  /** "Translation · Ukrainian", "Narration · Original". */
  title(run: JobRun): string {
    const type = this.typeLabel(run.type);
    if (!run.target) {
      return type;
    }
    const target = run.target === ORIGINAL_SOURCE ? this.i18n.t('audio.original') : this.i18n.languageName(run.target);
    return `${type} · ${target}`;
  }

  /** What the job got done, in its own terms. */
  progress(run: JobRun): string | null {
    if (run.outcome === 'RUNNING') {
      return this.i18n.t('history.running');
    }
    switch (run.type) {
      case 'CHECK':
        if (run.outcome !== 'SUCCEEDED' || run.total == null) {
          return null;
        }
        return run.done != null && run.total > run.done
          ? this.i18n.t('history.newChapters', { count: run.total - run.done })
          : this.i18n.t('history.noNewChapters');
      case 'CHECK_ALL': {
        const parts = [this.i18n.t('history.storiesChecked', { count: run.total ?? 0 })];
        if (run.done) {
          parts.push(this.i18n.t('history.withNewChapters', { count: run.done }));
        }
        if (run.failed) {
          parts.push(this.i18n.t('history.failedCount', { count: run.failed }));
        }
        return parts.join(' · ');
      }
      case 'RETRY_FAILED': {
        const parts = [this.i18n.t('history.retriedJobs', { count: run.done ?? 0 })];
        if (run.failed) {
          parts.push(this.i18n.t('history.skippedCount', { count: run.failed }));
        }
        return parts.join(' · ');
      }
      default:
        // Nothing to count when the job found no chapters at all.
        return run.total
          ? this.i18n.t('history.chaptersOf', { done: run.done ?? 0, count: run.total })
          : null;
    }
  }

  duration(run: JobRun): string | null {
    const ms = run.durationMs;
    if (ms == null || run.type === 'DELETE' || run.type === 'RETRY_FAILED') {
      return null;
    }
    const seconds = Math.round(ms / 1000);
    if (seconds < 1) {
      return this.i18n.t('history.underSecond');
    }
    if (seconds < 60) {
      return this.i18n.t('history.seconds', { count: seconds });
    }
    const minutes = Math.round(seconds / 60);
    if (minutes < 60) {
      return this.i18n.t('time.minutes', { count: minutes });
    }
    return this.i18n.t('time.hoursMinutes', { h: Math.floor(minutes / 60), m: minutes % 60 });
  }

  private dayLabel(iso: string): string {
    const date = new Date(iso);
    const today = new Date();
    const yesterday = new Date();
    yesterday.setDate(today.getDate() - 1);
    if (date.toDateString() === today.toDateString()) {
      return this.i18n.t('history.today');
    }
    if (date.toDateString() === yesterday.toDateString()) {
      return this.i18n.t('history.yesterday');
    }
    return date.toLocaleDateString(this.i18n.locale(), { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' });
  }

  private firstPage(): void {
    this.pageIndex.set(0);
    this.reload.next({ silent: false });
  }

  private fetch(silent: boolean): Observable<unknown> {
    if (!silent) {
      this.loading.set(true);
    }
    return this.api
      .history({
        type: this.typeFilter(),
        outcome: OUTCOMES[this.view()],
        q: this.q(),
        page: this.pageIndex(),
        size: this.pageSize()
      })
      .pipe(
        tap((page) => {
          this.runs.set(page.content);
          this.totalElements.set(page.totalElements);
          this.failed.set(false);
          this.loading.set(false);
        }),
        catchError(() => {
          if (!silent) {
            this.failed.set(true);
          }
          this.loading.set(false);
          return EMPTY;
        })
      );
  }

  private notify(message: string): void {
    this.snackBar.open(message, this.i18n.t('notify.dismiss'));
  }
}
