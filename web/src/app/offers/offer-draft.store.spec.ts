import { TestBed } from '@angular/core/testing';

import { Offer } from '../core/models';
import { offer as fixtureOffer } from '../testing/fixtures';
import { OfferDraftStore } from './offer-draft.store';
import { emptyOfferForm } from './offer-form';

const offer: Offer = fixtureOffer({
  status: 'DRAFT',
  version: 3,
  approval: null,
  allowedActions: ['EDIT', 'SUBMIT'],
});

describe('OfferDraftStore', () => {
  let store: OfferDraftStore;

  beforeEach(() => {
    store = TestBed.inject(OfferDraftStore);
  });

  it('starts with an empty, clean draft', () => {
    expect(store.snapshot).toEqual({
      draft: emptyOfferForm(),
      offerId: null,
      version: null,
      dirty: false,
    });
  });

  it('merges updates and marks the draft dirty', () => {
    store.update({ name: 'Spring Cashback' });
    store.update({ terms: { introRate: 1.99 } });
    expect(store.snapshot.draft.name).toBe('Spring Cashback');
    expect(store.snapshot.draft.terms).toEqual({ introRate: 1.99 });
    expect(store.snapshot.dirty).toBe(true);
  });

  it('emits drafts to subscribers, skipping repeats', () => {
    const names: string[] = [];
    const subscription = store.draft$.subscribe((draft) => names.push(draft.name));
    store.update({ name: 'A' });
    store.update({ name: 'B' });
    subscription.unsubscribe();
    expect(names).toEqual(['', 'A', 'B']);
  });

  it('keeps an unsaved new offer when the builder is opened again', () => {
    store.update({ name: 'Half finished' });
    expect(store.startNew().draft.name).toBe('Half finished');
  });

  it('loads an existing offer for editing with its version', () => {
    store.startEditing(offer);
    expect(store.snapshot.offerId).toBe('offer-1');
    expect(store.snapshot.version).toBe(3);
    expect(store.snapshot.dirty).toBe(false);
    expect(store.snapshot.draft.eligibility).toEqual([{ type: 'PROVINCE', values: 'ON, QC' }]);
  });

  it('starts fresh after an offer was saved', () => {
    store.update({ name: 'Spring Cashback' });
    store.markSaved(offer);
    expect(store.snapshot.dirty).toBe(false);
    expect(store.startNew()).toEqual({
      draft: emptyOfferForm(),
      offerId: null,
      version: null,
      dirty: false,
    });
  });

  it('reports dirtiness as an observable', () => {
    const values: boolean[] = [];
    const subscription = store.dirty$.subscribe((dirty) => values.push(dirty));
    store.update({ name: 'x' });
    store.update({ name: 'y' });
    store.reset();
    subscription.unsubscribe();
    expect(values).toEqual([false, true, false]);
  });
});
