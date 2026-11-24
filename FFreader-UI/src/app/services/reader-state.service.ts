import { Injectable, signal } from '@angular/core';

import { Fanfic } from '../models/fanfic.model';

export interface ReaderTarget {
  fanfic: Fanfic;
  /** "original", or a translation's language code. */
  source: string;
}

const HISTORY_MARKER = 'ffreader-reader';

/**
 * Which edition is open in the reader. Opening adds a history entry, so the browser's or phone's
 * Back button closes the reader instead of leaving the app.
 */
@Injectable({ providedIn: 'root' })
export class ReaderState {
  readonly target = signal<ReaderTarget | null>(null);

  constructor() {
    window.addEventListener('popstate', () => {
      if (this.target() && !isReaderEntry(history.state)) {
        this.target.set(null);
      }
    });
  }

  open(fanfic: Fanfic, source: string): void {
    if (!this.target()) {
      history.pushState({ [HISTORY_MARKER]: true }, '');
    }
    this.target.set({ fanfic, source });
  }

  close(): void {
    if (!this.target()) {
      return;
    }
    this.target.set(null);
    if (isReaderEntry(history.state)) {
      history.back();
    }
  }
}

function isReaderEntry(state: unknown): boolean {
  return !!state && typeof state === 'object' && (state as Record<string, unknown>)[HISTORY_MARKER] === true;
}
