import { InputModalityDetector } from '@angular/cdk/a11y';
import { CdkMenuTrigger } from '@angular/cdk/menu';
import { DestroyRef, Directive, ElementRef, Renderer2, inject } from '@angular/core';

/**
 * Keeps a submenu open when its row is clicked with the mouse. CDK opens the submenu when the mouse
 * points at the row and toggles it on a click, so the click of somebody who points and clicks closed
 * what the pointing had just opened. Touch and keys open nothing by pointing, and keep CDK's toggle.
 */
@Directive({ selector: '[appKeepSubmenuOpen]' })
export class KeepSubmenuOpen {
  private readonly trigger = inject(CdkMenuTrigger);
  private readonly modality = inject(InputModalityDetector);

  constructor() {
    const row = inject<ElementRef<HTMLElement>>(ElementRef).nativeElement;
    // In the capture phase, so that it comes before CDK's own click handler on the same element.
    const unlisten = inject(Renderer2).listen(row, 'click', (event) => this.onClick(event), {
      capture: true,
    });
    inject(DestroyRef).onDestroy(unlisten);
  }

  private onClick(event: Event): void {
    if (this.modality.mostRecentModality !== 'mouse' || !this.trigger.isOpen()) {
      return;
    }
    event.stopImmediatePropagation();
    this.trigger.getMenu()?.focusFirstItem('mouse');
  }
}
