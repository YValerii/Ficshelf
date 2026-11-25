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
import { Facet, FanficFilter, SizeFilter, SortField } from '../../models/fanfic.model';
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
  readonly sorts: SortField[] = ['createdAt', 'siteUpdatedAt', 'publishedAt', 'title', 'words', 'favs'];

  readonly filter = this.store.filter;

  readonly lists = computed<ListFilter[]>(() => {
    const facets = this.store.facets();
    const top = (values: Facet[] | undefined) => (values ?? []).slice(0, MAX_OPTIONS);
    return [
      { field: 'fandom', label: 'filters.fandom', icon: 'category', options: top(facets?.fandoms) },
      { field: 'genre', label: 'filters.genre', icon: 'theater_comedy', options: top(facets?.genres) },
      { field: 'character', label: 'filters.character', icon: 'person', options: top(facets?.characters) },
      { field: 'rating', label: 'filters.rating', icon: 'shield', options: top(facets?.ratings) },
      { field: 'language', label: 'filters.language', icon: 'language', options: top(facets?.languages) },
      { field: 'category', label: 'filters.category', icon: 'folder', options: top(facets?.categories) }
    ];
  });

  readonly pairings = computed(() => (this.store.facets()?.pairings ?? []).slice(0, MAX_OPTIONS));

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
