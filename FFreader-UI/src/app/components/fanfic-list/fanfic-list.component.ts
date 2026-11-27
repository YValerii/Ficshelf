import { ChangeDetectionStrategy, Component, ElementRef, computed, inject, input, output, viewChild } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatPaginatorModule, PageEvent } from '@angular/material/paginator';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatTooltipModule } from '@angular/material/tooltip';

import { I18nService } from '../../i18n/i18n.service';
import { Fanfic } from '../../models/fanfic.model';
import { PAGE_SIZE_OPTIONS } from '../../services/fanfic-store.service';
import { FanficAction, FanficCardComponent } from '../fanfic-card/fanfic-card.component';
import { FanficFiltersComponent } from '../fanfic-filters/fanfic-filters.component';

@Component({
  selector: 'app-fanfic-list',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [MatButtonModule, MatIconModule, MatPaginatorModule, MatProgressBarModule, MatTooltipModule, FanficCardComponent, FanficFiltersComponent],
  templateUrl: './fanfic-list.component.html',
  styleUrl: './fanfic-list.component.scss'
})
export class FanficListComponent {
  readonly i18n = inject(I18nService);

  readonly fanfics = input.required<Fanfic[]>();
  readonly totalElements = input.required<number>();
  readonly pageIndex = input.required<number>();
  readonly pageSize = input.required<number>();
  readonly loading = input.required<boolean>();
  readonly failed = input.required<boolean>();
  /** Filters narrow the list, so an empty one means nothing matched rather than an empty library. */
  readonly filtering = input(false);
  /** Failed and partly finished stories, translations and audiobooks that can be retried. */
  readonly retryableCount = input(0);
  /** Stories in the library not loaded yet, and whether the list leaves them out. */
  readonly notLoadedCount = input(0);
  readonly hideNotLoaded = input(false);

  readonly pageChange = output<PageEvent>();
  readonly retry = output<void>();
  readonly checkAll = output<void>();
  readonly clearFilters = output<void>();
  readonly retryFailed = output<void>();
  readonly action = output<FanficAction>();
  readonly hideNotLoadedChange = output<boolean>();

  readonly pageSizeOptions = PAGE_SIZE_OPTIONS;
  readonly skeletons = [1, 2, 3];

  private readonly top = viewChild<ElementRef<HTMLElement>>('top');

  readonly countLabel = computed(() => this.i18n.t('list.count', { count: this.totalElements() }));
  readonly pageCount = computed(() => Math.max(1, Math.ceil(this.totalElements() / this.pageSize())));

  changePage(event: PageEvent): void {
    this.pageChange.emit(event);
    // The new page starts at the top of the list, not wherever the old one was scrolled to.
    const top = this.top()?.nativeElement;
    if (top && top.getBoundingClientRect().top < 0) {
      top.scrollIntoView({ behavior: 'smooth', block: 'start' });
    }
  }

  jumpTo(field: HTMLInputElement): void {
    const page = Math.round(Number(field.value));
    if (!Number.isFinite(page) || page < 1) {
      field.value = String(this.pageIndex() + 1);
      return;
    }
    const index = Math.min(page, this.pageCount()) - 1;
    field.value = String(index + 1);
    if (index !== this.pageIndex()) {
      this.changePage({
        pageIndex: index,
        previousPageIndex: this.pageIndex(),
        pageSize: this.pageSize(),
        length: this.totalElements()
      });
    }
  }
}
