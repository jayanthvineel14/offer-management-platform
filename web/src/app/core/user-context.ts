import { Injectable, signal } from '@angular/core';

/**
 * The demo has no login. A maker and a checker are enough to show the
 * maker-checker rule, so the header lets you switch between them.
 */
@Injectable({ providedIn: 'root' })
export class UserContext {
  readonly users: readonly string[] = ['alice.analyst', 'bob.approver'];
  readonly currentUser = signal<string>(this.users[0]);

  switchTo(user: string): void {
    if (this.users.includes(user)) {
      this.currentUser.set(user);
    }
  }
}
