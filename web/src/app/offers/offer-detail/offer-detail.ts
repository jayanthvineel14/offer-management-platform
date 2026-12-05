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
import { ActivatedRoute, RouterLink } from '@angular/router';
import { Observable, Subscription, finalize, switchMap } from 'rxjs';

import { Offer, OfferAction, Product } from '../../core/models';
import { OfferApi } from '../../core/offer-api';
import { problemMessage } from '../../core/problem-details';
import { UserContext } from '../../core/user-context';
import { pollUntil } from '../poll';
import { StatusBadge } from '../status-badge';

/** How often the page refreshes while an offer is PUBLISHING. */
export const SYNC_POLL_MS = 2000;

@Component({
  selector: 'app-offer-detail',
  imports: [RouterLink, StatusBadge],
  templateUrl: './offer-detail.html',
  styleUrl: './offer-detail.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class OfferDetail implements OnInit {
  private readonly api = inject(OfferApi);
  private readonly route = inject(ActivatedRoute);
  private readonly destroyRef = inject(DestroyRef);
  readonly user = inject(UserContext).currentUser;

  readonly offer = signal<Offer | null>(null);
  readonly error = signal<string | null>(null);
  readonly busy = signal(false);
  readonly watching = signal(false);
  readonly products = signal<Product[]>([]);

  readonly productName = computed(() => {
    const code = this.offer()?.productCode;
    return this.products().find((p) => p.code === code)?.name ?? null;
  });

  /** Terms with the labels and units of the product's schema, in schema order. */
  readonly termRows = computed(() => {
    const offer = this.offer();
    if (!offer) {
      return [];
    }
    const schema = this.products().find((p) => p.code === offer.productCode)?.terms ?? [];
    const known = schema
      .filter((field) => offer.terms[field.name] !== undefined)
      .map((field) => ({
        name: field.name,
        label: field.label,
        value: String(offer.terms[field.name]),
        unit: field.unit === '%' ? '%' : field.unit ? ` ${field.unit}` : '',
      }));
    const unknown = Object.keys(offer.terms)
      .filter((name) => !schema.some((field) => field.name === name))
      .map((name) => ({ name, label: name, value: String(offer.terms[name]), unit: '' }));
    return [...known, ...unknown];
  });

  /** The maker-checker rule, mirrored from the server so the button explains itself. */
  readonly ownChange = computed(() => {
    const offer = this.offer();
    return offer !== null && offer.lastEditedBy.toLowerCase() === this.user().toLowerCase();
  });

  private poll: Subscription | null = null;

  ngOnInit(): void {
    const id = this.route.snapshot.paramMap.get('id');
    if (!id) {
      this.error.set('No offer id in the address.');
      return;
    }
    this.run(this.api.get(id));
    this.api
      .products()
      .pipe(takeUntilDestroyed(this.destroyRef))
      // Labels are a convenience: without them the page shows raw term names.
      .subscribe({ next: (products) => this.products.set(products), error: () => undefined });
  }

  can(action: OfferAction): boolean {
    return this.offer()?.allowedActions.includes(action) ?? false;
  }

  submit(): void {
    const offer = this.offer();
    if (offer) {
      this.run(this.api.submit(offer.id));
    }
  }

  approve(): void {
    const offer = this.offer();
    if (offer) {
      this.run(this.api.approve(offer.id));
    }
  }

  /** Publishes the version shown on screen (sent as If-Match), then follows the sync until it settles. */
  publish(): void {
    const offer = this.offer();
    if (offer) {
      this.run(
        this.api.publish(offer.id, offer.version).pipe(switchMap(() => this.api.get(offer.id))),
      );
    }
  }

  private run(request: Observable<Offer>): void {
    this.busy.set(true);
    this.error.set(null);
    request
      .pipe(
        finalize(() => this.busy.set(false)),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe({
        next: (offer) => this.show(offer),
        error: (err: unknown) => this.error.set(problemMessage(err)),
      });
  }

  private show(offer: Offer): void {
    this.offer.set(offer);
    if (offer.status === 'PUBLISHING') {
      this.watchSync(offer.id);
    }
  }

  /** Polls until the relay reports the outcome: LIVE, SYNC_FAILED, or any other non-PUBLISHING state. */
  private watchSync(id: string): void {
    if (this.poll && !this.poll.closed) {
      return;
    }
    this.watching.set(true);
    this.poll = pollUntil(
      () => this.api.get(id),
      (offer) => offer.status !== 'PUBLISHING',
      SYNC_POLL_MS,
    )
      .pipe(
        finalize(() => this.watching.set(false)),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe({
        next: (offer) => this.offer.set(offer),
        error: (err: unknown) =>
          this.error.set(`Stopped checking sync status: ${problemMessage(err)}`),
      });
  }
}
