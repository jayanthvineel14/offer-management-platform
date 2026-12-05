import { TestBed } from '@angular/core/testing';

import { Offer } from '../core/models';
import { OfferDraftStore } from './offer-draft.store';
import { emptyOfferForm } from './offer-form';

const offer: Offer = {
  id: 'offer-1',
  status: 'DRAFT',
  version: 3,
  liveVersion: null,
  name: 'Spring Cashback',
  productCode: 'CC-CASHBACK',
  discountPercent: 15,
  startDate: '2026-04-01',
  endDate: '2026-04-30',
  budgetCap: 250000,
  eligibility: [{ type: 'PROVINCE', values: ['ON', 'QC'] }],
  audience: { segmentCode: 'MASS_RETAIL', channels: ['EMAIL'], controlGroupPercent: 10 },
  contentHash: 'abc',
  lastEditedBy: 'alice.analyst',
  createdBy: 'alice.analyst',
  approval: null,
  allowedActions: ['EDIT', 'SUBMIT'],
  createdAt: '2026-03-01T10:00:00Z',
  updatedAt: '2026-03-01T10:00:00Z',
};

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
    store.update({ discountPercent: 15 });
    expect(store.snapshot.draft.name).toBe('Spring Cashback');
    expect(store.snapshot.draft.discountPercent).toBe(15);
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
