import { effect, inject, Injectable } from '@angular/core';
import { MatPaginatorIntl } from '@angular/material/paginator';

import { I18nService } from './i18n.service';
import { MessageKey } from './messages.en';

/** Paginator labels in the current interface language. */
@Injectable()
export class LocalizedPaginatorIntl extends MatPaginatorIntl {
  private readonly i18n = inject(I18nService);
  /** What a page holds, e.g. stories or history entries. */
  protected itemsPerPageKey: MessageKey = 'paginator.itemsPerPage';

  constructor() {
    super();
    effect(() => {
      this.i18n.language();
      this.itemsPerPageLabel = this.i18n.t(this.itemsPerPageKey);
      this.nextPageLabel = this.i18n.t('paginator.next');
      this.previousPageLabel = this.i18n.t('paginator.previous');
      this.firstPageLabel = this.i18n.t('paginator.first');
      this.lastPageLabel = this.i18n.t('paginator.last');
      this.changes.next();
    });
  }

  override getRangeLabel = (page: number, pageSize: number, length: number): string => {
    const start = length === 0 ? 0 : page * pageSize + 1;
    const end = Math.min((page + 1) * pageSize, length);
    return this.i18n.t('paginator.range', { start, end, total: length });
  };
}

/** The same, for the activity history, whose pages hold entries rather than stories. */
@Injectable()
export class HistoryPaginatorIntl extends LocalizedPaginatorIntl {
  protected override itemsPerPageKey: MessageKey = 'paginator.entriesPerPage';
}
