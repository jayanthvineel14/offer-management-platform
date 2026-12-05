import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  OnInit,
  computed,
  inject,
  signal,
} from '@angular/core';
import { DecimalPipe } from '@angular/common';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { finalize } from 'rxjs';

import { DecisionRunApi } from '../../core/decision-run-api';
import { DecisionRun, ResponseType, isRunInFlight } from '../../core/decision-run-models';
import { Channel } from '../../core/models';
import { problemMessage } from '../../core/problem-details';
import { RunStatusBadge } from '../run-status-badge';

export const RESPONSE_TYPES: readonly ResponseType[] = [
  'SENT',
  'OPENED',
  'CLICKED',
  'APPLIED',
  'UNSUBSCRIBED',
];

export interface ResponseRow {
  offer: string;
  channel: Channel;
  counts: Record<ResponseType, number>;
}

@Component({
  selector: 'app-delivery-status',
  imports: [RouterLink, RunStatusBadge, DecimalPipe],
  templateUrl: './delivery-status.html',
  styleUrl: '../run-page.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class DeliveryStatus implements OnInit {
  private readonly api = inject(DecisionRunApi);
  private readonly route = inject(ActivatedRoute);
  private readonly destroyRef = inject(DestroyRef);

  readonly run = signal<DecisionRun | null>(null);
  readonly error = signal<string | null>(null);
  readonly watching = signal(false);
  readonly responseTypes = RESPONSE_TYPES;

  readonly totals = computed(() => {
    const audiences = this.run()?.audiences ?? [];
    return {
      delivered: audiences.filter((a) => a.status === 'DELIVERED').length,
      pending: audiences.filter((a) => a.status === 'PENDING' || a.status === 'QUEUED').length,
      failed: audiences.filter((a) => a.status === 'FAILED').length,
      all: audiences.length,
    };
  });

  /** Response counts pivoted to one row per offer and channel. */
  readonly responseRows = computed<ResponseRow[]>(() => {
    const rows = new Map<string, ResponseRow>();
    for (const r of this.run()?.responses ?? []) {
      const key = `${r.offerId ?? ''}|${r.channel}`;
      let row = rows.get(key);
      if (!row) {
        row = {
          offer: this.offerName(r.offerId),
          channel: r.channel,
          counts: { SENT: 0, OPENED: 0, CLICKED: 0, APPLIED: 0, UNSUBSCRIBED: 0 },
        };
        rows.set(key, row);
      }
      row.counts[r.type] += r.count;
    }
    return [...rows.values()].sort(
      (a, b) => a.offer.localeCompare(b.offer) || a.channel.localeCompare(b.channel),
    );
  });

  ngOnInit(): void {
    const id = this.route.snapshot.paramMap.get('id');
    if (!id) {
      this.error.set('No run id in the address.');
      return;
    }
    this.api
      .get(id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (run) => {
          this.run.set(run);
          if (isRunInFlight(run.status)) {
            this.follow(id);
          }
        },
        error: (err: unknown) => this.error.set(problemMessage(err)),
      });
  }

  offerName(offerId: string | null): string {
    if (offerId === null) {
      return 'Not tied to an offer';
    }
    return this.run()?.offers.find((o) => o.offerId === offerId)?.name ?? offerId;
  }

  /** True once Marketing Cloud reported a row count other than the one expected. */
  mismatch(expected: number | null, accepted: number | null): boolean {
    return expected !== null && accepted !== null && expected !== accepted;
  }

  private follow(id: string): void {
    this.watching.set(true);
    this.api
      .follow(id)
      .pipe(
        finalize(() => this.watching.set(false)),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe({
        next: (run) => this.run.set(run),
        error: (err: unknown) => this.error.set(`Stopped refreshing: ${problemMessage(err)}`),
      });
  }
}
