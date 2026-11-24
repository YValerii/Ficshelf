import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MatChipsModule } from '@angular/material/chips';
import { MatDialogModule, MatDialogRef } from '@angular/material/dialog';
import { MatDividerModule } from '@angular/material/divider';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatSlideToggleModule } from '@angular/material/slide-toggle';
import { catchError, forkJoin, map, of } from 'rxjs';

import { httpErrorKey } from '../../i18n/http-error';
import { I18nService } from '../../i18n/i18n.service';
import { AppliedDefaults, LibrarySettings } from '../../models/fanfic.model';
import { FanficService } from '../../services/fanfic.service';
import { FanficStore } from '../../services/fanfic-store.service';

/** Closes with what "Apply to my library" started, if it was used. */
export type SettingsDialogResult = AppliedDefaults | undefined;

/** The library's defaults: what every newly added story is translated into, and whether it is narrated. */
@Component({
  selector: 'app-settings-dialog',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    MatButtonModule,
    MatChipsModule,
    MatDialogModule,
    MatDividerModule,
    MatIconModule,
    MatProgressSpinnerModule,
    MatSlideToggleModule
  ],
  templateUrl: './settings-dialog.component.html',
  styleUrl: './settings-dialog.component.scss'
})
export class SettingsDialogComponent {
  private readonly dialogRef = inject<MatDialogRef<SettingsDialogComponent, SettingsDialogResult>>(MatDialogRef);
  private readonly api = inject(FanficService);
  private readonly store = inject(FanficStore);
  readonly i18n = inject(I18nService);

  private readonly loaded = toSignal(
    forkJoin({
      settings: this.api.settings(),
      // The translator may be down; the saved choices can still be edited.
      languages: this.store.translationLanguages$.pipe(catchError(() => of<string[]>([])))
    }).pipe(
      map((value) => ({ ...value, failed: false })),
      catchError(() => of({ settings: null, languages: [] as string[], failed: true }))
    )
  );

  readonly loading = computed(() => this.loaded() === undefined);
  readonly failed = computed(() => this.loaded()?.failed ?? false);
  readonly saving = signal(false);
  readonly applying = signal(false);
  readonly error = signal<string | null>(null);

  /** null until loaded; then the user's edits. */
  private readonly edited = signal<LibrarySettings | null>(null);
  readonly settings = computed(() => this.edited() ?? this.loaded()?.settings ?? null);

  /** Installed languages, plus chosen ones that aren't installed (shown, so they can be removed). */
  readonly languages = computed(() => {
    const installed = this.loaded()?.languages ?? [];
    const chosen = this.settings()?.translateLanguages ?? [];
    return [...new Set([...installed, ...chosen])]
      .map((code) => ({ code, name: this.i18n.languageName(code), installed: installed.includes(code) }))
      .sort((a, b) => a.name.localeCompare(b.name, this.i18n.language()));
  });

  readonly changed = computed(() => {
    const edited = this.edited();
    const saved = this.loaded()?.settings;
    return !!edited && !!saved && JSON.stringify(edited) !== JSON.stringify(saved);
  });

  readonly summary = computed(() => {
    const settings = this.settings();
    if (!settings) {
      return '';
    }
    const languages = settings.translateLanguages.map((code) => this.i18n.languageName(code)).join(', ');
    if (!languages && !settings.narrate) {
      return this.i18n.t('settings.summaryNothing');
    }
    if (!languages) {
      return this.i18n.t('settings.summaryNarrateOnly');
    }
    return this.i18n.t(settings.narrate ? 'settings.summaryBoth' : 'settings.summaryTranslateOnly', { languages });
  });

  setLanguages(languages: string[] | null): void {
    const settings = this.settings();
    if (settings) {
      // In the order shown, so "changed" compares like with like.
      const chosen = new Set(languages ?? []);
      const ordered = this.languages().map((l) => l.code).filter((code) => chosen.has(code));
      this.edited.set({ ...settings, translateLanguages: ordered });
    }
  }

  setNarrate(narrate: boolean): void {
    const settings = this.settings();
    if (settings) {
      this.edited.set({ ...settings, narrate });
    }
  }

  save(): void {
    const settings = this.settings();
    if (!settings) {
      return;
    }
    if (!this.changed()) {
      this.dialogRef.close();
      return;
    }
    this.saving.set(true);
    this.error.set(null);
    this.api.saveSettings(settings).subscribe({
      next: () => this.dialogRef.close(),
      error: (err) => {
        this.saving.set(false);
        this.error.set(this.i18n.t(httpErrorKey(err, { 400: 'settings.invalid' })));
      }
    });
  }

  /** Saves any changes first, so the library gets what is on screen. */
  applyToLibrary(): void {
    const settings = this.settings();
    if (!settings) {
      return;
    }
    this.applying.set(true);
    this.error.set(null);
    const saved = this.changed() ? this.api.saveSettings(settings) : of(settings);
    saved.subscribe({
      next: () =>
        this.api.applyDefaultsToLibrary().subscribe({
          next: (applied) => {
            this.store.refresh();
            this.dialogRef.close(applied);
          },
          error: (err) => {
            this.applying.set(false);
            this.error.set(this.i18n.t(httpErrorKey(err)));
          }
        }),
      error: (err) => {
        this.applying.set(false);
        this.error.set(this.i18n.t(httpErrorKey(err, { 400: 'settings.invalid' })));
      }
    });
  }
}
