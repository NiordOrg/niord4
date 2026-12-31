import { httpResource } from '@angular/common/http';
import {
  Component,
  computed,
  effect,
  inject,
  input,
  linkedSignal,
  model,
  output,
  signal,
  untracked,
  viewChild,
} from '@angular/core';
import {
  CdkDrag,
  type CdkDragDrop,
  CdkDragHandle,
  CdkDropList,
  moveItemInArray,
} from '@angular/cdk/drag-drop';
import { FormValueControl } from '@angular/forms/signals';
import { TranslocoPipe } from '@jsverse/transloco';

import { APP_CONFIG } from '../../../../core/config/app-config.token';
import { Icon } from '../../../../shared/icons/icon';
import { ScriptResourcePickerPopover } from '../script-resource-picker-popover/script-resource-picker-popover';
import {
  type ScriptResource,
  ScriptResourceType,
} from '../../services/api/script-resources-api.service';

let noteSeq = 0;

/**
 * A path as the server looks it up: whatever its case, and a template's without one leading slash,
 * which FreeMarker drops. A script's path is looked up as it is written, so a slash before it is
 * not found.
 */
function lookupPath(path: string): string {
  const lower = path.toLowerCase();
  return lower.endsWith('.ftl') ? lower.replace(/^\//, '') : lower;
}

/**
 * Reusable script-resource PATH field — a Signal Forms `FormValueControl` consumed
 * by other admin sections. Two modes:
 *
 * - single (`[multiple]="false"`, the default): a string value — one path input with
 *   a pick-from-catalog button and a pencil deep-link to the resource editor.
 * - multiple: a `string[]` value — a reorderable list of path rows (keyboard move
 *   up/down), each with pick + deep-link, with a ≥1-row invariant.
 *
 * Validation lives in the consuming form's schema (Signal Forms controls don't
 * self-validate); a consumer typically applies `required` + a path `pattern`.
 * `[pathPattern]` narrows the pick-from-catalog popover to a single type (e.g.
 * Reports pass `.+\.(ftl|FTL)` → FM only); the pencil deep-link opens
 * `/sysadmin/script-resources?path=…` in a new tab, where the path is looked up,
 * never created (a query param, not a path segment, so slash-containing resource
 * paths survive the SPA-fallback server).
 *
 * A path that no template or script has is said under its input. It is a word and not a refusal,
 * so the value stays valid: what uses a template may be set up before the template is made.
 */
@Component({
  selector: 'app-script-resources-field',
  imports: [Icon, ScriptResourcePickerPopover, CdkDropList, CdkDrag, CdkDragHandle, TranslocoPipe],
  templateUrl: './script-resources-field.html',
  styles: `
    .cdk-drag-placeholder {
      opacity: 0.4;
    }
  `,
  host: { class: 'block', '(window:focus)': 'lookAgain()' },
})
export class ScriptResourcesField implements FormValueControl<string | readonly string[]> {
  readonly multiple = input(false);
  // Not named `pattern`: Signal Forms' [formField] reflects the field's `pattern`
  // constraint (readonly RegExp[]) onto a same-named control input, clashing with
  // this string input.
  readonly pathPattern = input('.+\\.(ftl|FTL|js|JS)');
  readonly pathsChanged = output<void>();

  /** Two-way bound by `[formField]`, or `[value]`/`(valueChange)`. */
  readonly value = model<string | readonly string[]>('');
  /** Set by the form when the field is disabled. */
  readonly disabled = input(false);
  /** Emitted on blur for Signal Forms touched-tracking. */
  readonly touch = output<void>();

  protected readonly single = signal('');
  protected readonly paths = signal<readonly string[]>(['']);

  protected readonly picker = viewChild.required(ScriptResourcePickerPopover);

  /** Which control the next pick writes to: the single value or a multiple-mode row index. */
  private pickTarget: 'single' | number = 'single';
  /** Last value written to/from the model — guards the sync effect against the emit() echo. */
  private lastSynced: string | readonly string[] = '';

  constructor() {
    // Push an external value write (form/`[value]`) into the internal single/paths state.
    // The guard skips the echo from emit(), which sets `value` from single/paths.
    effect(() => {
      const v = this.value();
      const multiple = this.multiple();
      untracked(() => {
        if (v === this.lastSynced) {
          return;
        }
        this.lastSynced = v;
        if (multiple) {
          const array = Array.isArray(v) ? [...v] : [];
          this.paths.set(array.length > 0 ? array : ['']);
        } else {
          this.single.set(typeof v === 'string' ? v : '');
        }
      });
    });
  }

  /** Prefix of the note under a path, which the input is described by. */
  protected readonly noteId = `app-script-resources-field-note-${noteSeq++}`;

  // Asked for once there is a path to look for, and kept while the field is on screen: clearing
  // the last path and typing another does not ask again.
  private readonly catalogWanted = linkedSignal<boolean, boolean>({
    source: () => this.enteredPaths().some((path) => path.trim() !== ''),
    computation: (hasPath, previous) => hasPath || (previous?.value ?? false),
  });
  private readonly catalogUrl = `${inject(APP_CONFIG).apiBaseUrl}/script-resources/all`;
  private readonly catalog = httpResource<readonly Pick<ScriptResource, 'path'>[]>(() =>
    this.catalogWanted() ? this.catalogUrl : undefined,
  );
  private readonly knownPaths = computed(() =>
    this.catalog.hasValue()
      ? new Set(this.catalog.value().map((resource) => lookupPath(resource.path ?? '')))
      : undefined,
  );

  /** Picked here: the picker reads a list of its own, which may be newer than the catalog. */
  private readonly pickedPaths = signal<ReadonlySet<string>>(new Set());

  private enteredPaths(): readonly string[] {
    return this.multiple() ? this.paths() : [this.single()];
  }

  /** Says nothing without the catalog. */
  protected isUnknown(path: string): boolean {
    const known = this.knownPaths();
    const wanted = lookupPath(path);
    return (
      known !== undefined &&
      path.trim() !== '' &&
      !known.has(wanted) &&
      !this.pickedPaths().has(wanted)
    );
  }

  /**
   * Reads the catalog again when it lacks an entered path: the template may have been made since,
   * typically in the tab the pencil opens. Asked when an entry is finished and when the window
   * gets the focus back, not at each keystroke, as the answer carries every script's text.
   */
  protected lookAgain(): void {
    if (this.enteredPaths().some((path) => this.isUnknown(path))) {
      this.catalog.reload();
    }
  }

  /** Snapshot of the paths for the template (iteration + length checks). */
  protected readonly pathRows = computed(() => [...this.paths()]);

  // ── Single mode ───────────────────────────────────────────────────────
  protected onSingleInput(value: string): void {
    this.single.set(value);
    this.emit();
  }

  // ── Multiple mode ─────────────────────────────────────────────────────
  protected onPathInput(index: number, value: string): void {
    this.paths.update((paths) => paths.map((path, i) => (i === index ? value : path)));
    this.emit();
  }

  protected addPath(): void {
    this.paths.update((paths) => [...paths, '']);
    this.emit();
  }

  protected removePath(index: number): void {
    this.paths.update((paths) => {
      const next = paths.filter((_, i) => i !== index);
      return next.length > 0 ? next : ['']; // ≥1-row invariant
    });
    this.emit();
  }

  protected moveUp(index: number): void {
    if (index <= 0) {
      return;
    }
    this.swap(index, index - 1);
  }

  protected moveDown(index: number): void {
    if (index >= this.paths().length - 1) {
      return;
    }
    this.swap(index, index + 1);
  }

  private swap(a: number, b: number): void {
    this.paths.update((paths) => {
      const next = [...paths];
      [next[a], next[b]] = [next[b], next[a]];
      return next;
    });
    this.emit();
  }

  /** Drag-reorder a path row (the grip handle); the move-up/down buttons remain the keyboard path. */
  protected onDrop(event: CdkDragDrop<unknown>): void {
    if (event.previousIndex === event.currentIndex) {
      return;
    }
    this.paths.update((paths) => {
      const next = [...paths];
      moveItemInArray(next, event.previousIndex, event.currentIndex);
      return next;
    });
    this.emit();
  }

  // ── Picker + deep-link ────────────────────────────────────────────────
  protected openPickerForSingle(event: Event): void {
    this.pickTarget = 'single';
    this.picker().open(event.currentTarget as HTMLElement, this.pickerType());
  }

  protected openPickerForRow(index: number, event: Event): void {
    this.pickTarget = index;
    this.picker().open(event.currentTarget as HTMLElement, this.pickerType());
  }

  protected onPicked(path: string): void {
    this.pickedPaths.update((picked) => new Set(picked).add(lookupPath(path)));
    if (this.pickTarget === 'single') {
      this.onSingleInput(path);
    } else {
      this.onPathInput(this.pickTarget, path);
    }
  }

  /**
   * Deep-link to the resource editor, which looks the path up and never creates it;
   * the path rides a query param (it contains slashes).
   */
  protected deepLink(path: string): string {
    return `/sysadmin/script-resources?path=${encodeURIComponent(path)}`;
  }

  /** Narrow the picker to a single type when the pattern restricts to one extension. */
  private pickerType(): ScriptResourceType | undefined {
    const pattern = this.pathPattern().toLowerCase();
    const ftl = pattern.includes('ftl');
    const js = pattern.includes('js');
    if (ftl && !js) {
      return 'FM';
    }
    if (js && !ftl) {
      return 'JS';
    }
    // Single mode defaults to the FM catalog; multiple stays unfiltered.
    return this.multiple() ? undefined : 'FM';
  }

  private emit(): void {
    const next = this.multiple() ? this.paths() : this.single();
    this.lastSynced = next;
    this.value.set(next);
    this.touch.emit();
    this.pathsChanged.emit();
  }
}
