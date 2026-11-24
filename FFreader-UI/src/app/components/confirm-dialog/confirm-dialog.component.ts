import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MAT_DIALOG_DATA, MatDialogModule } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';

import { I18nService } from '../../i18n/i18n.service';

export interface ConfirmDialogData {
  title: string;
  message: string;
  confirmLabel: string;
  /** Shown above the title, as Material 3 dialogs do for a hero icon. */
  icon?: string;
  /** Colours the confirm button as an error, for actions that delete data. */
  destructive?: boolean;
}

/** Closes with true when confirmed. Focus starts on Cancel, the safe choice. */
@Component({
  selector: 'app-confirm-dialog',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [MatButtonModule, MatDialogModule, MatIconModule],
  template: `
    @if (data.icon) {
      <mat-icon class="hero-icon" [class.hero-icon--danger]="data.destructive" aria-hidden="true">{{ data.icon }}</mat-icon>
    }
    <h2 mat-dialog-title [class.centered]="data.icon">{{ data.title }}</h2>
    <mat-dialog-content>{{ data.message }}</mat-dialog-content>
    <mat-dialog-actions align="end">
      <button matButton type="button" mat-dialog-close cdkFocusInitial>{{ i18n.t('dialog.cancel') }}</button>
      <button matButton="filled" type="button" [class.danger]="data.destructive" [mat-dialog-close]="true">
        {{ data.confirmLabel }}
      </button>
    </mat-dialog-actions>
  `,
  styles: `
    .hero-icon {
      display: block;
      margin: 24px auto 0;
      color: var(--mat-sys-secondary);
    }

    .hero-icon--danger {
      color: var(--mat-sys-error);
    }

    .centered {
      text-align: center;
    }

    .danger {
      --mat-button-filled-container-color: var(--mat-sys-error);
      --mat-button-filled-label-text-color: var(--mat-sys-on-error);
    }
  `
})
export class ConfirmDialogComponent {
  readonly data = inject<ConfirmDialogData>(MAT_DIALOG_DATA);
  readonly i18n = inject(I18nService);
}
