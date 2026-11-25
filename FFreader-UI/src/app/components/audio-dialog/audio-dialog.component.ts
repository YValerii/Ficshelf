import { ChangeDetectionStrategy, Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MAT_DIALOG_DATA, MatDialogModule, MatDialogRef } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressSpinnerModule } from '@angular/material/progress-spinner';
import { MatSelectModule } from '@angular/material/select';
import { MatTooltipModule } from '@angular/material/tooltip';
import { catchError, map, Observable, of } from 'rxjs';

import { I18nService } from '../../i18n/i18n.service';
import { Fanfic, isAudioRunning, ORIGINAL_SOURCE, Voice } from '../../models/fanfic.model';
import { FanficStore } from '../../services/fanfic-store.service';

export interface AudioDialogData {
  fanfic: Fanfic;
  voices$: Observable<Voice[]>;
  /** Preselects an edition, e.g. to change the voice of an existing audiobook. */
  source?: string;
}

export interface AudioDialogResult {
  source: string;
  voice: string;
  speaker: string | null;
}

interface Edition {
  source: string;
  label: string;
  /** The language code, when known. */
  language: string | null;
  chapters: number;
}

/** Edge's online neural voices sound the most natural, then Piper's by quality. */
const QUALITY_RANK: Record<string, number> = { neural: 0, high: 1, medium: 2, low: 3, x_low: 4 };

/** Chooses what to narrate and with which voice; closes with the choice. */
@Component({
  selector: 'app-audio-dialog',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    MatButtonModule,
    MatDialogModule,
    MatFormFieldModule,
    MatIconModule,
    MatProgressSpinnerModule,
    MatSelectModule,
    MatTooltipModule
  ],
  templateUrl: './audio-dialog.component.html',
  styleUrl: './audio-dialog.component.scss'
})
export class AudioDialogComponent {
  private readonly dialogRef = inject<MatDialogRef<AudioDialogComponent, AudioDialogResult>>(MatDialogRef);
  private readonly store = inject(FanficStore);
  readonly data = inject<AudioDialogData>(MAT_DIALOG_DATA);
  readonly i18n = inject(I18nService);

  private readonly loaded = toSignal(
    this.data.voices$.pipe(
      map((voices) => ({ voices, failed: false })),
      catchError(() => of({ voices: [] as Voice[], failed: true }))
    )
  );

  readonly loading = computed(() => this.loaded() === undefined);
  readonly failed = computed(() => this.loaded()?.failed ?? false);

  /** The original (when it has chapters) and every translation with text. */
  readonly editions = computed<Edition[]>(() => {
    const story = this.data.fanfic;
    const editions: Edition[] = [];
    if ((story.loadedChaptersCount ?? 0) > 0) {
      editions.push({
        source: ORIGINAL_SOURCE,
        label: story.language
          ? this.i18n.t('audio.originalEdition', { language: story.language })
          : this.i18n.t('audio.original'),
        language: this.originalLanguage(),
        chapters: story.loadedChaptersCount ?? 0
      });
    }
    for (const t of story.translations) {
      if (t.translatedChaptersCount > 0) {
        editions.push({
          source: t.language,
          label: this.i18n.t('audio.translationEdition', { language: this.i18n.languageName(t.language) }),
          language: t.language,
          chapters: t.translatedChaptersCount
        });
      }
    }
    return editions;
  });

  readonly source = signal<string | null>(this.data.source ?? null);
  readonly voiceId = signal<string | null>(null);
  readonly speaker = signal<string | null>(null);
  readonly previewing = signal(false);

  readonly edition = computed(() => {
    const editions = this.editions();
    return editions.find((e) => e.source === this.source()) ?? editions[0] ?? null;
  });

  /** Voices for the edition's language, best quality first; all voices if the language is unknown. */
  readonly voices = computed(() => {
    const all = this.loaded()?.voices ?? [];
    const language = this.edition()?.language;
    const matching = language ? all.filter((v) => v.language === language) : all;
    return [...matching].sort(
      (a, b) =>
        Number(b.isDefault) - Number(a.isDefault) ||
        Number(b.installed) - Number(a.installed) ||
        (QUALITY_RANK[a.quality] ?? 9) - (QUALITY_RANK[b.quality] ?? 9) ||
        a.id.localeCompare(b.id)
    );
  });

  readonly voice = computed(() => {
    const voices = this.voices();
    return voices.find((v) => v.id === this.voiceId()) ?? voices.find((v) => v.isDefault) ?? voices[0] ?? null;
  });

  readonly existing = computed(() => {
    const source = this.edition()?.source;
    return this.data.fanfic.audiobooks.find((a) => a.source === source) ?? null;
  });

  readonly existingBusy = computed(() => {
    const existing = this.existing();
    return !!existing && isAudioRunning(existing);
  });

  /** Picking another voice for an existing audiobook narrates it again from the start. */
  readonly replacesAudio = computed(() => {
    const existing = this.existing();
    const voice = this.voice();
    return (
      !!existing &&
      !!voice &&
      existing.generatedChaptersCount > 0 &&
      (existing.voice !== voice.id || (existing.speaker ?? null) !== this.chosenSpeaker())
    );
  });

  readonly submitLabel = computed(() => {
    if (!this.existing()) {
      return this.i18n.t('audio.create');
    }
    return this.i18n.t(this.replacesAudio() ? 'audio.recreate' : 'audio.update');
  });

  private sample: HTMLAudioElement | null = null;

  constructor() {
    // An existing audiobook's voice is the starting choice.
    const existing = this.data.fanfic.audiobooks.find((a) => a.source === this.data.source);
    if (existing) {
      this.voiceId.set(existing.voice);
      this.speaker.set(existing.speaker);
    }
    inject(DestroyRef).onDestroy(() => this.stopSample());
  }

  onSource(source: string): void {
    this.source.set(source);
    const existing = this.data.fanfic.audiobooks.find((a) => a.source === source);
    this.voiceId.set(existing?.voice ?? null);
    this.speaker.set(existing?.speaker ?? null);
    this.stopSample();
  }

  onVoice(id: string): void {
    this.voiceId.set(id);
    this.speaker.set(null);
    this.stopSample();
  }

  onSpeaker(speaker: string): void {
    this.speaker.set(speaker);
    this.stopSample();
  }

  chosenSpeaker(): string | null {
    const voice = this.voice();
    if (!voice || voice.speakers.length <= 1) {
      return null;
    }
    const speaker = this.speaker();
    return speaker && voice.speakers.includes(speaker) ? speaker : voice.speakers[0];
  }

  voiceLabel(voice: Voice): string {
    const name = voice.name.replace(/[_-]+/g, ' ').replace(/\b\w/g, (c) => c.toUpperCase());
    const region = voice.country ? ` · ${voice.country}` : '';
    return `${name}${region}`;
  }

  qualityLabel(voice: Voice): string {
    const key = `audio.quality.${voice.quality}` as const;
    return ['neural', 'high', 'medium', 'low', 'x_low'].includes(voice.quality)
      ? this.i18n.t(key as 'audio.quality.high')
      : voice.quality;
  }

  toggleSample(): void {
    if (this.previewing()) {
      this.stopSample();
      return;
    }
    const voice = this.voice();
    if (!voice) {
      return;
    }
    this.sample = new Audio(this.store.voiceSampleUrl(voice.id, this.chosenSpeaker()));
    this.previewing.set(true);
    const done = () => this.previewing.set(false);
    this.sample.addEventListener('ended', done);
    this.sample.addEventListener('error', done);
    this.sample.play().catch(done);
  }

  submit(): void {
    const edition = this.edition();
    const voice = this.voice();
    if (edition && voice && !this.existingBusy()) {
      this.dialogRef.close({ source: edition.source, voice: voice.id, speaker: this.chosenSpeaker() });
    }
  }

  private stopSample(): void {
    this.sample?.pause();
    this.sample = null;
    this.previewing.set(false);
  }

  /** The story's language is an English name ("Spanish"); finds the code of a voice language with that name. */
  private originalLanguage(): string | null {
    const name = this.data.fanfic.language?.trim().toLowerCase();
    if (!name) {
      return null;
    }
    const english = new Intl.DisplayNames(['en'], { type: 'language' });
    const codes = new Set((this.loaded()?.voices ?? []).map((v) => v.language));
    for (const code of codes) {
      if (english.of(code)?.toLowerCase() === name) {
        return code;
      }
    }
    const byName = (this.loaded()?.voices ?? []).find((v) => v.languageName?.toLowerCase() === name);
    return byName?.language ?? null;
  }
}
