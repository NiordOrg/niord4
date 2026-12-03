import { Component, computed, inject } from '@angular/core';
import { translateSignal } from '@jsverse/transloco';
import { AppConfigService } from '../../../core/services/app-config.service';

const TEST_DATA_WATERMARK = 'TEST_DATA_WATERMARK';

/** The English words, which a page shows while its bundle has not arrived. */
const ENGLISH_WORDS = 'TEST DATA - NOT FOR NAVIGATION';

/**
 * Enough rows, and enough copies in each, to cover a map as large as the viewport at any
 * rotation: the sheet they are laid out on is 160 % of the viewport's longer side, past the
 * viewport's diagonal, and one row is longer than the sheet at every font size the clamp allows.
 */
const ROWS = Array.from({ length: 20 }, (_, index) => index);
const COPIES = Array.from({ length: 6 }, (_, index) => index);

/**
 * The mark a map of a deployment that is not production carries: its data is test data, which a
 * mariner must not navigate by. Large diagonal words, repeated across the whole map, so no zoom,
 * pan or crop of it shows a chart without them.
 *
 * It lies over the map's box, never inside the map: OpenLayers neither draws nor knows it. It
 * takes no clicks, and a screen reader never meets it, because the site's ribbon and the titles
 * the backend labels already say so in the reading order. Its host places it under the map's
 * controls, its credit line and the panels beside it, which stay readable and operable above it.
 */
@Component({
  selector: 'app-test-data-watermark',
  template: `
    @if (shown()) {
      <div class="watermark" aria-hidden="true">
        <div class="sheet">
          @for (row of rows; track row) {
            <p class="row">
              @for (copy of copies; track copy) {
                <span>{{ words() }}</span>
              }
            </p>
          }
        </div>
      </div>
    }
  `,
  styles: `
    :host {
      display: contents;
    }

    /* The map's box, and nothing outside it. Above the map's own drawing and under everything its
       host lays above that; transparent enough that the chart stays readable through it. */
    .watermark {
      position: absolute;
      inset: 0;
      z-index: 1;
      overflow: hidden;
      pointer-events: none;
      user-select: none;
      opacity: 0.35;
      color: var(--color-danger, #dc2626);
      /* A white edge, so the words read over a dark tile as well as a light one. */
      text-shadow:
        0 0 0.08em #fff,
        0 0 0.08em #fff;
      font-size: clamp(1.25rem, 2.5vmax, 4rem);
      font-weight: 700;
      line-height: 1;
      white-space: nowrap;
    }

    .sheet {
      position: absolute;
      top: 50%;
      left: 50%;
      width: 160vmax;
      height: 160vmax;
      translate: -50% -50%;
      rotate: -30deg;
      display: flex;
      flex-direction: column;
      justify-content: space-around;
    }

    .row {
      margin: 0;
      display: flex;
      justify-content: center;
      gap: 2em;
    }

    /* Every other row is shifted by half a copy, so the words do not line up in columns with
       gaps between them. */
    .row:nth-child(even) {
      padding-left: 10em;
    }

    /* A forced-colours theme would take the colour and the edge away; the words take the
       theme's own text colour on its own background instead. */
    @media (forced-colors: active) {
      .watermark {
        forced-color-adjust: none;
        opacity: 0.5;
        color: CanvasText;
        text-shadow:
          0 0 0.08em Canvas,
          0 0 0.08em Canvas;
      }
    }

    /* A printed map carries it too, in the black the site prints its text in. */
    @media print {
      .watermark {
        display: block !important;
        opacity: 0.3 !important;
        color: #000 !important;
        text-shadow: none !important;
        -webkit-print-color-adjust: exact;
        print-color-adjust: exact;
      }
    }
  `,
})
export class TestDataWatermark {
  private readonly appConfig = inject(AppConfigService);
  private readonly translated = translateSignal(TEST_DATA_WATERMARK);

  protected readonly rows = ROWS;
  protected readonly copies = COPIES;

  /** Shown exactly while the deployment is not production, as the ribbon is. */
  readonly shown = this.appConfig.nonProduction;

  /** The bundle's words, or the English ones while the bundle has not arrived. */
  readonly words = computed(() => {
    const words = this.translated();
    return words && words !== TEST_DATA_WATERMARK ? words : ENGLISH_WORDS;
  });
}
