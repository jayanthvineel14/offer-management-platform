import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';

import { OfferSummary } from '../core/models';
import { OfferApi } from '../core/offer-api';
import { problemMessage } from '../core/problem-details';
import { StatusBadge } from './status-badge';

@Component({
  selector: 'app-offer-list',
  imports: [RouterLink, StatusBadge],
  templateUrl: './offer-list.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class OfferList {
  readonly offers = signal<OfferSummary[] | null>(null);
  readonly error = signal<string | null>(null);

  constructor() {
    inject(OfferApi)
      .list()
      .pipe(takeUntilDestroyed())
      .subscribe({
        next: (offers) => this.offers.set(offers),
        error: (err: unknown) => this.error.set(problemMessage(err)),
      });
  }
}
