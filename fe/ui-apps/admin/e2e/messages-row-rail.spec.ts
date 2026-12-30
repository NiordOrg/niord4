import { expect, Locator, Page, test } from '@playwright/test';

// The left rail of a message row, looked at as pixels in all three browser engines. A row's rail
// is a shadow, and WebKit (Safari) paints none on a table row while it reports the same computed
// style as the others, so only the painted edge tells whether the reader sees a rail.
//
// Run with `npx playwright test messages-row-rail.spec.ts` while a dev server is up at
// http://localhost:4200 (npm start). The search endpoint is mocked, so no backend is needed.

const ENGINES = ['chromium', 'firefox', 'webkit'] as const;
const RAIL_WIDTH = 3;

type Rgb = readonly number[];

async function mockSearch(page: Page): Promise<void> {
  const message = (id: string, followUpDate?: number) => ({
    id,
    shortId: `NW-${id}-25`,
    mainType: 'NW',
    status: 'PUBLISHED',
    descs: [{ lang: 'en', title: `Row ${id}` }],
    ...(followUpDate === undefined ? {} : { followUpDate }),
  });
  await page.route('**/messages/search*', (route) =>
    route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({
        data: [message('overdue', Date.UTC(2020, 0, 1)), message('plain')],
        total: 2,
      }),
    }),
  );
}

/** The colours painted at the row's left edge, halfway down: the rail and the pixel after it. */
async function paintedEdge(row: Locator): Promise<Rgb[]> {
  const page = row.page();
  const box = await row.boundingBox();
  if (!box) throw new Error('The row is not on the page');
  const png = await page.screenshot({
    clip: {
      x: Math.round(box.x),
      y: Math.round(box.y + box.height / 2),
      width: RAIL_WIDTH + 1,
      height: 1,
    },
  });
  return page.evaluate(async (base64) => {
    const image = new Image();
    image.src = `data:image/png;base64,${base64}`;
    await image.decode();
    const canvas = document.createElement('canvas');
    canvas.width = image.width;
    canvas.height = 1;
    const context = canvas.getContext('2d')!;
    context.drawImage(image, 0, 0);
    return Array.from({ length: image.width }, (_, x) =>
      Array.from(context.getImageData(x, 0, 1, 1).data.slice(0, 3)),
    );
  }, png.toString('base64'));
}

/** The colour a design token paints on this page. */
function tokenColour(page: Page, token: string): Promise<Rgb> {
  return page.evaluate((name) => {
    const context = document.createElement('canvas').getContext('2d')!;
    context.fillStyle = getComputedStyle(document.documentElement).getPropertyValue(name).trim();
    context.fillRect(0, 0, 1, 1);
    return Array.from(context.getImageData(0, 0, 1, 1).data.slice(0, 3));
  }, token);
}

function sameColour(a: Rgb, b: Rgb): boolean {
  return a.every((channel, i) => Math.abs(channel - b[i]) <= 3);
}

/** How many of the row's first pixels wear the token's colour. */
async function railWidth(row: Locator, token: string): Promise<number> {
  const colour = await tokenColour(row.page(), token);
  return (await paintedEdge(row)).filter((pixel) => sameColour(pixel, colour)).length;
}

for (const engine of ENGINES) {
  test(`the rails of overdue and selected rows are painted in ${engine}`, async ({
    playwright,
    baseURL,
  }) => {
    test.setTimeout(90_000);
    const browser = await playwright[engine].launch();
    try {
      const page = await browser.newPage({ baseURL, viewport: { width: 1440, height: 900 } });
      await mockSearch(page);

      for (const view of ['table', 'details']) {
        await page.goto(`/messages/${view}`);
        const row = (id: string) =>
          page.locator('.message-table tbody tr', { hasText: `Row ${id}` }).first();
        // Without a Keycloak the app gives up on the login check only after ten seconds.
        await expect(row('overdue')).toHaveClass(/row-attention/, { timeout: 20_000 });
        await page.mouse.move(0, 0);

        await expect
          .soft(async () => {
            expect(await railWidth(row('overdue'), '--niord-attention-rail')).toBe(RAIL_WIDTH);
          }, `the red rail of an overdue row, ${view} view`)
          .toPass({ timeout: 3000 });
        expect.soft(await railWidth(row('plain'), '--niord-attention-rail'), 'a plain row').toBe(0);

        const star = row('overdue').locator('app-message-selection-toggle label');
        await star.click();
        await expect(row('overdue')).toHaveClass(/row-selected/);
        await page.mouse.move(0, 0);
        await expect
          .soft(async () => {
            expect(await railWidth(row('overdue'), '--niord-accent')).toBe(RAIL_WIDTH);
          }, `the accent rail of a selected row, ${view} view`)
          .toPass({ timeout: 3000 });
        // Left as it was found: the selection outlives the view.
        await star.click();
        await expect(row('overdue')).not.toHaveClass(/row-selected/);
      }
    } finally {
      await browser.close();
    }
  });
}
