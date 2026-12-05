import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';

import { RUN_POLL_MS } from '../../core/decision-run-models';
import { UserContext } from '../../core/user-context';
import { decisionRun } from '../../testing/fixtures';
import { RunDetail } from './run-detail';

describe('RunDetail', () => {
  let http: HttpTestingController;
  let harness: RouterTestingHarness;

  beforeEach(async () => {
    TestBed.configureTestingModule({
      providers: [
        provideRouter([{ path: 'runs/:id', component: RunDetail }]),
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

  function text(): string {
    return harness.routeNativeElement!.textContent!;
  }

  function button(label: string): HTMLButtonElement | undefined {
    const buttons = Array.from(
      harness.routeNativeElement!.querySelectorAll('button'),
    ) as HTMLButtonElement[];
    return buttons.find((b) => b.textContent?.trim() === label);
  }

  it('shows the funnel by stage with the reasons that removed customers', async () => {
    await harness.navigateByUrl('/runs/run-1', RunDetail);
    http.expectOne('/api/v1/decision-runs/run-1').flush(decisionRun());
    harness.detectChanges();

    const squash = (node: Element) => node.textContent!.replace(/\s+/g, ' ').trim();
    const rows = Array.from(harness.routeNativeElement!.querySelectorAll('.funnel tbody tr')).map(
      (row) =>
        Array.from(row.querySelectorAll('td')).map((cell) => {
          const reasons = Array.from(cell.querySelectorAll('.reason'));
          return reasons.length > 0 ? reasons.map(squash).join(', ') : squash(cell);
        }),
    );
    expect(rows[0]).toEqual(['Evaluated', '', '27', '']);
    expect(rows[1]).toEqual([
      'Hard exclusions',
      '6',
      '21',
      'DELINQUENT 3, DECEASED 1, DO_NOT_CONTACT 1, BANKRUPTCY 1',
    ]);
    expect(rows[3]).toEqual([
      'Product holdings',
      '3',
      '14',
      'ALREADY_HOLDS 2, CONFLICTING_PRODUCT 1',
    ]);
    expect(text()).toContain('creditScoreBand at least GOOD: 2');
    expect(text()).toContain('Travel Rewards Card');
    expect(text()).toContain('OFFER_UNCHANGED');
  });

  it('keeps refreshing while the engine runs and stops once it is done', async () => {
    const detail = await harness.navigateByUrl('/runs/run-1', RunDetail);
    vi.useFakeTimers();
    http
      .expectOne('/api/v1/decision-runs/run-1')
      .flush(decisionRun({ status: 'RUNNING', summary: null, audiences: [], guardrails: [] }));
    harness.detectChanges();
    expect(detail.watching()).toBe(true);
    expect(text()).toContain('The decision engine is working');

    vi.advanceTimersByTime(RUN_POLL_MS);
    http.expectOne('/api/v1/decision-runs/run-1').flush(decisionRun());

    expect(detail.watching()).toBe(false);
    vi.advanceTimersByTime(RUN_POLL_MS * 3);
    http.expectNone('/api/v1/decision-runs/run-1');
  });

  it('asks for a second person when drift is breached', async () => {
    await harness.navigateByUrl('/runs/run-1', RunDetail);
    http.expectOne('/api/v1/decision-runs/run-1').flush(
      decisionRun({
        driftBreached: true,
        guardrails: [
          {
            code: 'AUDIENCE_DRIFT',
            outcome: 'NEEDS_SECOND_APPROVAL',
            offerId: '00000000-0000-4000-8000-00000000000a',
            channel: 'EMAIL',
            detail: 'audience changed from 100 to 4 rows (-96.0%), above the 20% threshold',
          },
        ],
      }),
    );
    harness.detectChanges();

    expect(text()).toContain('Someone other than alice.analyst has to approve this run');
    expect(text()).toContain('Second approval');
    expect(button('Approve delivery')!.disabled).toBe(true);

    TestBed.inject(UserContext).switchTo('bob.approver');
    harness.detectChanges();
    expect(button('Approve delivery')!.disabled).toBe(false);
  });

  it('approves delivery and follows it until every audience is delivered', async () => {
    const detail = await harness.navigateByUrl('/runs/run-1', RunDetail);
    http.expectOne('/api/v1/decision-runs/run-1').flush(decisionRun());
    harness.detectChanges();

    vi.useFakeTimers();
    button('Approve delivery')!.click();
    http
      .expectOne({ method: 'POST', url: '/api/v1/decision-runs/run-1/approve-delivery' })
      .flush(
        decisionRun({ status: 'DELIVERING', approvedBy: 'alice.analyst', allowedActions: [] }),
      );
    expect(detail.watching()).toBe(true);
    http.expectNone('/api/v1/decision-runs/run-1');

    vi.advanceTimersByTime(RUN_POLL_MS);
    http
      .expectOne('/api/v1/decision-runs/run-1')
      .flush(decisionRun({ status: 'DELIVERED', approvedBy: 'alice.analyst', allowedActions: [] }));
    harness.detectChanges();

    expect(detail.run()?.status).toBe('DELIVERED');
    expect(detail.watching()).toBe(false);
    expect(text()).toContain('Delivery status');
    expect(button('Approve delivery')).toBeUndefined();
  });

  it('reloads the run when approval is refused', async () => {
    const detail = await harness.navigateByUrl('/runs/run-1', RunDetail);
    http.expectOne('/api/v1/decision-runs/run-1').flush(decisionRun());
    harness.detectChanges();

    detail.approve();
    http.expectOne({ method: 'POST', url: '/api/v1/decision-runs/run-1/approve-delivery' }).flush(
      {
        title: 'Conflict',
        status: 409,
        detail: 'Rejected at approval: offer changed since the run was decided',
      },
      { status: 409, statusText: 'Conflict' },
    );
    http.expectOne('/api/v1/decision-runs/run-1').flush(
      decisionRun({
        status: 'REJECTED',
        failureReason: 'Rejected at approval: offer changed since the run was decided',
        allowedActions: [],
      }),
    );
    harness.detectChanges();

    expect(detail.error()).toBe('Rejected at approval: offer changed since the run was decided');
    expect(detail.run()?.status).toBe('REJECTED');
    expect(text()).toContain('Rejected');
  });
});
