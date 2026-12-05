import { HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';

import { UserContext } from './user-context';

/**
 * Adds a fresh X-Request-Id and the acting user to calls to our own API.
 * offer-service logs the request id and stores it with outbox events, so one
 * id follows a publish from the browser to the relay.
 */
export const requestContextInterceptor: HttpInterceptorFn = (req, next) => {
  if (!req.url.startsWith('/api/')) {
    return next(req);
  }
  const setHeaders: Record<string, string> = { 'X-Request-Id': newRequestId() };
  const user = inject(UserContext).currentUser();
  if (user) {
    setHeaders['X-User'] = user;
  }
  return next(req.clone({ setHeaders }));
};

/** RFC 4122 version 4 id. Falls back to getRandomValues where randomUUID is unavailable (plain HTTP). */
export function newRequestId(): string {
  if (typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}
