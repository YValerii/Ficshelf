import { ChangeDetectionStrategy, Component, computed, inject } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { MatMenuModule } from '@angular/material/menu';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatTooltipModule } from '@angular/material/tooltip';
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';

import { AddFanficFormComponent } from './components/add-fanfic-form/add-fanfic-form.component';
import { AudioPlayerComponent } from './components/audio-player/audio-player.component';
import { QueueIndicatorComponent } from './components/queue-indicator/queue-indicator.component';
import { ReaderComponent } from './components/reader/reader.component';
import { SettingsDialogComponent, SettingsDialogResult } from './components/settings-dialog/settings-dialog.component';
import { I18nService, UI_LANGUAGES, UiLanguage } from './i18n/i18n.service';
import { AudioPlayerService } from './services/audio-player.service';
import { ThemeService } from './services/theme.service';

@Component({
  selector: 'app-root',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    MatButtonModule,
    MatIconModule,
    MatMenuModule,
    MatTooltipModule,
    RouterLink,
    RouterLinkActive,
    RouterOutlet,
    AddFanficFormComponent,
    AudioPlayerComponent,
    QueueIndicatorComponent,
    ReaderComponent
  ],
  templateUrl: './app.component.html',
  styleUrl: './app.component.scss'
})
export class AppComponent {
  private readonly snackBar = inject(MatSnackBar);
  private readonly dialog = inject(MatDialog);
  private readonly themeService = inject(ThemeService);

  readonly i18n = inject(I18nService);
  readonly player = inject(AudioPlayerService);
  readonly uiLanguages = UI_LANGUAGES;

  readonly nextThemeLabel = computed(() =>
    this.i18n.t(this.themeService.theme() === 'dark' ? 'app.themeToLight' : 'app.themeToDark')
  );
  readonly themeIcon = computed(() => (this.themeService.theme() === 'dark' ? 'light_mode' : 'dark_mode'));

  toggleTheme(): void {
    this.themeService.toggle();
  }

  setLanguage(language: UiLanguage): void {
    this.i18n.setLanguage(language);
  }

  openSettings(): void {
    this.dialog
      .open<SettingsDialogComponent, void, SettingsDialogResult>(SettingsDialogComponent, {
        width: '560px',
        maxWidth: 'calc(100vw - 32px)',
        autoFocus: 'dialog'
      })
      .afterClosed()
      .subscribe((applied) => {
        if (applied) {
          this.notify(
            applied.translations + applied.audiobooks === 0
              ? this.i18n.t('notify.defaultsNothingToDo')
              : this.i18n.t('notify.defaultsApplied', {
                  translations: applied.translations,
                  audiobooks: applied.audiobooks
                })
          );
        }
      });
  }

  private notify(message: string): void {
    this.snackBar.open(message, this.i18n.t('notify.dismiss'));
  }
}
