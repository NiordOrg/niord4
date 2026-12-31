import {
  afterRenderEffect,
  Component,
  effect,
  ElementRef,
  inject,
  signal,
  viewChild,
} from '@angular/core';
import { TranslocoPipe } from '@jsverse/transloco';

import { followMapHover } from '@niord/map/map-hover';
import { MapShellService } from '@niord/map/map-shell.service';
import { Message } from '../../../../core/models/message.model';
import { MessageIdBadgeComponent } from '../message-id-badge/message-id-badge.component';
import { LanguageFlag } from '../../../../shared/components/language-flag/language-flag';
import { ContentLang } from '../../../../shared/directives/content-lang';

interface TooltipState {
  readonly messages: readonly Message[];
  readonly more: number;
  /** Where the pointer rests, in the map's pixels. */
  readonly pointer: readonly [number, number];
}

/** What a hover names before the reader has to click to see the rest. */
const MAX_TOOLTIP_MESSAGES = 3;
/** Clear of the cursor, so the pointer never covers a badge: the arrow hangs below its tip. */
const OFFSET_ABOVE = 15;
const OFFSET_BELOW = 24;
/** What is left free between the box and the edge of the map. */
const EDGE = 4;

/**
 * The top left corner of the box, inside the map: above the pointer and centred on it, below it
 * where there is no room above. Where neither side has room it stands on the side with more, its
 * top always on the map, because the first message named is the one a click opens.
 */
function placeBox(
  [x, y]: readonly [number, number],
  [width, height]: readonly [number, number],
  [mapWidth, mapHeight]: readonly number[],
): readonly [number, number] {
  const within = (start: number, size: number, room: number) =>
    Math.round(Math.max(EDGE, Math.min(start, room - size - EDGE)));
  const above = y - OFFSET_ABOVE - height;
  const below = y + OFFSET_BELOW;
  const fitsAbove = above >= EDGE;
  const fitsBelow = below + height <= mapHeight - EDGE;
  const top = fitsAbove || (!fitsBelow && y > mapHeight / 2) ? above : below;
  return [within(x - width / 2, width, mapWidth), within(top, height, mapHeight)];
}

/**
 * What a pointer resting on the map says about the messages under it. The rows are a template
 * rather than a string of HTML: the badges are the same component the lists render, and
 * nothing here has to be trusted into the DOM.
 *
 * The kit decides when a hover is resolved — at a bounded rate, always including the place the
 * pointer comes to rest — and when it ends: the pointer leaving the map or dragging it.
 */
@Component({
  selector: 'app-message-map-tooltip',
  imports: [MessageIdBadgeComponent, TranslocoPipe, ContentLang, LanguageFlag],
  template: `
    @let s = state();
    @if (s) {
      <!-- Over the panel of messages without a position (z-30), under the filter bar (z-40). -->
      <div
        #box
        class="pointer-events-none absolute top-0 left-0 z-35 max-w-xs rounded border border-surface-200 bg-surface-0/95 p-2 text-xs shadow-niord-lg"
      >
        @for (msg of s.messages; track msg.id) {
          <div class="flex items-center gap-1 py-1 not-last:border-b not-last:border-surface-200">
            <!-- The number stays on one line; a long title wraps beside it. -->
            <app-message-id-badge [msg]="msg" class="shrink-0 whitespace-nowrap" />
            @if (msg.descs?.[0]; as desc) {
              @if (desc.title) {
                <strong class="min-w-0 break-words" [appContentLang]="desc.lang">{{
                  desc.title
                }}</strong>
                <app-language-flag [lang]="desc.lang" />
              }
            }
          </div>
        }
        @if (s.more > 0) {
          <div
            class="flex items-center justify-center gap-1 py-1 not-last:border-b not-last:border-surface-200"
          >
            {{ 'MORE_MSGS' | transloco: { messageNo: s.more } }}
          </div>
        }
      </div>
    }
  `,
})
export class MessageMapTooltip {
  private readonly shell = inject(MapShellService);

  readonly state = signal<TooltipState | undefined>(undefined);

  private readonly box = viewChild<ElementRef<HTMLElement>>('box');

  /** Pixel → the messages drawn there, deduplicated by whoever owns the features. */
  private resolver: ((pixel: [number, number]) => readonly Message[]) | undefined;

  constructor() {
    effect((onCleanup) => {
      const map = this.shell.map();
      if (!map) return;
      onCleanup(
        followMapHover(map, { hover: (pixel) => this.showAt(pixel), leave: () => this.hide() }),
      );
    });

    // How much room the box needs is known once its rows are rendered. It is moved by a transform
    // from the map's corner, so where it stands never changes how wide it is laid out.
    afterRenderEffect({
      earlyRead: () => {
        const pointer = this.state()?.pointer;
        const box = this.box()?.nativeElement;
        const mapSize = this.shell.map()?.getSize();
        if (!pointer || !box || !mapSize) return undefined;
        return { box, corner: placeBox(pointer, [box.offsetWidth, box.offsetHeight], mapSize) };
      },
      write: (placed) => {
        const at = placed();
        if (at) at.box.style.transform = `translate(${at.corner[0]}px, ${at.corner[1]}px)`;
      },
    });
  }

  setResolver(resolver: (pixel: [number, number]) => readonly Message[]): void {
    this.resolver = resolver;
  }

  hide(): void {
    this.state.set(undefined);
  }

  private showAt(pixel: [number, number]): void {
    if (!this.resolver) return;
    const messages = this.resolver(pixel);
    if (messages.length === 0) {
      this.hide();
      return;
    }
    this.state.set({
      messages: messages.slice(0, MAX_TOOLTIP_MESSAGES),
      more: Math.max(0, messages.length - MAX_TOOLTIP_MESSAGES),
      pointer: pixel,
    });
  }
}
