import { Observable, of } from 'rxjs';
import { TestScheduler } from 'rxjs/testing';

import { pollUntil } from './poll';

describe('pollUntil', () => {
  let scheduler: TestScheduler;

  beforeEach(() => {
    scheduler = new TestScheduler((actual, expected) => expect(actual).toEqual(expected));
  });

  it('polls on an interval and stops after the settled value', () => {
    scheduler.run(({ expectObservable }) => {
      const statuses = ['PUBLISHING', 'PUBLISHING', 'LIVE', 'LIVE'];
      let call = 0;
      const fetch = (): Observable<string> => of(statuses[call++]);

      const result = pollUntil(fetch, (s) => s !== 'PUBLISHING', 2000);

      expectObservable(result).toBe('a 1999ms b 1999ms (c|)', {
        a: 'PUBLISHING',
        b: 'PUBLISHING',
        c: 'LIVE',
      });
    });
  });

  it('skips ticks while a slow request is still running', () => {
    scheduler.run(({ cold, expectObservable }) => {
      let call = 0;
      const fetch = (): Observable<string> => {
        call++;
        return call === 1
          ? cold('3000ms (a|)', { a: 'PUBLISHING' })
          : cold('(b|)', { b: 'SYNC_FAILED' });
      };

      const result = pollUntil(fetch, (s) => s !== 'PUBLISHING', 2000);

      // The tick at 2000ms is ignored because the first call is still running.
      expectObservable(result).toBe('3000ms a 999ms (b|)', { a: 'PUBLISHING', b: 'SYNC_FAILED' });
    });
  });
});
