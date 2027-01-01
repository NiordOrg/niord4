import { finalize, type Observable } from 'rxjs';

/**
 * Keeps an editor alive until the save it sent is answered.
 *
 * The host destroys an editor once its drawer is off screen, and a destroyed component tells nobody that its
 * save went through. The host would go on showing the old values over a change that was stored, and refuse
 * the next save as somebody else's. So the word that the drawer is gone waits for the answer.
 */
export class UnansweredSaves {
  /** More than one where another record was opened over the first one's save. */
  private count = 0;
  private hidden = false;

  /** @param leave tells the host that the editor may be destroyed */
  constructor(private readonly leave: () => void) {}

  /** The drawer is off screen. */
  drawerHidden(): void {
    this.hidden = true;
    this.leaveWhenDone();
  }

  /** A record was opened, so the drawer is in use again. */
  drawerOpened(): void {
    this.hidden = false;
  }

  /** The same write, counted until it is answered or refused. */
  track<T>(write: Observable<T>): Observable<T> {
    this.count++;
    return write.pipe(
      finalize(() => {
        this.count--;
        this.leaveWhenDone();
      }),
    );
  }

  private leaveWhenDone(): void {
    if (this.hidden && this.count === 0) {
      this.hidden = false;
      this.leave();
    }
  }
}
