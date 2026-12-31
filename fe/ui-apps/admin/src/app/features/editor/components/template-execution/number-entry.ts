import { computed, Directive, input, output, signal } from '@angular/core';

/** The number as the field shows it; empty for no number. */
function textOf(value: unknown): string {
  return typeof value === 'number' || typeof value === 'string' ? String(value) : '';
}

/**
 * A number field that reports what is typed while it is typed. The value comes back to the field as
 * a number, and "1.0" would come back as "1" and a lone "-" as nothing, so the field is not written
 * to between the first key and the moment it is left. What is half typed and no number yet is
 * reported as no value.
 */
@Directive({
  selector: 'input[appNumberEntry]',
  host: {
    '[value]': 'shown()',
    '(input)': 'typed($any($event.target).value)',
    '(change)': 'left()',
    '(blur)': 'left()',
  },
})
export class NumberEntry {
  readonly appNumberEntry = input<unknown>();
  readonly numberChange = output<number | undefined>();

  /** What the field was last given, held while the user types in it. */
  private readonly held = signal<string | undefined>(undefined);
  protected readonly shown = computed(() => this.held() ?? textOf(this.appNumberEntry()));

  protected typed(raw: string): void {
    this.held.set(this.shown());
    this.numberChange.emit(raw === '' ? undefined : Number(raw));
  }

  protected left(): void {
    this.held.set(undefined);
  }
}
