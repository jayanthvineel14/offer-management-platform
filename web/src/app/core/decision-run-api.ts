import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, exhaustMap, takeWhile, timer } from 'rxjs';

import {
  DecisionRun,
  DecisionRunRequest,
  DecisionRunSummary,
  RUN_POLL_MS,
  isRunInFlight,
} from './decision-run-models';

/** HTTP client for decision runs in offer-service. */
@Injectable({ providedIn: 'root' })
export class DecisionRunApi {
  private readonly http = inject(HttpClient);
  private readonly base = '/api/v1/decision-runs';

  list(limit = 20): Observable<DecisionRunSummary[]> {
    return this.http.get<DecisionRunSummary[]>(this.base, {
      params: new HttpParams().set('limit', limit),
    });
  }

  get(id: string): Observable<DecisionRun> {
    return this.http.get<DecisionRun>(`${this.base}/${id}`);
  }

  /**
   * Re-reads a run every intervalMs, starting one interval from now, until it
   * is no longer in flight. Emits every read, including the settled one; a
   * slow response is never overlapped by the next read.
   */
  follow(id: string, intervalMs = RUN_POLL_MS): Observable<DecisionRun> {
    return timer(intervalMs, intervalMs).pipe(
      exhaustMap(() => this.get(id)),
      takeWhile((run) => isRunInFlight(run.status), true),
    );
  }

  create(request: DecisionRunRequest): Observable<DecisionRun> {
    return this.http.post<DecisionRun>(this.base, request);
  }

  approveDelivery(id: string): Observable<DecisionRun> {
    return this.http.post<DecisionRun>(`${this.base}/${id}/approve-delivery`, null);
  }

  cancel(id: string): Observable<DecisionRun> {
    return this.http.post<DecisionRun>(`${this.base}/${id}/cancel`, null);
  }
}
