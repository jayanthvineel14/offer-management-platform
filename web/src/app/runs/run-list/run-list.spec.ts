import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Component } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';

import { DecisionRunSummary } from '../../core/decision-run-models';
import { OfferSummary } from '../../core/models';
import { decisionRun } from '../../testing/fixtures';
import { RunList, todayUtc } from './run-list';

@Component({ template: '' })
class Placeholder {}

const OFFERS: OfferSummary[] = [
  {
    id: 'offer-live',
    name: 'Travel Rewards Card',
    productCode: 'CC-TRAVEL',
    startDate: '2026-04-01',
    endDate: '2026-04-30',
    status: 'LIVE',
    version: 3,
    updatedAt: '2026-03-02T10:00:00Z',
  },
  {
    id: 'offer-draft',
    name: 'Draft GIC',
    productCode: 'GIC-TERM',
    startDate: '2026-04-01',
    endDate: '2026-04-30',
    status: 'DRAFT',
    version: 1,
    updatedAt: '2026-03-02T10:00:00Z',
  },
];

const RUNS: DecisionRunSummary[] = [
  {
    id: 'run-1',
    status: 'AWAITING_APPROVAL',
    sendDate: '2026-04-01',
    campaignSalt: '2026-04',
    requestedBy: 'alice.analyst',
    requestedAt: '2026-03-31T09:00:00Z',
    approvedBy: null,
    driftBreached: true,
    failureReason: null,
    updatedAt: '2026-03-31T09:01:00Z',
  },
];

describe('RunList', () => {
  let http: HttpTestingController;
  let harness: RouterTestingHarness;

  beforeEach(async () => {
    TestBed.configureTestingModule({
      providers: [
        provideRouter([
          { path: 'runs', component: RunList },
          { path: 'runs/:id', component: Placeholder },
        ]),
        provideHttpClient(),
        provideHttpClientTesting(),
      ],
    });
    http = TestBed.inject(HttpTestingController);
    harness = await RouterTestingHarness.create();
  });

  afterEach(() => http.verify());

  async function open(): Promise<RunList> {
    const list = await harness.navigateByUrl('/runs', RunList);
    http.expectOne('/api/v1/decision-runs?limit=20').flush(RUNS);
    http.expectOne('/api/v1/offers').flush(OFFERS);
    harness.detectChanges();
    return list;
  }

  it('lists recent runs and offers only live offers for a new run', async () => {
    const list = await open();
    const text = harness.routeNativeElement!.textContent!;

    expect(list.liveOffers().map((o) => o.id)).toEqual(['offer-live']);
    expect(text).toContain('Travel Rewards Card');
    expect(text).not.toContain('Draft GIC');
    expect(text).toContain('Awaiting approval');
    expect(text).toContain('drift');
    expect(list.form.controls.sendDate.value > todayUtc()).toBe(true);
  });

  it('does not start a run until an offer is chosen', async () => {
    const list = await open();

    list.start();
    harness.detectChanges();

    expect(harness.routeNativeElement!.textContent).toContain('Choose at least one offer');
    http.expectNone({ method: 'POST', url: '/api/v1/decision-runs' });
    expect(list.form.controls.offerIds.value).toEqual([]);
  });

  it('starts a run for the chosen offers and opens it', async () => {
    const list = await open();
    const checkbox = harness.routeNativeElement!.querySelector(
      'input[type=checkbox]',
    ) as HTMLInputElement;
    checkbox.click();
    list.form.patchValue({ sendDate: '2026-04-01', campaignSalt: ' spring-2026 ' });

    list.start();

    const create = http.expectOne({ method: 'POST', url: '/api/v1/decision-runs' });
    expect(create.request.body).toEqual({
      offerIds: ['offer-live'],
      sendDate: '2026-04-01',
      campaignSalt: 'spring-2026',
    });
    create.flush(decisionRun({ id: 'run-9', status: 'REQUESTED' }));
    await harness.fixture.whenStable();

    expect(TestBed.inject(Router).url).toBe('/runs/run-9');
  });

  it('shows the field problems the service reports', async () => {
    const list = await open();
    list.toggleOffer('offer-live', true);

    list.start();
    http.expectOne({ method: 'POST', url: '/api/v1/decision-runs' }).flush(
      {
        title: 'Invalid request',
        status: 400,
        detail: 'The request has 1 invalid field(s)',
        errors: [{ field: 'sendDate', message: 'offer is not active on the send date' }],
      },
      { status: 400, statusText: 'Bad Request' },
    );
    harness.detectChanges();

    expect(list.error()).toBe('sendDate: offer is not active on the send date');
    expect(list.starting()).toBe(false);
  });
});
