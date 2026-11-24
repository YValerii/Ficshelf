import { HttpErrorResponse } from '@angular/common/http';

import { MessageKey } from './messages.en';

/**
 * Picks a message for a failed request. The API's own messages are English and technical,
 * so the status code decides; callers can say what a status means for their request.
 */
export function httpErrorKey(error: unknown, overrides: Partial<Record<number, MessageKey>> = {}): MessageKey {
  const status = error instanceof HttpErrorResponse ? error.status : -1;
  const override = overrides[status];
  if (override) {
    return override;
  }
  switch (status) {
    case 0:
      return 'error.network';
    case 404:
      return 'error.notFound';
    case 409:
      return 'error.busy';
    case 503:
      return 'error.queueFull';
    default:
      return 'error.generic';
  }
}
