import { ChangeDetectionStrategy, Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatTooltipModule } from '@angular/material/tooltip';
import { RouterLink } from '@angular/router';
import { EMPTY, catchError, filter, switchMap, timer } from 'rxjs';

import { I18nService } from '../../i18n/i18n.service';
import { QueueStatus } from '../../models/jobs.model';
import { JobsService } from '../../services/jobs.service';

const POLL_INTERVAL_MS = 5000;

/**
 * How many background jobs are queued or running, in the app bar. The tooltip splits them by
 * stage; clicking opens the Activity page.
 */
@Component({
  selector: 'app-queue-indicator',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [MatButtonModule, MatIconModule, MatTooltipModule, RouterLink],
  template: `
    <a matButton routerLink="/history" class="queue" [class.queue--busy]="total() > 0"
       [matTooltip]="tooltip()" [attr.aria-label]="label()">
      <mat-icon aria-hidden="true">{{ total() > 0 ? 'pending_actions' : 'task_alt' }}</mat-icon>
      <span class="queue__count" aria-hidden="true">{{ total() }}</span>
    </a>
  `,
  styles: `
    .queue {
      min-width: 0;
      padding-inline: 12px;
      color: var(--mat-sys-on-surface-variant);
    }

    .queue--busy {
      background: var(--mat-sys-secondary-container);
      color: var(--mat-sys-on-secondary-container);
    }

    .queue__count {
      font-variant-numeric: tabular-nums;
    }
  `
})
export class QueueIndicatorComponent {
  private readonly jobs = inject(JobsService);
  private readonly i18n = inject(I18nService);

  private readonly status = signal<QueueStatus | null>(null);

  readonly total = computed(() => this.status()?.total ?? 0);

  readonly label = computed(() => {
    const total = this.total();
    return total > 0 ? this.i18n.t('queue.label', { count: total }) : this.i18n.t('queue.empty');
  });

  readonly tooltip = computed(() => {
    const status = this.status();
    if (!status || status.total === 0) {
      return this.i18n.t('queue.empty');
    }
    return `${this.label()}. ${this.i18n.t('queue.breakdown', {
      metadata: status.metadata,
      content: status.content,
      translation: status.translation,
      audio: status.audio
    })}`;
  });

  constructor() {
    timer(0, POLL_INTERVAL_MS)
      .pipe(
        // A tab in the background doesn't need to know.
        filter(() => !document.hidden),
        switchMap(() => this.jobs.queue().pipe(catchError(() => EMPTY))),
        takeUntilDestroyed(inject(DestroyRef))
      )
      .subscribe((status) => this.status.set(status));
  }
}
