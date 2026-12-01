import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { MatDialog } from '@angular/material/dialog';
import { PageEvent } from '@angular/material/paginator';
import { MatSnackBar } from '@angular/material/snack-bar';
import { filter, Observable } from 'rxjs';

import { AudioDialogComponent, AudioDialogData, AudioDialogResult } from '../../components/audio-dialog/audio-dialog.component';
import { ConfirmDialogComponent, ConfirmDialogData } from '../../components/confirm-dialog/confirm-dialog.component';
import { FanficAction } from '../../components/fanfic-card/fanfic-card.component';
import { FanficListComponent } from '../../components/fanfic-list/fanfic-list.component';
import { TranslateDialogComponent, TranslateDialogData } from '../../components/translate-dialog/translate-dialog.component';
import { httpErrorKey } from '../../i18n/http-error';
import { I18nService } from '../../i18n/i18n.service';
import { MessageKey } from '../../i18n/messages.en';
import { Fanfic, ORIGINAL_SOURCE } from '../../models/fanfic.model';
import { AudioPlayerService } from '../../services/audio-player.service';
import { FanficStore } from '../../services/fanfic-store.service';
import { RetryFailedService } from '../../services/retry-failed.service';

const DIALOG_WIDTH = { width: '440px', maxWidth: 'calc(100vw - 32px)' };

/** The library: the story list, and everything its cards can do. */
@Component({
  selector: 'app-library-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FanficListComponent],
  template: `
    <h1 class="visually-hidden">{{ i18n.t('hero.title') }}</h1>

    <app-fanfic-list
      [fanfics]="store.fanfics()"
      [totalElements]="store.totalElements()"
      [pageIndex]="store.pageIndex()"
      [pageSize]="store.pageSize()"
      [loading]="store.loading()"
      [failed]="store.failed()"
      [filtering]="store.filtering()"
      [retryableCount]="store.retryableCount()"
      [counts]="store.facets()?.counts ?? null"
      [activeState]="store.filter().state"
      [favoritesOnly]="store.filter().favorite"
      [hideQueued]="store.filter().hideQueued"
      (hideQueuedChange)="store.setHideQueued($event)"
      (stateToggle)="store.toggleState($event)"
      (favoritesToggle)="store.toggleFavoritesOnly()"
      (clearFilters)="store.clearFilters()"
      (pageChange)="onPageChange($event)"
      (retry)="store.refresh()"
      (checkAll)="onCheckAll()"
      (retryFailed)="onRetryFailed()"
      (action)="onAction($event)" />
  `
})
export class LibraryPageComponent {
  private readonly snackBar = inject(MatSnackBar);
  private readonly dialog = inject(MatDialog);

  readonly i18n = inject(I18nService);
  readonly store = inject(FanficStore);
  readonly player = inject(AudioPlayerService);
  private readonly retryFailed = inject(RetryFailedService);

  onRetryFailed(): void {
    this.retryFailed.open().subscribe({ error: () => undefined });
  }

  onPageChange(event: PageEvent): void {
    this.store.setPage(event.pageIndex, event.pageSize);
  }

  onCheckAll(): void {
    this.run(this.store.checkAllForUpdates(), 'notify.checkAllQueued');
  }

  onAction({ type, fanfic, language, source, rating }: FanficAction): void {
    switch (type) {
      case 'favorite':
        this.store.setFavorite(fanfic, !fanfic.favorite).subscribe({
          error: (err) => this.notify(this.i18n.t(httpErrorKey(err)))
        });
        break;
      case 'rate':
        this.store.setMyRating(fanfic, rating ?? 0).subscribe({
          error: (err) => this.notify(this.i18n.t(httpErrorKey(err)))
        });
        break;
      case 'loadMissing':
        this.run(this.store.loadMissing(fanfic.id), 'notify.updateQueued');
        break;
      case 'checkUpdates':
        this.run(this.store.checkForUpdates(fanfic.id), 'notify.checkQueued');
        break;
      case 'refreshInfo':
        this.run(this.store.refreshInfo(fanfic.id), 'notify.infoRefreshQueued');
        break;
      case 'cancelTranslation':
        if (language) {
          this.run(this.store.cancelTranslation(fanfic.id, language), 'notify.translationCancelled');
        }
        break;
      case 'cancelAudio':
        if (source) {
          this.run(this.store.cancelAudiobook(fanfic.id, source), 'notify.audioCancelled');
        }
        break;
      case 'reload':
        this.confirm({
          title: this.i18n.t('reload.title'),
          message: this.i18n.t('reload.message', { title: this.titleOf(fanfic) }),
          confirmLabel: this.i18n.t('reload.confirm'),
          icon: 'restart_alt'
        }).subscribe(() => this.run(this.store.reloadStory(fanfic.id), 'notify.reloadQueued'));
        break;
      case 'delete':
        this.confirm({
          title: this.i18n.t('delete.title'),
          message: this.i18n.t('delete.message', { title: this.titleOf(fanfic) }),
          confirmLabel: this.i18n.t('delete.confirm'),
          icon: 'delete',
          destructive: true
        }).subscribe(() => this.run(this.store.remove(fanfic.id), 'notify.deleted'));
        break;
      case 'translate':
        this.openTranslateDialog(fanfic);
        break;
      case 'translateLanguage':
        if (language) {
          this.startTranslation(fanfic, language);
        }
        break;
      case 'deleteTranslation':
        if (language) {
          this.confirm({
            title: this.i18n.t('deleteTranslation.title'),
            message: this.i18n.t('deleteTranslation.message', {
              title: this.titleOf(fanfic),
              language: this.i18n.languageName(language)
            }),
            confirmLabel: this.i18n.t('deleteTranslation.confirm'),
            icon: 'translate',
            destructive: true
          }).subscribe(() =>
            this.run(this.store.deleteTranslation(fanfic.id, language), 'notify.translationDeleted')
          );
        }
        break;
      case 'audio':
        this.openAudioDialog(fanfic, source);
        break;
      case 'regenerateAudio': {
        const audiobook = fanfic.audiobooks.find((a) => a.source === source);
        if (audiobook) {
          this.startAudio(fanfic, { source: audiobook.source, voice: audiobook.voice, speaker: audiobook.speaker });
        }
        break;
      }
      case 'deleteAudio':
        if (source) {
          this.confirm({
            title: this.i18n.t('deleteAudio.title'),
            message: this.i18n.t('deleteAudio.message', {
              title: this.titleOf(fanfic),
              edition: this.editionName(source)
            }),
            confirmLabel: this.i18n.t('deleteAudio.confirm'),
            icon: 'headphones',
            destructive: true
          }).subscribe(() => {
            if (this.player.isCurrent(fanfic.id, source)) {
              this.player.close();
            }
            this.run(this.store.deleteAudiobook(fanfic.id, source), 'notify.audioDeleted');
          });
        }
        break;
    }
  }

  private openAudioDialog(fanfic: Fanfic, source?: string): void {
    const data: AudioDialogData = { fanfic, voices$: this.store.voices$, source };
    this.dialog
      .open<AudioDialogComponent, AudioDialogData, AudioDialogResult>(AudioDialogComponent, {
        data,
        width: '520px',
        maxWidth: 'calc(100vw - 32px)',
        autoFocus: 'first-tabbable'
      })
      .afterClosed()
      .pipe(filter((result): result is AudioDialogResult => !!result))
      .subscribe((result) => {
        // A new voice rewrites the files the player is reading.
        const existing = fanfic.audiobooks.find((a) => a.source === result.source);
        if (existing && existing.voice !== result.voice && this.player.isCurrent(fanfic.id, result.source)) {
          this.player.close();
        }
        this.startAudio(fanfic, result);
      });
  }

  private startAudio(fanfic: Fanfic, { source, voice, speaker }: AudioDialogResult): void {
    this.store.createAudiobook(fanfic.id, source, voice, speaker).subscribe({
      next: () => this.notify(this.i18n.t('notify.audioQueued', { edition: this.editionName(source) })),
      error: (err) =>
        this.notify(
          this.i18n.t(
            httpErrorKey(err, { 400: 'error.audioInvalid', 409: 'error.audioBusy', 503: 'error.speechUnavailable' })
          )
        )
    });
  }

  private editionName(source: string): string {
    return source === ORIGINAL_SOURCE ? this.i18n.t('audio.original') : this.i18n.languageName(source);
  }

  private openTranslateDialog(fanfic: Fanfic): void {
    const data: TranslateDialogData = { fanfic, languages$: this.store.translationLanguages$ };
    this.dialog
      .open<TranslateDialogComponent, TranslateDialogData, string>(TranslateDialogComponent, {
        data,
        width: '520px',
        maxWidth: 'calc(100vw - 32px)',
        autoFocus: 'first-tabbable'
      })
      .afterClosed()
      .pipe(filter((language): language is string => !!language))
      .subscribe((language) => this.startTranslation(fanfic, language));
  }

  private startTranslation(fanfic: Fanfic, language: string): void {
    this.store.translate(fanfic.id, language).subscribe({
      next: () => this.notify(this.i18n.t('notify.translationQueued', { language: this.i18n.languageName(language) })),
      error: (err) => this.notify(this.i18n.t(httpErrorKey(err, { 409: 'error.nothingToTranslate' })))
    });
  }

  private confirm(data: ConfirmDialogData): Observable<true> {
    return this.dialog
      .open(ConfirmDialogComponent, { data, ...DIALOG_WIDTH })
      .afterClosed()
      .pipe(filter((confirmed): confirmed is true => confirmed === true));
  }

  private run(action: Observable<unknown>, successKey: MessageKey): void {
    action.subscribe({
      next: () => this.notify(this.i18n.t(successKey)),
      error: (err) => this.notify(this.i18n.t(httpErrorKey(err)))
    });
  }

  private titleOf(fanfic: Fanfic): string {
    return fanfic.title ?? fanfic.sourceUrl;
  }

  private notify(message: string): void {
    this.snackBar.open(message, this.i18n.t('notify.dismiss'));
  }
}
