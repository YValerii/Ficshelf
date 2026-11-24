import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';
import { MatIconModule } from '@angular/material/icon';

import { I18nService } from '../../i18n/i18n.service';
import { FanficStatus } from '../../models/fanfic.model';

const STATUS_ICONS: Record<FanficStatus, string> = {
  PENDING: 'schedule',
  PARSING: 'sync',
  PARSED: 'check_circle',
  PARSED_PARTIALLY: 'warning',
  FAILED: 'error'
};

/** Pairs each colour with an icon and a label, so status never depends on colour alone. */
@Component({
  selector: 'app-status-badge',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [MatIconModule],
  template: `
    <span class="badge" [class]="'badge badge--' + status().toLowerCase()">
      <mat-icon aria-hidden="true">{{ icon() }}</mat-icon>
      {{ label() }}
    </span>
  `,
  styleUrl: './status-badge.component.scss'
})
export class StatusBadgeComponent {
  private readonly i18n = inject(I18nService);

  readonly status = input.required<FanficStatus>();
  readonly icon = computed(() => STATUS_ICONS[this.status()]);
  readonly label = computed(() => this.i18n.t(`status.${this.status()}`));
}
