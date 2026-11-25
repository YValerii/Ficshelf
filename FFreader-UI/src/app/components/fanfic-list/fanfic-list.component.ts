import { ChangeDetectionStrategy, Component, computed, inject, input, output } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatPaginatorModule, PageEvent } from '@angular/material/paginator';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatTooltipModule } from '@angular/material/tooltip';

import { I18nService } from '../../i18n/i18n.service';
import { Fanfic } from '../../models/fanfic.model';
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

  readonly pageChange = output<PageEvent>();
  readonly retry = output<void>();
  readonly checkAll = output<void>();
  readonly clearFilters = output<void>();
  readonly retryFailed = output<void>();
  readonly action = output<FanficAction>();

  readonly pageSizeOptions = [5, 10, 25, 50];
  readonly skeletons = [1, 2, 3];

  readonly countLabel = computed(() => this.i18n.t('list.count', { count: this.totalElements() }));
}
