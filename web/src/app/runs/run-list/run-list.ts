import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  OnInit,
  inject,
  signal,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import {
  AbstractControl,
  NonNullableFormBuilder,
  ReactiveFormsModule,
  ValidationErrors,
  Validators,
} from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { finalize } from 'rxjs';

import { DecisionRunApi } from '../../core/decision-run-api';
import { DecisionRunSummary } from '../../core/decision-run-models';
import { OfferSummary } from '../../core/models';
import { OfferApi } from '../../core/offer-api';
import { problemMessage, problemOf } from '../../core/problem-details';
import { addDays } from '../../offers/offer-form';
import { RunStatusBadge } from '../run-status-badge';

function atLeastOne(control: AbstractControl): ValidationErrors | null {
  const value = control.value as unknown[] | null;
  return value && value.length > 0 ? null : { required: true };
}

/** Optional campaign salt; surrounding spaces are trimmed before it is sent. */
function campaignSalt(control: AbstractControl): ValidationErrors | null {
  const value = String(control.value ?? '').trim();
  return value === '' || /^[a-z0-9-]{3,64}$/.test(value) ? null : { pattern: true };
}

/** Today in UTC as yyyy-mm-dd, the calendar offer-service checks send dates against. */
export function todayUtc(): string {
  return new Date().toISOString().slice(0, 10);
}

@Component({
  selector: 'app-run-list',
  imports: [ReactiveFormsModule, RouterLink, RunStatusBadge],
  templateUrl: './run-list.html',
  styleUrl: './run-list.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class RunList implements OnInit {
  private readonly fb = inject(NonNullableFormBuilder);
  private readonly runsApi = inject(DecisionRunApi);
  private readonly offerApi = inject(OfferApi);
  private readonly router = inject(Router);
  private readonly destroyRef = inject(DestroyRef);

  readonly runs = signal<DecisionRunSummary[] | null>(null);
  readonly liveOffers = signal<OfferSummary[]>([]);
  readonly error = signal<string | null>(null);
  readonly starting = signal(false);

  readonly form = this.fb.group({
    offerIds: this.fb.control<string[]>([], atLeastOne),
    sendDate: [addDays(todayUtc(), 1), Validators.required],
    campaignSalt: ['', campaignSalt],
  });

  ngOnInit(): void {
    this.runsApi
      .list()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (runs) => this.runs.set(runs),
        error: (err: unknown) => this.error.set(problemMessage(err)),
      });
    this.offerApi
      .list()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (offers) => this.liveOffers.set(offers.filter((o) => o.status === 'LIVE')),
        error: (err: unknown) => this.error.set(problemMessage(err)),
      });
  }

  isSelected(id: string): boolean {
    return this.form.controls.offerIds.value.includes(id);
  }

  toggleOffer(id: string, checked: boolean): void {
    const control = this.form.controls.offerIds;
    control.markAsTouched();
    control.setValue(checked ? [...control.value, id] : control.value.filter((v) => v !== id));
  }

  start(): void {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }
    const value = this.form.getRawValue();
    this.error.set(null);
    this.starting.set(true);
    this.runsApi
      .create({
        offerIds: value.offerIds,
        sendDate: value.sendDate,
        campaignSalt: value.campaignSalt.trim() || null,
      })
      .pipe(
        finalize(() => this.starting.set(false)),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe({
        next: (run) => void this.router.navigate(['/runs', run.id]),
        error: (err: unknown) => {
          const problems = problemOf(err)?.errors ?? [];
          this.error.set(
            problems.length > 0
              ? problems.map((p) => `${p.field}: ${p.message}`).join('; ')
              : problemMessage(err),
          );
        },
      });
  }
}
