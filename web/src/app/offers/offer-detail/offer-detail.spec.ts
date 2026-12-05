import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';

import { Offer } from '../../core/models';
import { UserContext } from '../../core/user-context';
import { OfferDetail, SYNC_POLL_MS } from './offer-detail';

function offer(overrides: Partial<Offer>): Offer {
  return {
    id: 'offer-1',
    status: 'APPROVED',
    version: 2,
    liveVersion: null,
    name: 'Spring Cashback',
    productCode: 'CC-CASHBACK',
    discountPercent: 15,
    startDate: '2026-04-01',
    endDate: '2026-04-30',
    budgetCap: 250000,
    eligibility: [],
    audience: { segmentCode: 'MASS_RETAIL', channels: ['EMAIL'], controlGroupPercent: 10 },
    contentHash: 'abc',
    lastEditedBy: 'alice.analyst',
    createdBy: 'alice.analyst',
    approval: {
      version: 2,
      contentHash: 'abc',
      approvedBy: 'bob.approver',
      approvedAt: '2026-03-02T10:00:00Z',
    },
    allowedActions: ['EDIT', 'PUBLISH'],
    createdAt: '2026-03-01T10:00:00Z',
    updatedAt: '2026-03-02T10:00:00Z',
    ...overrides,
  };
}

describe('OfferDetail', () => {
  let http: HttpTestingController;
  let harness: RouterTestingHarness;

  beforeEach(async () => {
    TestBed.configureTestingModule({
      providers: [
        provideRouter([{ path: 'offers/:id', component: OfferDetail }]),
        provideHttpClient(),
        provideHttpClientTesting(),
      ],
    });
    http = TestBed.inject(HttpTestingController);
    harness = await RouterTestingHarness.create();
  });

  afterEach(() => {
    vi.useRealTimers();
    http.verify();
  });

  function button(label: string): HTMLButtonElement | undefined {
    const buttons = Array.from(
      harness.routeNativeElement!.querySelectorAll('button'),
    ) as HTMLButtonElement[];
    return buttons.find((b) => b.textContent?.trim().startsWith(label));
  }

  it('publishes the shown version and polls until the offer is live', async () => {
    const detail = await harness.navigateByUrl('/offers/offer-1', OfferDetail);
    http.expectOne('/api/v1/offers/offer-1').flush(offer({}));
    harness.detectChanges();

    vi.useFakeTimers();
    button('Publish version 2')!.click();

    const publish = http.expectOne({ method: 'POST', url: '/api/v1/offers/offer-1/publish' });
    expect(publish.request.headers.get('If-Match')).toBe('"2"');
    publish.flush({
      offerId: 'offer-1',
      version: 2,
      status: 'PUBLISHING',
      eventId: 'e1',
      idempotencyKey: 'offer-1:2',
    });
    http
      .expectOne('/api/v1/offers/offer-1')
      .flush(offer({ status: 'PUBLISHING', allowedActions: [] }));
    expect(detail.watching()).toBe(true);

    vi.advanceTimersByTime(0);
    http
      .expectOne('/api/v1/offers/offer-1')
      .flush(offer({ status: 'PUBLISHING', allowedActions: [] }));
    vi.advanceTimersByTime(SYNC_POLL_MS);
    http
      .expectOne('/api/v1/offers/offer-1')
      .flush(offer({ status: 'LIVE', liveVersion: 2, allowedActions: ['EDIT'] }));

    expect(detail.offer()?.status).toBe('LIVE');
    expect(detail.watching()).toBe(false);
    vi.advanceTimersByTime(SYNC_POLL_MS * 3);
    http.expectNone('/api/v1/offers/offer-1');

    harness.detectChanges();
    expect(harness.routeNativeElement!.textContent).toContain('Live');
  });

  it('keeps the approve button disabled for the person who made the version', async () => {
    const detail = await harness.navigateByUrl('/offers/offer-1', OfferDetail);
    http
      .expectOne('/api/v1/offers/offer-1')
      .flush(
        offer({ status: 'PENDING_APPROVAL', approval: null, allowedActions: ['EDIT', 'APPROVE'] }),
      );
    harness.detectChanges();
    expect(detail.ownChange()).toBe(true);
    expect(button('Approve')!.disabled).toBe(true);

    TestBed.inject(UserContext).switchTo('bob.approver');
    harness.detectChanges();
    expect(button('Approve')!.disabled).toBe(false);
  });

  it('shows the problem detail when an action is refused', async () => {
    const detail = await harness.navigateByUrl('/offers/offer-1', OfferDetail);
    http.expectOne('/api/v1/offers/offer-1').flush(offer({}));

    detail.publish();
    http
      .expectOne({ method: 'POST', url: '/api/v1/offers/offer-1/publish' })
      .flush(
        { detail: 'If-Match names version 2 but the offer is at version 3', requestId: 'r-9' },
        { status: 412, statusText: 'Precondition Failed' },
      );
    expect(detail.error()).toBe(
      'If-Match names version 2 but the offer is at version 3 (request r-9)',
    );
    expect(detail.busy()).toBe(false);
  });
});
