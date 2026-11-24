import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MAT_DIALOG_DATA, MatDialogModule, MatDialogRef } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatListModule, MatSelectionListChange } from '@angular/material/list';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { catchError, map, Observable, of } from 'rxjs';

import { I18nService } from '../../i18n/i18n.service';
import { Fanfic, isTranslationRunning, Translation } from '../../models/fanfic.model';

export interface TranslateDialogData {
  fanfic: Fanfic;
  languages$: Observable<string[]>;
}

interface LanguageOption {
  code: string;
  name: string;
  nativeName: string;
  existing: Translation | undefined;
}

/** Closes with the chosen language code. */
@Component({
  selector: 'app-translate-dialog',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    MatButtonModule,
    MatDialogModule,
    MatFormFieldModule,
    MatIconModule,
    MatInputModule,
    MatListModule,
    MatProgressSpinnerModule
  ],
  templateUrl: './translate-dialog.component.html',
  styleUrl: './translate-dialog.component.scss'
})
export class TranslateDialogComponent {
  private readonly dialogRef = inject<MatDialogRef<TranslateDialogComponent, string>>(MatDialogRef);
  readonly data = inject<TranslateDialogData>(MAT_DIALOG_DATA);
  readonly i18n = inject(I18nService);

  private readonly codes = toSignal(
    this.data.languages$.pipe(
      map((codes) => ({ codes, failed: false })),
      catchError(() => of({ codes: [] as string[], failed: true }))
    )
  );

  readonly loading = computed(() => this.codes() === undefined);
  readonly failed = computed(() => this.codes()?.failed ?? false);
  readonly query = signal('');
  readonly selected = signal<string | null>(null);

  readonly options = computed<LanguageOption[]>(() => {
    const translations = this.data.fanfic.translations;
    return (this.codes()?.codes ?? [])
      .map((code) => ({
        code,
        name: this.i18n.languageName(code),
        nativeName: this.i18n.nativeLanguageName(code),
        existing: translations.find((t) => t.language === code)
      }))
      .sort((a, b) => a.name.localeCompare(b.name, this.i18n.language()));
  });

  readonly filtered = computed(() => {
    const query = this.query().trim().toLocaleLowerCase();
    if (!query) {
      return this.options();
    }
    return this.options().filter((o) =>
      [o.code, o.name, o.nativeName].some((text) => text.toLocaleLowerCase().includes(query))
    );
  });

  readonly selectedOption = computed(() => this.options().find((o) => o.code === this.selected()));

  readonly submitLabel = computed(() =>
    this.i18n.t(this.selectedOption()?.existing ? 'translate.update' : 'translate.submit')
  );

  onQuery(event: Event): void {
    this.query.set((event.target as HTMLInputElement).value);
  }

  onSelectionChange(event: MatSelectionListChange): void {
    this.selected.set(event.options.find((o) => o.selected)?.value ?? null);
  }

  isBusy(option: LanguageOption): boolean {
    return !!option.existing && isTranslationRunning(option.existing);
  }

  submit(): void {
    const code = this.selected();
    if (code) {
      this.dialogRef.close(code);
    }
  }
}
