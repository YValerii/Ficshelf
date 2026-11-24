import { I18nService } from '../i18n/i18n.service';

/** "4:05" or "1:02:09": a playback position. */
export function formatClock(totalSeconds: number): string {
  const seconds = Math.max(0, Math.floor(Number.isFinite(totalSeconds) ? totalSeconds : 0));
  const h = Math.floor(seconds / 3600);
  const m = Math.floor((seconds % 3600) / 60);
  const s = seconds % 60;
  const ss = String(s).padStart(2, '0');
  return h > 0 ? `${h}:${String(m).padStart(2, '0')}:${ss}` : `${m}:${ss}`;
}

/** "5 h 12 min" or "3 min": how long something is, in the interface language. */
export function formatDuration(totalSeconds: number, i18n: I18nService): string {
  const minutes = Math.max(0, Math.round(totalSeconds / 60));
  if (minutes < 1) {
    return i18n.t('time.lessThanMinute');
  }
  const h = Math.floor(minutes / 60);
  const m = minutes % 60;
  if (h === 0) {
    return i18n.t('time.minutes', { count: m });
  }
  return m === 0 ? i18n.t('time.hours', { count: h }) : i18n.t('time.hoursMinutes', { h, m });
}
