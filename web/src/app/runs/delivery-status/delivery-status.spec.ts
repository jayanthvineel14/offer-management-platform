import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';

import { RUN_POLL_MS, RunAudience } from '../../core/decision-run-models';
import { RUN_OFFER_ID, decisionRun } from '../../testing/fixtures';
import { DeliveryStatus } from './delivery-status';

function audience(overrides: Partial<RunAudience>): RunAudience {
  return {
    offerId: RUN_OFFER_ID,
    channel: 'EMAIL',
    fileName: `audience-${RUN_OFFER_ID}-EMAIL.csv`,
    rowCount: 4,
    previousRowCount: null,
    status: 'QUEUED',
    expectedRows: 6,
    acceptedRows: null,
    lastError: null,
    updatedAt: '2026-04-01T08:00:00Z',
    ...overrides,
  };
}

describe('DeliveryStatus', () => {
  let http: HttpTestingController;
  let harness: RouterTestingHarness;

  beforeEach(async () => {
    TestBed.configureTestingModule({
      providers: [
        provideRouter([{ path: 'runs/:id/delivery', component: DeliveryStatus }]),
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

  it('follows delivery until the run settles and flags a reconciliation mismatch', async () => {
    const view = await harness.navigateByUrl('/runs/run-1/delivery', DeliveryStatus);
    vi.useFakeTimers();
    http
      .expectOne('/api/v1/decision-runs/run-1')
      .flush(decisionRun({ status: 'DELIVERING', audiences: [audience({})], allowedActions: [] }));
    harness.detectChanges();
    expect(view.watching()).toBe(true);
    expect(view.totals()).toEqual({ delivered: 0, pending: 1, failed: 0, all: 1 });

    vi.advanceTimersByTime(RUN_POLL_MS);
    http.expectOne('/api/v1/decision-runs/run-1').flush(
      decisionRun({
        status: 'FAILED',
        failureReason: 'Marketing Cloud accepted 5 of 6 rows',
        audiences: [
          audience({
            status: 'FAILED',
            acceptedRows: 5,
            lastError: 'Marketing Cloud accepted 5 of 6 rows',
          }),
        ],
        allowedActions: [],
      }),
    );
    harness.detectChanges();

    expect(view.watching()).toBe(false);
    const mismatch = harness.routeNativeElement!.querySelector('.mismatch');
    expect(mismatch?.textContent?.trim()).toBe('5');
    expect(harness.routeNativeElement!.textContent).toContain('accepted 5 of 6 rows');
    vi.advanceTimersByTime(RUN_POLL_MS * 3);
    http.expectNone('/api/v1/decision-runs/run-1');
  });

  it('shows response counts per offer and channel', async () => {
    const view = await harness.navigateByUrl('/runs/run-1/delivery', DeliveryStatus);
    http.expectOne('/api/v1/decision-runs/run-1').flush(
      decisionRun({
        status: 'DELIVERED',
        audiences: [audience({ status: 'DELIVERED', acceptedRows: 6 })],
        responses: [
          { offerId: RUN_OFFER_ID, channel: 'EMAIL', type: 'SENT', count: 4 },
          { offerId: RUN_OFFER_ID, channel: 'EMAIL', type: 'OPENED', count: 3 },
          { offerId: RUN_OFFER_ID, channel: 'SMS', type: 'UNSUBSCRIBED', count: 1 },
          { offerId: null, channel: 'EMAIL', type: 'UNSUBSCRIBED', count: 2 },
        ],
        allowedActions: [],
      }),
    );
    harness.detectChanges();

    expect(view.responseRows()).toEqual([
      {
        offer: 'Not tied to an offer',
        channel: 'EMAIL',
        counts: { SENT: 0, OPENED: 0, CLICKED: 0, APPLIED: 0, UNSUBSCRIBED: 2 },
      },
      {
        offer: 'Travel Rewards Card',
        channel: 'EMAIL',
        counts: { SENT: 4, OPENED: 3, CLICKED: 0, APPLIED: 0, UNSUBSCRIBED: 0 },
      },
      {
        offer: 'Travel Rewards Card',
        channel: 'SMS',
        counts: { SENT: 0, OPENED: 0, CLICKED: 0, APPLIED: 0, UNSUBSCRIBED: 1 },
      },
    ]);
    expect(harness.routeNativeElement!.querySelector('.mismatch')).toBeNull();
  });
});
