import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';

import { PRODUCTS, offer } from '../../testing/fixtures';
import { UserContext } from '../../core/user-context';
import { OfferDetail, SYNC_POLL_MS } from './offer-detail';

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

  function load(o = offer({})): void {
    http.expectOne('/api/v1/offers/offer-1').flush(o);
    http.expectOne('/api/v1/products').flush(PRODUCTS);
  }

  function button(label: string): HTMLButtonElement | undefined {
    const buttons = Array.from(
      harness.routeNativeElement!.querySelectorAll('button'),
    ) as HTMLButtonElement[];
    return buttons.find((b) => b.textContent?.trim().startsWith(label));
  }

  it('publishes the shown version and polls until the offer is live', async () => {
    const detail = await harness.navigateByUrl('/offers/offer-1', OfferDetail);
    load();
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
    load(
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
    load();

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

  it('shows terms with their schema labels, messages and the disclaimer', async () => {
    await harness.navigateByUrl('/offers/offer-1', OfferDetail);
    load();
    harness.detectChanges();
    const text = harness.routeNativeElement!.textContent ?? '';
    expect(text).toContain('Cashback Mastercard');
    expect(text).toContain('Introductory purchase rate: 1.99%');
    expect(text).toContain('Maximum credit limit: 15000 $');
    expect(text).toContain('Spring offer:');
    expect(text).toContain('standard purchase APR applies');
    expect(text).toContain('Priority 50, value score 120');
  });
});
