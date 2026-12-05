import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';

import { OfferStatus } from '../core/models';

const LABELS: Record<OfferStatus, string> = {
  DRAFT: 'Draft',
  PENDING_APPROVAL: 'Pending approval',
  APPROVED: 'Approved',
  PUBLISHING: 'Publishing',
  LIVE: 'Live',
  SYNC_FAILED: 'Sync failed',
};

@Component({
  selector: 'app-status-badge',
  template: `<span [class]="cssClass()">{{ label() }}</span>`,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class StatusBadge {
  readonly status = input.required<OfferStatus>();
  readonly label = computed(() => LABELS[this.status()]);
  readonly cssClass = computed(
    () => `badge badge-${this.status().toLowerCase().replaceAll('_', '-')}`,
  );
}
