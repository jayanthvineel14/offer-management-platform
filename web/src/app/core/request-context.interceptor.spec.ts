import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';

import { newRequestId, requestContextInterceptor } from './request-context.interceptor';
import { UserContext } from './user-context';

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

describe('requestContextInterceptor', () => {
  let http: HttpClient;
  let controller: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([requestContextInterceptor])),
        provideHttpClientTesting(),
      ],
    });
    http = TestBed.inject(HttpClient);
    controller = TestBed.inject(HttpTestingController);
  });

  afterEach(() => controller.verify());

  it('adds the acting user and a request id to API calls', () => {
    http.get('/api/v1/offers').subscribe();
    const request = controller.expectOne('/api/v1/offers').request;
    expect(request.headers.get('X-User')).toBe('alice.analyst');
    expect(request.headers.get('X-Request-Id')).toMatch(UUID);
  });

  it('uses a new request id for every call', () => {
    http.get('/api/v1/offers').subscribe();
    http.get('/api/v1/products').subscribe();
    const first = controller.expectOne('/api/v1/offers').request.headers.get('X-Request-Id');
    const second = controller.expectOne('/api/v1/products').request.headers.get('X-Request-Id');
    expect(first).not.toBe(second);
  });

  it('follows the user switcher', () => {
    TestBed.inject(UserContext).switchTo('bob.approver');
    http.post('/api/v1/offers/1/approve', null).subscribe();
    expect(controller.expectOne('/api/v1/offers/1/approve').request.headers.get('X-User')).toBe(
      'bob.approver',
    );
  });

  it('leaves requests to other hosts untouched', () => {
    http.get('https://cdn.example.com/logo.svg').subscribe();
    const request = controller.expectOne('https://cdn.example.com/logo.svg').request;
    expect(request.headers.has('X-User')).toBe(false);
    expect(request.headers.has('X-Request-Id')).toBe(false);
  });
});

describe('newRequestId', () => {
  it('produces version 4 UUIDs', () => {
    expect(newRequestId()).toMatch(UUID);
  });

  it('falls back to getRandomValues when randomUUID is missing', () => {
    Object.defineProperty(crypto, 'randomUUID', { value: undefined, configurable: true });
    try {
      expect(newRequestId()).toMatch(UUID);
    } finally {
      Reflect.deleteProperty(crypto, 'randomUUID');
    }
    expect(typeof crypto.randomUUID).toBe('function');
  });
});
