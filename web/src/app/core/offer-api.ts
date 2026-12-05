import { HttpClient, HttpHeaders, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import {
  ChannelLimit,
  Offer,
  OfferRequest,
  OfferSummary,
  OverlapQuery,
  OverlapResult,
  Product,
  PublishResponse,
} from './models';

/** HTTP client for offer-service. Mutations carry X-User via the request context interceptor. */
@Injectable({ providedIn: 'root' })
export class OfferApi {
  private readonly http = inject(HttpClient);
  private readonly base = '/api/v1';

  products(): Observable<Product[]> {
    return this.http.get<Product[]>(`${this.base}/products`);
  }

  channels(): Observable<ChannelLimit[]> {
    return this.http.get<ChannelLimit[]>(`${this.base}/channels`);
  }

  list(): Observable<OfferSummary[]> {
    return this.http.get<OfferSummary[]>(`${this.base}/offers`);
  }

  get(id: string): Observable<Offer> {
    return this.http.get<Offer>(`${this.base}/offers/${id}`);
  }

  create(request: OfferRequest): Observable<Offer> {
    return this.http.post<Offer>(`${this.base}/offers`, request);
  }

  /** Sends If-Match when the edited version is known, so a concurrent edit fails with 412. */
  update(id: string, request: OfferRequest, version: number | null): Observable<Offer> {
    const headers = version === null ? undefined : new HttpHeaders({ 'If-Match': etag(version) });
    return this.http.put<Offer>(`${this.base}/offers/${id}`, request, { headers });
  }

  submit(id: string): Observable<Offer> {
    return this.http.post<Offer>(`${this.base}/offers/${id}/submit`, null);
  }

  approve(id: string): Observable<Offer> {
    return this.http.post<Offer>(`${this.base}/offers/${id}/approve`, null);
  }

  /** Publishes exactly the version the user reviewed. */
  publish(id: string, version: number): Observable<PublishResponse> {
    const headers = new HttpHeaders({ 'If-Match': etag(version) });
    return this.http.post<PublishResponse>(`${this.base}/offers/${id}/publish`, null, { headers });
  }

  checkOverlap(query: OverlapQuery): Observable<OverlapResult> {
    let params = new HttpParams()
      .set('productCode', query.productCode)
      .set('startDate', query.startDate)
      .set('endDate', query.endDate);
    if (query.excludeOfferId) {
      params = params.set('excludeOfferId', query.excludeOfferId);
    }
    return this.http.get<OverlapResult>(`${this.base}/offers/overlaps`, { params });
  }
}

export function etag(version: number): string {
  return `"${version}"`;
}
