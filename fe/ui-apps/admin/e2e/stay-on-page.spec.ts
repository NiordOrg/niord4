import { expect, test, type Page, type Route } from '@playwright/test';

// The browser's own question before a page with unsaved changes is left, asked when another domain
// is chosen or on Logout. Staying changes nothing: the domain and the sign-in are as they were, and
// the changes can be saved. Leaving changes the domain, or signs out. Only a browser asks the
// question, and it tells the page nothing about the answer.
//
// The spec needs the dev server and nothing behind it: the backend and the sign-in service are
// answered here, so nothing is read or written. The sign-in goes through the real Keycloak adapter,
// since it is the adapter that leaves the page on Logout.

const segment = (value: object) =>
  btoa(JSON.stringify(value)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');

const NW = { domainId: 'e2e-nw', name: 'E2E Warnings', active: true, timeZone: 'UTC' };
const NM = { domainId: 'e2e-nm', name: 'E2E Notices', active: true, timeZone: 'UTC' };

const USER = 'Harbour Editor';

const token = (nonce: string) => {
  const now = Math.floor(Date.now() / 1000);
  return [
    segment({ alg: 'none' }),
    segment({
      sub: 'e2e',
      preferred_username: 'e2e',
      name: USER,
      nonce,
      iat: now,
      exp: now + 3600,
      resource_access: {
        [NW.domainId]: { roles: ['user', 'editor', 'admin'] },
        [NM.domainId]: { roles: ['user', 'editor', 'admin'] },
      },
    }),
    'unsigned',
  ].join('.');
};

/** What the page sent to save, as `<method> <domain> <signed in or not>`. */
type Saves = string[];

async function openChartWithChanges(page: Page): Promise<Saves> {
  const saves: Saves = [];
  let signedIn = true;
  let nonce = '';
  const html = (route: Route, body: string) =>
    route.fulfill({
      contentType: 'text/html',
      body,
    });

  await page.route(/openstreetmap\.org|openseamap\.org/, (route) => route.abort());
  await page.route(/\/realms\//, (route) => {
    const url = new URL(route.request().url());
    if (url.pathname.includes('3p-cookies')) {
      return html(route, `<script>parent.postMessage('supported', '*')</script>`);
    }
    if (url.pathname.endsWith('/token')) {
      const jwt = token(nonce);
      return route.fulfill({
        headers: {
          'Access-Control-Allow-Origin': route.request().headers()['origin'] ?? '*',
          'Access-Control-Allow-Credentials': 'true',
        },
        json: { access_token: jwt, refresh_token: jwt, id_token: jwt },
      });
    }
    if (url.pathname.endsWith('/logout')) {
      signedIn = false;
      return html(route, 'Signed out');
    }
    nonce = url.searchParams.get('nonce') ?? '';
    const answer = signedIn ? 'code=e2e' : 'error=login_required';
    const back = `${url.searchParams.get('redirect_uri')}#state=${url.searchParams.get('state')}&${answer}`;
    return route.fulfill({ status: 302, headers: { Location: back } });
  });
  await page.route(
    (url) => url.pathname.startsWith('/rest/'),
    (route) => {
      const request = route.request();
      if (request.method() !== 'GET') {
        const headers = request.headers();
        const who = headers['authorization'] ? 'signed in' : 'guest';
        saves.push(`${request.method()} ${headers['niorddomain']} ${who}`);
      }
      const path = new URL(request.url()).pathname;
      return route.fulfill({ json: path === '/rest/domains/all' ? [NW, NM] : [] });
    },
  );
  await page.addInitScript(() => {
    if (!localStorage.getItem('niord.language')) localStorage.setItem('niord.language', 'en');
  });

  await page.goto('/admin/charts?e2e=kept');
  await page.getByRole('button', { name: 'New Chart' }).click();
  const drawer = page.getByRole('dialog', { name: /Chart$/ });
  await drawer.getByLabel('Chart number').fill('e2e-1');
  return saves;
}

/** Answers the browser's question, and gives back how often it was asked. */
function answerTheBrowser(page: Page, answer: 'stay' | 'leave'): () => number {
  let asked = 0;
  page.on('dialog', async (dialog) => {
    expect(dialog.type()).toBe('beforeunload');
    asked++;
    await (answer === 'stay' ? dialog.dismiss() : dialog.accept());
  });
  return () => asked;
}

const headerButton = (page: Page, name: string) =>
  page.locator(`app-main-header nav button[aria-label="${name}"]`);

/** Presses an entry of a header menu; by script, since the open drawer lies over the header. */
async function choose(page: Page, menu: string, entry: string): Promise<void> {
  await headerButton(page, menu).dispatchEvent('click');
  await page.locator('[role=menuitem]').filter({ hasText: entry }).dispatchEvent('click');
}

const rememberedDomain = (page: Page) =>
  page.evaluate(() => localStorage.getItem('niord.sessionDomainId'));

async function expectSaveGoesThrough(page: Page, saves: Saves): Promise<void> {
  const drawer = page.getByRole('dialog', { name: /Chart$/ });
  await expect(drawer.getByLabel('Chart number')).toHaveValue('e2e-1');
  await drawer.getByRole('button', { name: 'Save Chart' }).click();
  await expect.poll(() => saves).toEqual([`POST ${NW.domainId} signed in`]);
}

test.describe('another domain is chosen with unsaved changes', () => {
  test('staying keeps the domain, and the changes can be saved', async ({ page }) => {
    const saves = await openChartWithChanges(page);
    const asked = answerTheBrowser(page, 'stay');
    await choose(page, NW.name, NM.name);
    await expect.poll(asked).toBe(1);

    expect(await rememberedDomain(page)).toBe(NW.domainId);
    expect(new URL(page.url()).search).toBe('?e2e=kept');
    await expectSaveGoesThrough(page, saves);
  });

  test('leaving starts the application in the new domain, at the same address', async ({
    page,
  }) => {
    await openChartWithChanges(page);
    const steps = await page.evaluate(() => history.length);
    const asked = answerTheBrowser(page, 'leave');
    await choose(page, NW.name, NM.name);

    await expect(headerButton(page, NM.name)).toBeVisible();
    expect(asked()).toBe(1);
    expect(await rememberedDomain(page)).toBe(NM.domainId);
    await expect.poll(() => new URL(page.url()).search).toBe('?e2e=kept');
    expect(await page.evaluate(() => history.length)).toBe(steps);
  });
});

test.describe('Logout with unsaved changes', () => {
  test('staying keeps the person signed in, and the changes can be saved', async ({ page }) => {
    const saves = await openChartWithChanges(page);
    const asked = answerTheBrowser(page, 'stay');
    await choose(page, USER, 'Logout');
    await expect.poll(asked).toBe(1);

    await expectSaveGoesThrough(page, saves);
  });

  test('leaving signs the person out', async ({ page }) => {
    await openChartWithChanges(page);
    const asked = answerTheBrowser(page, 'leave');
    await choose(page, USER, 'Logout');

    await expect(page.getByText('Signed out')).toBeVisible();
    expect(asked()).toBe(1);
    await page.goto('/');
    await expect(headerButton(page, 'Login')).toBeVisible();
  });
});
