import { expect, test, type Locator, type Page } from '@playwright/test';

import { seedAuthenticatedSession } from './auth/inject-auth';

// Where a notice (a toast) lies when a drawer or a dialog is open: on top, clear of the buttons in
// the header, and without taking the focus. Only a browser can show it: the overlays lie in its top
// layer, stacked by the order they were shown.
//
// The spec needs the dev server and nothing behind it. The session is made up here and every
// request to the backend is answered here, so nothing is read or written.

const segment = (value: object) =>
  btoa(JSON.stringify(value)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');

const TOKEN = [
  segment({ alg: 'none' }),
  segment({
    preferred_username: 'e2e',
    name: 'E2E',
    resource_access: { 'niord-client-master': { roles: ['user', 'editor', 'admin'] } },
  }),
  'unsigned',
].join('.');

const DOMAIN = { domainId: 'niord-client-master', name: 'Master', active: true, timeZone: 'UTC' };

/** Opens New Chart with a chart ready to be saved; the save is refused once `refuse` is called. */
async function openChartDrawer(page: Page): Promise<{ drawer: Locator; refuse: () => void }> {
  let refuse: () => void = () => undefined;
  const refused = new Promise<void>((resolve) => (refuse = resolve));
  await page.route(/openstreetmap\.org|openseamap\.org|\/realms\//, (route) => route.abort());
  await page.route(
    (url) => url.pathname.startsWith('/rest/'),
    async (route) => {
      const path = new URL(route.request().url()).pathname;
      if (route.request().method() !== 'GET') {
        await refused;
        return route.fulfill({ status: 409, json: { status: 409, detail: 'Taken' } });
      }
      return route.fulfill({ json: path === '/rest/domains/all' ? [DOMAIN] : [] });
    },
  );
  await seedAuthenticatedSession(page, {
    accessToken: TOKEN,
    refreshToken: TOKEN,
    idToken: TOKEN,
    expiresIn: 3600,
    refreshExpiresIn: 3600,
    obtainedAtMs: Date.now(),
  });

  await page.goto('/admin/charts');
  await page.getByRole('button', { name: 'New Chart' }).click();
  const drawer = page.getByRole('dialog', { name: /Chart$/ });
  await drawer.getByLabel('Chart number').fill('e2e-1');
  return { drawer, refuse };
}

/** Whether the element, and nothing lying over it, is what a click on its middle reaches. */
const isOnTop = (target: Locator) =>
  target.evaluate((el) => {
    const box = el.getBoundingClientRect();
    const hit = document.elementFromPoint(box.x + box.width / 2, box.y + box.height / 2);
    return !!hit && el.contains(hit);
  });

const activeElementIsIn = (target: Locator) =>
  target.evaluate((el) => el.contains(document.activeElement));

test.describe('a notice over an open drawer or dialog', () => {
  test('lies above the drawer, clear of its buttons, and leaves the focus there', async ({
    page,
  }) => {
    const { drawer, refuse } = await openChartDrawer(page);
    const save = drawer.getByRole('button', { name: 'Save Chart' });
    refuse();
    await save.click();

    const notice = page.locator('.toast-error');
    await expect(notice).toBeVisible();
    await expect.poll(() => isOnTop(notice)).toBe(true);
    const close = drawer.getByRole('button', { name: 'Close', exact: true });
    expect(await isOnTop(close)).toBe(true);
    expect(await isOnTop(save)).toBe(true);
    expect(await isOnTop(drawer.getByRole('button', { name: 'Cancel' }))).toBe(true);

    // Typing goes on where it was, also when the notice is closed with the mouse.
    const name = drawer.getByLabel('Name', { exact: true });
    await name.click();
    await notice.getByRole('button').click();
    await expect(notice).toHaveCount(0);
    expect(await activeElementIsIn(drawer)).toBe(true);
    await page.keyboard.type('Still here');
    await expect(name).toHaveValue('Still here');
  });

  test('lies above a dialog that is open over the drawer', async ({ page }) => {
    const { drawer, refuse } = await openChartDrawer(page);
    await drawer.getByRole('button', { name: 'Save Chart' }).click();
    await page.keyboard.press('Escape');
    const confirm = page.getByRole('alertdialog');
    await expect(confirm).toBeVisible();

    refuse();
    const notice = page.locator('.toast-error');
    await expect(notice).toBeVisible();
    await expect.poll(() => isOnTop(notice)).toBe(true);
    expect(await activeElementIsIn(confirm)).toBe(true);
    await confirm.getByRole('button', { name: 'Yes', exact: true }).click();
    await expect(drawer).toBeHidden();
  });
});
