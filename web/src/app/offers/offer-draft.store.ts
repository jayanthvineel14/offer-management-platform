import { Injectable } from '@angular/core';
import { BehaviorSubject, Observable, distinctUntilChanged, map } from 'rxjs';

import { Offer } from '../core/models';
import { OfferFormValue, emptyOfferForm, toOfferForm } from './offer-form';

export interface DraftState {
  draft: OfferFormValue;
  /** Set when editing an existing offer. */
  offerId: string | null;
  /** Version the draft was loaded from; sent as If-Match on save. */
  version: number | null;
  /** True when the draft has changes that are not saved yet. */
  dirty: boolean;
}

function initialState(): DraftState {
  return { draft: emptyOfferForm(), offerId: null, version: null, dirty: false };
}

/**
 * Holds the offer being built. Keeping it outside the component means an
 * unsaved new offer survives navigating away from the builder and back.
 */
@Injectable({ providedIn: 'root' })
export class OfferDraftStore {
  private readonly state = new BehaviorSubject<DraftState>(initialState());

  readonly state$: Observable<DraftState> = this.state.asObservable();
  readonly draft$: Observable<OfferFormValue> = this.state$.pipe(
    map((s) => s.draft),
    distinctUntilChanged(),
  );
  readonly dirty$: Observable<boolean> = this.state$.pipe(
    map((s) => s.dirty),
    distinctUntilChanged(),
  );

  get snapshot(): DraftState {
    return this.state.value;
  }

  /** Starts a new offer unless an unsaved new offer is already in progress. */
  startNew(): DraftState {
    const current = this.state.value;
    if (current.offerId === null && current.dirty) {
      return current;
    }
    this.state.next(initialState());
    return this.state.value;
  }

  startEditing(offer: Offer): void {
    this.state.next({
      draft: toOfferForm(offer),
      offerId: offer.id,
      version: offer.version,
      dirty: false,
    });
  }

  update(patch: Partial<OfferFormValue>): void {
    const current = this.state.value;
    this.state.next({ ...current, draft: { ...current.draft, ...patch }, dirty: true });
  }

  markSaved(offer: Offer): void {
    this.startEditing(offer);
  }

  reset(): void {
    this.state.next(initialState());
  }
}
