import { Component, inject } from '@angular/core';
import { AppConfigService } from '../../../core/services/app-config.service';

/**
 * The words that say a deployment's data is test data: the backend's test-data label, the one its
 * titles, mails and PDFs carry. They are fixed English on a page in every language, as the
 * backend's are, so they are not a key of the bundles.
 */
export const TEST_DATA_WORDS = 'TEST DATA - NOT FOR NAVIGATION';

/**
 * Enough rows, and enough copies in each, to cover the map's box at any rotation: the sheet they
 * are laid out on is 160 % of the box's longer side, past the box's diagonal, and one row is
 * longer than the sheet at every font size the clamp allows.
 */
const ROWS = Array.from({ length: 20 }, (_, index) => index);
const COPIES = Array.from({ length: 6 }, (_, index) => index);

/**
 * The mark a map of a deployment that is not production carries: its data is test data, which a
 * mariner must not navigate by. Large diagonal words, repeated across the whole map, so no zoom,
 * pan or crop of it shows a chart without them.
 *
 * It lies over the map's box, never inside the map: OpenLayers neither draws nor knows it. Its
 * words are sized by that box, not by the viewport, so their size follows the map they lie over,
 * a dialog's small map as well as one as large as the screen. It takes no clicks, and a screen
 * reader never meets it: where the site's layout is present, its ribbon and the titles the
 * backend labels say so in the reading order, and a host without them (the teaser) gives these
 * words to assistive technology itself. Its host places it under the map's controls, its credit
 * line and the panels beside it, which stay readable and operable above it.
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
                <span>{{ words }}</span>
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
       host lays above that; transparent enough that the chart stays readable through it. The
       box is the container the words are sized by. */
    .watermark {
      position: absolute;
      inset: 0;
      z-index: 1;
      container-type: size;
      overflow: hidden;
      pointer-events: none;
      user-select: none;
      opacity: 0.35;
      color: var(--color-danger, #dc2626);
      font-weight: 700;
      line-height: 1;
      white-space: nowrap;
    }

    /* Sized by the map's box. The rows keep a gap of their own, so where the smallest font the
       clamp allows wins in a small box they do not close up; the sheet is clipped by the box.
       The edge is set here, where it scales with the words' font size. */
    .sheet {
      /* A white edge, so the words read over a dark tile as well as a light one. */
      text-shadow:
        0 0 0.08em #fff,
        0 0 0.08em #fff;
      position: absolute;
      top: 50%;
      left: 50%;
      width: 160cqmax;
      height: 160cqmax;
      translate: -50% -50%;
      rotate: -30deg;
      display: flex;
      flex-direction: column;
      justify-content: space-around;
      row-gap: 1.5em;
      font-size: clamp(1.25rem, 2.5cqmax, 4rem);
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
      }

      .sheet {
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
        -webkit-print-color-adjust: exact;
        print-color-adjust: exact;
      }

      .sheet {
        text-shadow: none !important;
      }
    }
  `,
})
export class TestDataWatermark {
  private readonly appConfig = inject(AppConfigService);

  protected readonly rows = ROWS;
  protected readonly copies = COPIES;

  /** Shown exactly while the deployment is not production, as the ribbon is. */
  readonly shown = this.appConfig.nonProduction;

  /** The same English words on a page in every language. */
  protected readonly words = TEST_DATA_WORDS;
}
