import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatCheckboxModule } from '@angular/material/checkbox';
import { MAT_DIALOG_DATA, MatDialogModule } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { MatSlideToggleModule } from '@angular/material/slide-toggle';

import { I18nService } from '../../i18n/i18n.service';
import { MessageKey } from '../../i18n/messages.en';
import { FailedCounts, FailedSummary, RetryRequest } from '../../models/jobs.model';

export interface RetryDialogData {
  summary: FailedSummary;
}

type Kind = 'stories' | 'translations' | 'audiobooks';

interface KindRow {
  kind: Kind;
  icon: string;
  label: MessageKey;
  counts: FailedCounts;
}

/** Picks which failed jobs to retry; closes with the request, or nothing when cancelled. */
@Component({
  selector: 'app-retry-dialog',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [MatButtonModule, MatCheckboxModule, MatDialogModule, MatIconModule, MatSlideToggleModule],
  template: `
    <h2 mat-dialog-title>
      <mat-icon aria-hidden="true">replay</mat-icon>
      {{ i18n.t('retry.title') }}
    </h2>

    <mat-dialog-content>
      <p class="intro">{{ i18n.t('retry.intro') }}</p>

      <ul class="kinds">
        @for (row of rows; track row.kind) {
          @let n = countOf(row.counts);
          <li>
            <mat-checkbox [checked]="selected()[row.kind] && n > 0" [disabled]="n === 0"
                          (change)="toggle(row.kind, $event.checked)">
              <span class="kind">
                <mat-icon aria-hidden="true">{{ row.icon }}</mat-icon>
                <span class="kind__label">{{ i18n.t(row.label) }}</span>
                <span class="kind__count">{{ i18n.t('retry.count', { count: n }) }}</span>
              </span>
            </mat-checkbox>
            @if (includePartial() && row.counts.partial > 0) {
              <p class="kind__detail">
                {{ i18n.t('retry.breakdown', { failed: row.counts.failed, partial: row.counts.partial }) }}
              </p>
            }
          </li>
        }
      </ul>

      <mat-slide-toggle [checked]="includePartial()" (change)="includePartial.set($event.checked)">
        {{ i18n.t('retry.includePartial') }}
      </mat-slide-toggle>
      <p class="hint">{{ i18n.t('retry.includePartialHint') }}</p>
    </mat-dialog-content>

    <mat-dialog-actions align="end">
      <button matButton type="button" mat-dialog-close>{{ i18n.t('dialog.cancel') }}</button>
      <button matButton="filled" type="button" [disabled]="total() === 0" [mat-dialog-close]="request()">
        <mat-icon aria-hidden="true">replay</mat-icon>
        {{ i18n.t('retry.confirm', { count: total() }) }}
      </button>
    </mat-dialog-actions>
  `,
  styles: `
    h2 {
      display: flex;
      align-items: center;
      gap: 8px;
    }

    .intro,
    .hint,
    .kind__detail {
      color: var(--mat-sys-on-surface-variant);
    }

    .intro {
      margin-top: 0;
    }

    .kinds {
      margin: 0 0 16px;
      padding: 0;
      list-style: none;
    }

    .kind {
      display: inline-flex;
      align-items: center;
      gap: 8px;
    }

    .kind__count {
      color: var(--mat-sys-on-surface-variant);
      font-variant-numeric: tabular-nums;
    }

    .kind__detail {
      margin: -6px 0 4px 48px;
      font: var(--mat-sys-body-small);
    }

    .hint {
      margin: 4px 0 0;
      font: var(--mat-sys-body-small);
    }
  `
})
export class RetryDialogComponent {
  readonly i18n = inject(I18nService);
  private readonly data = inject<RetryDialogData>(MAT_DIALOG_DATA);

  readonly rows: KindRow[] = [
    { kind: 'stories', icon: 'menu_book', label: 'retry.stories', counts: this.data.summary.stories },
    { kind: 'translations', icon: 'translate', label: 'retry.translations', counts: this.data.summary.translations },
    { kind: 'audiobooks', icon: 'headphones', label: 'retry.audiobooks', counts: this.data.summary.audiobooks }
  ];

  readonly includePartial = signal(true);
  readonly selected = signal<Record<Kind, boolean>>({ stories: true, translations: true, audiobooks: true });

  readonly total = computed(() =>
    this.rows.filter((r) => this.selected()[r.kind]).reduce((sum, r) => sum + this.countOf(r.counts), 0)
  );

  readonly request = computed<RetryRequest>(() => ({
    ...this.selected(),
    includePartial: this.includePartial()
  }));

  countOf(counts: FailedCounts): number {
    return counts.failed + (this.includePartial() ? counts.partial : 0);
  }

  toggle(kind: Kind, checked: boolean): void {
    this.selected.update((s) => ({ ...s, [kind]: checked }));
  }
}
