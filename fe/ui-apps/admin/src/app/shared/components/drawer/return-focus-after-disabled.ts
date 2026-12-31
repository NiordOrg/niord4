/** `focusVisible` (Chromium/Firefox) is not yet in TypeScript's FocusOptions. */
interface FocusVisibleOptions extends FocusOptions {
  focusVisible?: boolean;
}

/**
 * Gives a control in `pane` its focus back when it was disabled while it held it and is enabled
 * again, as a Save button is while its save runs and after the save was refused. The browser gives
 * the focus of a disabled control to the page, so the next Tab or Enter would start from there. A
 * focus the person has moved elsewhere meanwhile stays, and nothing is done while `active` is false.
 *
 * Returns what ends it.
 */
export function returnFocusAfterDisabled(pane: HTMLElement, active: () => boolean): () => void {
  let last: { readonly control: HTMLElement; readonly ring: boolean } | undefined;
  let dropped = false;

  const holds = (control: HTMLElement, ring: boolean): void => {
    last = { control, ring };
    dropped = false;
  };
  const onFocusIn = (event: FocusEvent): void => {
    if (event.target instanceof HTMLElement) {
      holds(event.target, event.target.matches(':focus-visible'));
    }
  };
  // Safari gives a button pressed with the mouse no focus, though it is where the person is.
  const onClick = (event: MouseEvent): void => {
    if (event.detail === 0 || !(event.target instanceof Element)) return;
    const button = event.target.closest('button');
    if (button && pane.contains(button)) holds(button, false);
  };
  const onDisabledChange = (): void => {
    if (!last) return;
    const { control, ring } = last;
    if (control.matches(':disabled')) {
      dropped = true;
      return;
    }
    if (!dropped) return;
    dropped = false;
    const focused = document.activeElement;
    if (active() && control.isConnected && (!focused || focused === document.body)) {
      const options: FocusVisibleOptions = { focusVisible: ring };
      control.focus(options);
    }
  };

  pane.addEventListener('focusin', onFocusIn);
  pane.addEventListener('click', onClick, { capture: true });
  const observer = new MutationObserver(onDisabledChange);
  observer.observe(pane, { subtree: true, attributes: true, attributeFilter: ['disabled'] });
  return () => {
    pane.removeEventListener('focusin', onFocusIn);
    pane.removeEventListener('click', onClick, { capture: true });
    observer.disconnect();
  };
}
