import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';

import { DecisionRunStatus } from '../core/decision-run-models';

const LABELS: Record<DecisionRunStatus, string> = {
  REQUESTED: 'Requested',
  RUNNING: 'Deciding',
  AWAITING_APPROVAL: 'Awaiting approval',
  BLOCKED: 'Blocked',
  DELIVERING: 'Delivering',
  DELIVERED: 'Delivered',
  FAILED: 'Failed',
  REJECTED: 'Rejected',
  CANCELLED: 'Cancelled',
};

@Component({
  selector: 'app-run-status-badge',
  template: `<span [class]="cssClass()">{{ label() }}</span>`,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class RunStatusBadge {
  readonly status = input.required<DecisionRunStatus>();
  readonly label = computed(() => LABELS[this.status()]);
  readonly cssClass = computed(
    () => `badge badge-run-${this.status().toLowerCase().replaceAll('_', '-')}`,
  );
}
