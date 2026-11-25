import { ChangeDetectionStrategy, Component, computed, inject, signal, viewChild } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import {
  AbstractControl,
  FormControl,
  FormGroup,
  FormGroupDirective,
  ReactiveFormsModule,
  ValidationErrors
} from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatTooltipModule } from '@angular/material/tooltip';
import { finalize } from 'rxjs';

import { httpErrorKey } from '../../i18n/http-error';
import { I18nService } from '../../i18n/i18n.service';
import { MessageKey } from '../../i18n/messages.en';
import { FanficStore } from '../../services/fanfic-store.service';

// Matches CreateFanficRequest in the API.
const STORY_URL = /^https?:\/\/(www\.)?fanfiction\.net\/s\/\d+(\/.*)?$/;

function storyUrl(control: AbstractControl<string>): ValidationErrors | null {
  const url = control.value.trim();
  return url && !STORY_URL.test(url) ? { storyUrl: true } : null;
}

@Component({
  selector: 'app-add-fanfic-form',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    ReactiveFormsModule,
    MatButtonModule,
    MatIconModule,
    MatProgressSpinnerModule,
    MatTooltipModule
  ],
  templateUrl: './add-fanfic-form.component.html',
  styleUrl: './add-fanfic-form.component.scss'
})
export class AddFanficFormComponent {
  private readonly store = inject(FanficStore);
  private readonly snackBar = inject(MatSnackBar);
  private readonly formDirective = viewChild.required(FormGroupDirective);
  readonly i18n = inject(I18nService);

  readonly url = new FormControl('', { nonNullable: true, validators: storyUrl });
  readonly form = new FormGroup({ url: this.url });

  readonly submitting = signal(false);
  readonly serverError = signal<MessageKey | null>(null);
  readonly urlValue = toSignal(this.url.valueChanges, { initialValue: '' });
  private readonly touchedInvalid = signal(false);

  /** Why the link can't be added, shown as a tooltip and read out; there is no room for it below the field. */
  readonly errorText = computed(() => {
    const server = this.serverError();
    if (server) {
      return this.i18n.t(server);
    }
    this.urlValue();
    return this.touchedInvalid() && this.url.hasError('storyUrl') ? this.i18n.t('form.invalid') : null;
  });

  constructor() {
    this.url.valueChanges.subscribe(() => {
      this.serverError.set(null);
      this.touchedInvalid.set(false);
    });
  }

  submit(): void {
    const url = this.url.value.trim();
    if (!url || this.url.hasError('storyUrl') || this.submitting()) {
      this.url.markAsTouched();
      if (url && this.url.hasError('storyUrl')) {
        this.touchedInvalid.set(true);
        this.snackBar.open(this.i18n.t('form.invalid'), this.i18n.t('notify.dismiss'), { duration: 5000 });
      }
      return;
    }
    this.submitting.set(true);
    this.serverError.set(null);
    this.store
      .add(url)
      .pipe(finalize(() => this.submitting.set(false)))
      .subscribe({
        next: () => {
          this.touchedInvalid.set(false);
          this.formDirective().resetForm({ url: '' });
          this.snackBar.open(this.i18n.t('form.added'), this.i18n.t('notify.dismiss'), { duration: 3000 });
        },
        error: (err) => {
          const key = httpErrorKey(err, { 400: 'error.invalidLink' });
          this.serverError.set(key);
          this.url.setErrors({ server: true });
          this.snackBar.open(this.i18n.t(key), this.i18n.t('notify.dismiss'), { duration: 5000 });
        }
      });
  }
}
