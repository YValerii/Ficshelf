import { ChangeDetectionStrategy, Component, computed, DestroyRef, effect, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormControl, ReactiveFormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatChipsModule } from '@angular/material/chips';
import { MatDividerModule } from '@angular/material/divider';
import { MatIconModule } from '@angular/material/icon';
import { MatMenuModule } from '@angular/material/menu';
import { MatTooltipModule } from '@angular/material/tooltip';
import { debounceTime, distinctUntilChanged } from 'rxjs';

import { I18nService } from '../../i18n/i18n.service';
import { MessageKey } from '../../i18n/messages.en';
import { CONTENT_RATINGS, Facet, FanficFilter, SizeFilter, SortField } from '../../models/fanfic.model';
import { FanficStore } from '../../services/fanfic-store.service';

/** Filters that pick any number of values from the library's own. */
type ListField = 'fandom' | 'category' | 'genre' | 'character' | 'rating' | 'language';

interface ListFilter {
  field: ListField;
  label: MessageKey;
  icon: string;
  options: Facet[];
}

/** A filter that is on, shown as a chip that turns it off. */
interface ActiveChip {
  label: string;
  remove: () => void;
}

/** Menus show the most common values first; the search box finds the rest. */
const MAX_OPTIONS = 40;

@Component({
  selector: 'app-fanfic-filters',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    ReactiveFormsModule,
    MatButtonModule,
    MatChipsModule,
    MatDividerModule,
    MatIconModule,
    MatMenuModule,
    MatTooltipModule
  ],
  templateUrl: './fanfic-filters.component.html',
  styleUrl: './fanfic-filters.component.scss'
})
export class FanficFiltersComponent {
  readonly i18n = inject(I18nService);
  readonly store = inject(FanficStore);

  readonly search = new FormControl(this.store.filter().q, { nonNullable: true });
  readonly expanded = signal(false);

  readonly sizes: SizeFilter[] = ['short', 'medium', 'long', 'epic'];
  readonly sorts: SortField[] = ['createdAt', 'siteUpdatedAt', 'publishedAt', 'title', 'words', 'favs', 'myRating'];
  /** Scores for the "My rating" menu, best first. */
  readonly scores = [10, 9, 8, 7, 6, 5, 4, 3, 2, 1];

  readonly filter = this.store.filter;

  /**
   * Each menu offers what the rest of the filter allows, so picking Naruto narrows the characters and
   * pairings to Naruto's. Values already picked stay in their menu, to be unpicked, even with no story left.
   */
  readonly lists = computed<ListFilter[]>(() => {
    const facets = this.store.facets();
    const f = this.filter();
    const top = (field: ListField, values: Facet[] | undefined) => withPicked((values ?? []).slice(0, MAX_OPTIONS), f[field]);
    return [
      { field: 'rating', label: 'filters.rating', icon: 'shield', options: byContentRating(top('rating', facets?.ratings)) },
      { field: 'fandom', label: 'filters.fandom', icon: 'category', options: top('fandom', facets?.fandoms) },
      { field: 'character', label: 'filters.character', icon: 'person', options: top('character', facets?.characters) },
      { field: 'genre', label: 'filters.genre', icon: 'theater_comedy', options: top('genre', facets?.genres) },
      { field: 'language', label: 'filters.language', icon: 'language', options: top('language', facets?.languages) },
      { field: 'category', label: 'filters.category', icon: 'folder', options: top('category', facets?.categories) }
    ];
  });

  readonly pairings = computed(() => {
    const picked = this.filter().pairing;
    return withPicked((this.store.facets()?.pairings ?? []).slice(0, MAX_OPTIONS), picked ? [picked] : []);
  });

  readonly crossover = computed(() => this.store.facets()?.crossover ?? { crossovers: 0, single: 0 });

  /** How many stories have at least each score, for the "My rating" menu. */
  readonly scoreCounts = computed(() => {
    const counts = new Map((this.store.facets()?.myRatings ?? []).map((f) => [Number(f.value), f.count]));
    let running = 0;
    const atLeast = new Map<number, number>();
    for (const score of this.scores) {
      running += counts.get(score) ?? 0;
      atLeast.set(score, running);
    }
    return atLeast;
  });

  /** How many filters are on, for the toggle button. */
  readonly activeCount = computed(() => this.chips().length);

  readonly chips = computed<ActiveChip[]>(() => {
    const f = this.filter();
    const chips: ActiveChip[] = [];
    for (const field of ['fandom', 'genre', 'character', 'rating', 'language', 'category'] as ListField[]) {
      for (const value of f[field]) {
        chips.push({ label: value, remove: () => this.toggle(field, value) });
      }
    }
    if (f.pairing) {
      chips.push({ label: f.pairing, remove: () => this.store.updateFilter({ pairing: null }) });
    }
    if (f.hasPairing != null) {
      chips.push({
        label: this.i18n.t(f.hasPairing ? 'filters.anyPairing' : 'filters.noPairing'),
        remove: () => this.store.updateFilter({ hasPairing: null })
      });
    }
    if (f.size) {
      chips.push({ label: this.sizeLabel(f.size), remove: () => this.store.updateFilter({ size: null }) });
    }
    if (f.completed != null) {
      chips.push({
        label: this.i18n.t(f.completed ? 'filters.complete' : 'filters.inProgress'),
        remove: () => this.store.updateFilter({ completed: null })
      });
    }
    if (f.crossover != null) {
      chips.push({
        label: this.i18n.t(f.crossover ? 'filters.crossoverOnly' : 'filters.noCrossover'),
        remove: () => this.store.updateFilter({ crossover: null })
      });
    }
    if (f.minMyRating) {
      chips.push({
        label: this.i18n.t('filters.myRatingChip', { rating: f.minMyRating }),
        remove: () => this.store.updateFilter({ minMyRating: null })
      });
    }
    return chips;
  });

  constructor() {
    this.search.valueChanges
      .pipe(debounceTime(300), distinctUntilChanged(), takeUntilDestroyed(inject(DestroyRef)))
      .subscribe((q) => this.store.updateFilter({ q }));

    // Clearing all filters elsewhere also empties the box; typing never fights the store.
    effect(() => {
      const q = this.filter().q;
      if (q !== this.search.value && q === '') {
        this.search.setValue('', { emitEvent: false });
      }
    });
    // Filters chosen elsewhere, such as from a story card, are shown.
    effect(() => {
      if (this.activeCount() > 0) {
        this.expanded.set(true);
      }
    });
  }

  clearSearch(): void {
    this.search.setValue('');
    this.store.updateFilter({ q: '' });
  }

  clearAll(): void {
    this.search.setValue('', { emitEvent: false });
    this.store.clearFilters();
  }

  isSelected(field: ListField, value: string): boolean {
    return this.filter()[field].includes(value);
  }

  selectedCount(field: ListField): number {
    return this.filter()[field].length;
  }

  toggle(field: ListField, value: string): void {
    const current = this.filter()[field];
    const next = current.includes(value) ? current.filter((v) => v !== value) : [...current, value];
    this.store.updateFilter({ [field]: next } as Partial<FanficFilter>);
  }

  setPairing(pairing: string | null, hasPairing: boolean | null = null): void {
    this.store.updateFilter({ pairing, hasPairing });
  }

  setSize(size: SizeFilter | null): void {
    this.store.updateFilter({ size });
  }

  setCompleted(completed: boolean | null): void {
    this.store.updateFilter({ completed });
  }

  setCrossover(crossover: boolean | null): void {
    this.store.updateFilter({ crossover });
  }

  setMinMyRating(minMyRating: number | null): void {
    this.store.updateFilter({ minMyRating });
  }

  setSort(sort: SortField): void {
    this.store.updateFilter({ sort });
  }

  sizeLabel(size: SizeFilter): string {
    return this.i18n.t(`filters.size.${size}`);
  }

  sortLabel(sort: SortField): string {
    return this.i18n.t(`filters.sort.${sort}`);
  }
}

/** The values a menu offers, plus any picked value that no story in the narrowed list has any more. */
function withPicked(options: Facet[], picked: string[]): Facet[] {
  const missing = picked.filter((value) => !options.some((o) => o.value === value));
  return [...options, ...missing.map((value) => ({ value, count: 0 }))];
}

/** K, K+, T, M in that order, rather than by how many stories have each. */
function byContentRating(options: Facet[]): Facet[] {
  const rank = (value: string) => {
    const i = CONTENT_RATINGS.indexOf(value);
    return i < 0 ? CONTENT_RATINGS.length : i;
  };
  return [...options].sort((a, b) => rank(a.value) - rank(b.value) || a.value.localeCompare(b.value));
}
