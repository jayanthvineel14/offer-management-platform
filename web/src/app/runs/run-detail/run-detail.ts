import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  OnInit,
  computed,
  inject,
  signal,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { DecimalPipe } from '@angular/common';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { Observable, Subscription, finalize } from 'rxjs';

import { DecisionRunApi } from '../../core/decision-run-api';
import {
  DecisionRun,
  FunnelStage,
  GuardrailResult,
  isRunInFlight,
} from '../../core/decision-run-models';
import { problemMessage } from '../../core/problem-details';
import { UserContext } from '../../core/user-context';
import { RunStatusBadge } from '../run-status-badge';

const STAGE_LABELS: Record<string, string> = {
  HARD_EXCLUSION: 'Hard exclusions',
  CONSENT: 'Channel consent',
  PRODUCT_HOLDING: 'Product holdings',
  ELIGIBILITY: 'Eligibility rules',
  CONTACT_POLICY: 'Contact frequency and cool-off',
  HOLDOUT: 'Control group',
  ARBITRATION: 'Arbitration',
  AUDIENCE_CAP: 'Audience cap',
};

@Component({
  selector: 'app-run-detail',
  imports: [RouterLink, RunStatusBadge, DecimalPipe],
  templateUrl: './run-detail.html',
  styleUrl: '../run-page.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class RunDetail implements OnInit {
  private readonly api = inject(DecisionRunApi);
  private readonly route = inject(ActivatedRoute);
  private readonly destroyRef = inject(DestroyRef);
  readonly user = inject(UserContext).currentUser;

  readonly run = signal<DecisionRun | null>(null);
  readonly error = signal<string | null>(null);
  readonly busy = signal(false);
  readonly watching = signal(false);
  private poll: Subscription | null = null;

  /** Drift needs a second person: the requester cannot release the run alone. */
  readonly needsAnotherApprover = computed(() => {
    const run = this.run();
    return (
      run !== null &&
      run.driftBreached &&
      run.requestedBy.toLowerCase() === this.user().toLowerCase()
    );
  });

  readonly funnels = computed(() => {
    const run = this.run();
    return (run?.summary?.offers ?? []).map((f) => ({ ...f, name: this.offerName(f.offerId) }));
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
        next: (run) => this.show(run),
        error: (err: unknown) => this.error.set(problemMessage(err)),
      });
  }

  can(action: 'APPROVE_DELIVERY' | 'CANCEL'): boolean {
    return this.run()?.allowedActions.includes(action) ?? false;
  }

  offerName(offerId: string | null): string {
    const offer = this.run()?.offers.find((o) => o.offerId === offerId);
    return offer?.name ?? offerId ?? 'Run';
  }

  stageLabel(stage: string): string {
    return STAGE_LABELS[stage] ?? stage;
  }

  /** Reasons that removed at least one customer, largest first. */
  reasons(stage: FunnelStage): { code: string; count: number }[] {
    return Object.entries(stage.reasons)
      .filter(([, count]) => count > 0)
      .map(([code, count]) => ({ code, count }))
      .sort((a, b) => b.count - a.count);
  }

  subject(g: GuardrailResult): string {
    if (!g.offerId) {
      return 'Run';
    }
    return g.channel ? `${this.offerName(g.offerId)} (${g.channel})` : this.offerName(g.offerId);
  }

  approve(): void {
    const run = this.run();
    if (run) {
      this.act(this.api.approveDelivery(run.id), run.id);
    }
  }

  cancel(): void {
    const run = this.run();
    if (run) {
      this.act(this.api.cancel(run.id), run.id);
    }
  }

  /** Runs an action; on failure reloads the run, because a refused approval can still change its status. */
  private act(request: Observable<DecisionRun>, id: string): void {
    this.busy.set(true);
    this.error.set(null);
    request
      .pipe(
        finalize(() => this.busy.set(false)),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe({
        next: (run) => this.show(run),
        error: (err: unknown) => {
          this.error.set(problemMessage(err));
          this.api
            .get(id)
            .pipe(takeUntilDestroyed(this.destroyRef))
            .subscribe({ next: (run) => this.show(run), error: () => undefined });
        },
      });
  }

  private show(run: DecisionRun): void {
    this.run.set(run);
    if (isRunInFlight(run.status)) {
      this.watch(run.id);
    }
  }

  /** Keeps the page current while the run changes without anyone acting. */
  private watch(id: string): void {
    if (this.poll && !this.poll.closed) {
      return;
    }
    this.watching.set(true);
    this.poll = this.api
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
