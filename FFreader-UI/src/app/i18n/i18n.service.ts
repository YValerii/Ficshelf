import { registerLocaleData } from '@angular/common';
import localeUk from '@angular/common/locales/uk';
import { computed, effect, Injectable, signal } from '@angular/core';

import { en, Message, MessageKey, Messages } from './messages.en';
import { uk } from './messages.uk';

export type UiLanguage = 'en' | 'uk';

/** Interface languages, each named in its own language for the switcher. */
export const UI_LANGUAGES: readonly { code: UiLanguage; name: string }[] = [
  { code: 'en', name: 'English' },
  { code: 'uk', name: 'Українська' }
];

const CATALOGS: Record<UiLanguage, Messages> = { en, uk };
const STORAGE_KEY = 'ffreader-language';

registerLocaleData(localeUk);

export type MessageParams = Record<string, string | number | null | undefined>;

/**
 * Switches the interface language at runtime, without a reload. Templates that call t()
 * re-render on a switch, because t() reads the language signal.
 */
@Injectable({ providedIn: 'root' })
export class I18nService {
  readonly language = signal<UiLanguage>(this.initialLanguage());

  /** Locale id for Angular's date and number pipes. */
  readonly locale = computed(() => (this.language() === 'uk' ? 'uk' : 'en-US'));

  private readonly pluralRules = computed(() => new Intl.PluralRules(this.language()));
  private readonly numberFormat = computed(() => new Intl.NumberFormat(this.language()));
  private readonly languageNames = computed(() => new Intl.DisplayNames([this.language()], { type: 'language' }));
  private readonly relativeTime = computed(() => new Intl.RelativeTimeFormat(this.language(), { numeric: 'auto' }));

  constructor() {
    effect(() => {
      const lang = this.language();
      document.documentElement.lang = lang;
      try {
        localStorage.setItem(STORAGE_KEY, lang);
      } catch {
        // Storage can be blocked; the choice still applies until the page is reloaded.
      }
    });
  }

  setLanguage(language: UiLanguage): void {
    this.language.set(language);
  }

  t(key: MessageKey, params: MessageParams = {}): string {
    const message: Message = CATALOGS[this.language()][key] ?? en[key];
    let text: string;
    if (typeof message === 'string') {
      text = message;
    } else {
      const count = Number(params['count'] ?? 0);
      text = message[this.pluralRules().select(count)] ?? message.other;
    }
    return text.replace(/\{(\w+)\}/g, (match, name: string) => {
      const value = params[name];
      if (value == null) {
        return match;
      }
      return typeof value === 'number' ? this.numberFormat().format(value) : value;
    });
  }

  /** A language's name in the interface language, e.g. "uk" is "Ukrainian" or "українська". */
  languageName(code: string): string {
    const name = this.languageNames().of(code) ?? code;
    return name.charAt(0).toLocaleUpperCase(this.language()) + name.slice(1);
  }

  /** A language's name in that language itself, e.g. "uk" is always "Українська". */
  nativeLanguageName(code: string): string {
    try {
      const name = new Intl.DisplayNames([code], { type: 'language' }).of(code) ?? code;
      return name.charAt(0).toLocaleUpperCase(code) + name.slice(1);
    } catch {
      return code;
    }
  }

  /** "5 minutes ago", "yesterday"… */
  timeAgo(iso: string, now = Date.now()): string {
    const seconds = Math.round((new Date(iso).getTime() - now) / 1000);
    const units: [Intl.RelativeTimeFormatUnit, number][] = [
      ['day', 86400],
      ['hour', 3600],
      ['minute', 60]
    ];
    for (const [unit, size] of units) {
      if (Math.abs(seconds) >= size) {
        return this.relativeTime().format(Math.round(seconds / size), unit);
      }
    }
    return this.relativeTime().format(0, 'minute');
  }

  private initialLanguage(): UiLanguage {
    try {
      const stored = localStorage.getItem(STORAGE_KEY);
      if (stored === 'en' || stored === 'uk') {
        return stored;
      }
    } catch {
      // Fall through to the browser's preference.
    }
    const preferred = navigator.languages?.length ? navigator.languages : [navigator.language];
    return preferred.some((lang) => lang?.toLowerCase().startsWith('uk')) ? 'uk' : 'en';
  }
}
