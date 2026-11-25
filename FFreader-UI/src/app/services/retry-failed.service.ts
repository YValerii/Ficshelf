import { inject, Injectable } from '@angular/core';
import { MatDialog } from '@angular/material/dialog';
import { MatSnackBar } from '@angular/material/snack-bar';
import { EMPTY, filter, Observable, switchMap, tap } from 'rxjs';

import { RetryDialogComponent, RetryDialogData } from '../components/retry-dialog/retry-dialog.component';
import { httpErrorKey } from '../i18n/http-error';
import { I18nService } from '../i18n/i18n.service';
import { Retried, RetryRequest } from '../models/jobs.model';
import { FanficStore } from './fanfic-store.service';

/** "Retry failed": asks what to retry, retries it and says how it went. Used by the library and the history. */
@Injectable({ providedIn: 'root' })
export class RetryFailedService {
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);
  private readonly i18n = inject(I18nService);
  private readonly store = inject(FanficStore);

  /** Emits once the retry was sent; completes without emitting when cancelled or failed. */
  open(): Observable<Retried> {
    const summary = this.store.failedSummary();
    if (!summary) {
      return EMPTY;
    }
    return this.dialog
      .open<RetryDialogComponent, RetryDialogData, RetryRequest>(RetryDialogComponent, {
        data: { summary },
        width: '480px',
        maxWidth: 'calc(100vw - 32px)',
        autoFocus: 'dialog'
      })
      .afterClosed()
      .pipe(
        filter((request): request is RetryRequest => !!request),
        switchMap((request) => this.store.retryFailed(request)),
        tap({
          next: (r) => {
            const queued = r.stories + r.translations + r.audiobooks;
            this.notify(
              r.skipped > 0
                ? this.i18n.t('notify.retriedSkipped', { count: queued, skipped: r.skipped })
                : this.i18n.t('notify.retried', { count: queued })
            );
          },
          error: (err) => this.notify(this.i18n.t(httpErrorKey(err)))
        })
      );
  }

  private notify(message: string): void {
    this.snackBar.open(message, this.i18n.t('notify.dismiss'));
  }
}
