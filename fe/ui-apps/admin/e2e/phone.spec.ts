import { expect, test, type Locator, type Page } from '@playwright/test';

import { seedAuthenticatedSession } from './auth/inject-auth';

// The administration application on a phone held upright: what an editor or an administrator has to
// press lies on the screen, or in a box a finger can move, and does something when it is pressed.
//
// The spec needs the dev server and nothing behind it. The session is made up here and every
// request to the backend is answered here, so nothing is read or written. Run it in the two engines
// a phone has: `--browser=chromium` and `--browser=webkit` (Firefox has no phone mode).

const segment = (value: object) =>
  btoa(JSON.stringify(value)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');

const TOKEN = [
  segment({ alg: 'none' }),
  segment({
    preferred_username: 'e2e',
    name: 'E2E',
    resource_access: {
      'niord-client-master': { roles: ['user', 'editor', 'admin'] },
      'realm-management': { roles: ['manage-users'] },
    },
  }),
  'unsigned',
].join('.');

const SERIES = {
  seriesId: 'e2e-nw',
  mainType: 'NW',
  name: 'e2e-nw',
  numberSequenceType: 'YEARLY',
  shortFormat: 'NW-${number-3-digits}-${year-2-digits}',
};
const DOMAIN = {
  domainId: 'niord-client-master',
  name: 'Master',
  active: true,
  timeZone: 'UTC',
  messageSeries: [SERIES],
  firingSchedule: true,
  templates: true,
};
const AREA = { id: 1, active: true, descs: [{ lang: 'en', name: 'Northern Waters' }] };

/** An area with the names of the areas around it, and a period: what makes a row of the table wide. */
const NARROWER_AREA = {
  id: 3,
  active: true,
  descs: [{ lang: 'en', name: 'Longsoundharbourapproaches' }],
  parent: AREA,
};
const PERIOD = {
  allDay: false,
  fromDate: '2026-01-02T10:30:00Z',
  toDate: '2026-11-28T22:45:00Z',
};

const POSITION_ROW =
  '<tr><td class="pos-index">1)</td><td class="pos-col">55° 41.123\'N</td><td class="pos-col">012° 36.456\'E</td>' +
  '<td>yellow pillar buoy with a cross-shaped top mark and a yellow light</td></tr>';
const DETAILS =
  '<p>The marking of the new channel has been changed as follows until further notice.</p>' +
  `<table class="position-table"><tbody>${POSITION_ROW.repeat(3)}</tbody></table>` +
  `<table class="positions"><tbody><tr><td>1)</td><td>55° 41.123'N 012° 36.456'E, yellow buoy, light Fl(5)Y.20s, 3 M</td></tr></tbody></table>` +
  `<p>${'Unbreakable'.repeat(8)}</p>`;

const POINT = {
  type: 'FeatureCollection',
  features: [
    {
      type: 'Feature',
      id: 'f1',
      properties: {},
      geometry: { type: 'Point', coordinates: [12.6, 55.7] },
    },
  ],
};

const message = (n: number, status = 'DRAFT') => ({
  id: `00000000-0000-0000-0000-00000000000${n}`,
  mainType: 'NW',
  type: 'LOCAL_WARNING',
  status,
  messageSeries: SERIES,
  ...(status === 'DRAFT' ? {} : { shortId: `NW-00${n}-26` }),
  created: '2026-01-02T10:00:00Z',
  updated: '2026-01-02T10:00:00Z',
  areas: [status === 'DRAFT' ? AREA : NARROWER_AREA],
  descs: [
    {
      lang: 'en',
      title: `Northern Waters. The Long Sound. Harbour number ${n}. Marking changed.${status === 'DRAFT' ? '' : ' Navigationalmarkworks.'}`,
    },
  ],
  parts: [
    {
      type: 'DETAILS',
      indexNo: 0,
      eventDates: [status === 'DRAFT' ? { ...PERIOD, toDate: undefined } : PERIOD],
      geometry: POINT,
      descs: [{ lang: 'en', subject: 'Marking changed.', details: DETAILS }],
    },
  ],
  promulgations: [
    ['navtex', 'NAVTEX'],
    ['audio', 'Radio'],
    ['twitter', 'Short message'],
  ].map(([id, name]) => ({
    type: { typeId: id, serviceId: id, name },
    promulgate: false,
  })),
  editorFields: { event_dates: true, positions: true, subject: true, description: true },
});

const TAG = {
  tagId: 'tag-1',
  name: 'Harbours',
  type: 'PRIVATE',
  messageCount: 2,
  locked: false,
  created: '2026-01-02T10:00:00Z',
  expiryDate: '2026-12-31T10:00:00Z',
};
const LIST = {
  mailingListId: 'list-1',
  active: true,
  descs: [
    {
      lang: 'en',
      name: 'Harbour masters',
      description: 'Every morning to harbour.masters.northern.waters@example.org',
    },
  ],
};

const REPORTS = [
  {
    id: 'report-1',
    name: 'The weekly report of northern waters to the harbour masters',
    scheduleType: 'WEDNESDAY',
    scheduledExecutionTime: '09:30',
    scheduledExecutionTimeZone: 'America/Argentina/Buenos_Aires',
  },
  { id: 'report-2', name: 'harbour_masters_northern_waters_daily', scheduleType: 'DAILY' },
];

const MESSAGES = [message(1, 'PUBLISHED'), message(2, 'PUBLISHED'), message(3, 'PUBLISHED')];

/** The firing periods of the day the page asks for. */
const firingDay = (url: URL) => {
  const day = new Date(Number(url.searchParams.get('date'))).toISOString().slice(0, 10);
  return [
    {
      area: { ...AREA, id: 2, descs: [{ lang: 'en', name: 'Range 44 Long Sound North' }] },
      firingPeriods: [{ id: 1, fromDate: `${day}T09:00:00Z`, toDate: `${day}T15:00:00Z` }],
    },
  ];
};

const ANSWERS: [RegExp, unknown][] = [
  [/^domains\/all$/, [DOMAIN]],
  [/^messages\/search$/, { data: MESSAGES, total: 3, size: 3, startIndex: 0 }],
  [/^messages\/recently-edited-drafts$/, [message(4), message(5)]],
  [/^messages\/(editable-)?message\//, message(4)],
  [/^messages\/adjust-editable-message$/, message(4)],
  [/^tags\/search$/, [TAG]],
  [/^firing-schedules\/search-firing-area-periods$/, firingDay],
  [/^users\/kc-users$/, [{ keycloakId: 'u1', username: 'harbour', email: 'harbour@example.org' }]],
  [
    /^contacts\/search$/,
    { data: [{ id: 1, email: 'harbour@example.org', name: 'Harbour' }], total: 1 },
  ],
  [/^mailing-lists\/search$/, [LIST]],
  [/^mailing-lists\/reports$/, REPORTS],
  [/^mailing-lists\/execute-report\//, '<p>No warnings</p>'],
];

/** Signs in and answers every request; returns what was sent to the backend (`POST tags/tag/`, …). */
async function start(page: Page, address: string): Promise<string[]> {
  const written: string[] = [];
  await page.route(/openstreetmap\.org|openseamap\.org|\/realms\//, (route) => route.abort());
  await page.route(
    (url) => url.pathname.startsWith('/rest/'),
    (route) => {
      const url = new URL(route.request().url());
      const path = url.pathname.slice('/rest/'.length);
      if (route.request().method() !== 'GET') written.push(`${route.request().method()} ${path}`);
      const answer = ANSWERS.find(([pattern]) => pattern.test(path))?.[1] ?? [];
      return route.fulfill({ json: typeof answer === 'function' ? answer(url) : answer });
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
  await page.goto(address);
  return written;
}

/**
 * What of these elements a reader cannot reach sideways: the part beyond the screen's edges or
 * those of an ancestor that cuts it off. A box that scrolls sideways brings all of its content
 * within reach, so there the box itself is looked at. With `text`, the elements' own words are
 * looked at rather than their boxes.
 */
const outOfReach = (target: Locator, text = false) =>
  target.evaluateAll((elements, ownWords) => {
    const boxOf = (el: Element): DOMRect | undefined => {
      if (!ownWords) return el.getBoundingClientRect();
      const words = [...el.childNodes].filter((n) => n.nodeType === 3 && n.textContent?.trim());
      if (words.length === 0) return undefined;
      const range = document.createRange();
      range.setStartBefore(words[0]);
      range.setEndAfter(words[words.length - 1]);
      return range.getBoundingClientRect();
    };
    const cut = (el: Element): boolean => {
      let box = boxOf(el);
      if (!box) return false;
      for (let a = el.parentElement; a && a !== document.body; a = a.parentElement) {
        const { overflowX } = getComputedStyle(a);
        if (overflowX === 'visible') continue;
        const edge = a.getBoundingClientRect();
        if (overflowX === 'auto' || overflowX === 'scroll') box = edge;
        else if (box.left < edge.left - 1 || box.right > edge.right + 1) return true;
      }
      return box.left < -1 || box.right > document.documentElement.clientWidth + 1;
    };
    return elements
      .filter((el) => el.checkVisibility({ visibilityProperty: true }) && cut(el))
      .map((el) => (el.getAttribute('aria-label') ?? el.textContent ?? '').trim().slice(0, 60));
  }, text);

/** Asked until it holds: a drawer slides in from the side. */
const expectWithinReach = (target: Locator, text = false) =>
  expect.poll(() => outOfReach(target, text)).toEqual([]);

/** The control is there, within reach sideways, and under nothing: a tap on it would land. */
async function expectPressable(...controls: Locator[]): Promise<void> {
  for (const control of controls) {
    await expect(control).toBeVisible();
    await expectWithinReach(control);
    await control.tap({ trial: true });
  }
}

/** As {@link expectPressable}, and without a box having to be moved sideways first. */
async function expectOnScreenAtOnce(...controls: Locator[]): Promise<void> {
  for (const control of controls) {
    await expect(control).toBeVisible();
    const width = control.page().viewportSize()!.width;
    const edges = async () => {
      const box = await control.boundingBox();
      return !!box && box.x >= 0 && box.x + box.width <= width;
    };
    await expect.poll(edges, `${control} lies on the screen`).toBe(true);
  }
  await expectPressable(...controls);
}

/** Two boxes on the screen that share no point. */
async function expectApart(one: Locator, other: Locator): Promise<void> {
  await expect(one).toBeVisible();
  await expect(other).toBeVisible();
  const [a, b] = [(await one.boundingBox())!, (await other.boundingBox())!];
  const apart =
    a.x + a.width <= b.x || b.x + b.width <= a.x || a.y + a.height <= b.y || b.y + b.height <= a.y;
  expect(apart, `${JSON.stringify(a)} and ${JSON.stringify(b)}`).toBe(true);
}

const foldOut = (page: Page) =>
  page.locator('app-messages-tab-menu').getByRole('button', { name: 'Message view modes' });
const menuItem = (page: Page, name: string) => page.getByRole('menuitem', { name, exact: true });

/** Opens the Actions or the Filter menu of the message views from the menu that folds out. */
async function openMenu(page: Page, name: 'Actions' | 'Filter'): Promise<void> {
  const trigger = page
    .locator('app-messages-tab-menu')
    .getByRole('button', { name: new RegExp(`^${name}`) });
  await expect(async () => {
    if (!(await trigger.isVisible())) await foldOut(page).tap();
    await trigger.tap({ timeout: 500 });
  }).toPass();
  // The menu takes its place while the page is still drawing; a tap in that moment hits its neighbour.
  let place = '';
  await expect
    .poll(
      async () => {
        const before = place;
        place = JSON.stringify(await page.getByRole('menu').first().boundingBox());
        return place === before;
      },
      { intervals: [100] },
    )
    .toBe(true);
}

/** Opens a row of the editor for editing and returns it. */
async function openRow(page: Page, label: string): Promise<Locator> {
  const row = page.locator('.ed-row').filter({
    has: page.locator('.ed-row-label', { hasText: new RegExp(`^\\s*${label}`) }),
  });
  await row.locator('.ed-row-head').tap();
  await expect(row.locator('.ed-row-editor')).toBeVisible();
  return row;
}

const EDITOR = `/editor/edit/${message(4).id}`;

for (const viewport of [
  { width: 390, height: 844 },
  { width: 375, height: 812 },
]) {
  test.describe(`on a phone ${viewport.width} pixels wide`, () => {
    test.use({ viewport, isMobile: true, hasTouch: true });

    test('the menus opened from the List view lie on the screen', async ({ page }) => {
      await start(page, '/messages/table');
      await expect(page.getByText('NW-001-26')).toBeVisible();
      expect(await page.evaluate(() => [innerWidth, document.documentElement.scrollWidth])).toEqual(
        [viewport.width, viewport.width],
      );

      await page.getByRole('button', { name: /Master/ }).tap();
      await expectPressable(menuItem(page, 'Master'));
      await page.keyboard.press('Escape');
      await page.getByRole('banner').getByRole('button').last().tap();
      await expectPressable(page.getByRole('menuitem').first());
      await page.keyboard.press('Escape');
      await openMenu(page, 'Filter');
      await expectPressable(menuItem(page, 'Area'));
      await page.keyboard.press('Escape');
      await openMenu(page, 'Actions');
      await expectPressable(menuItem(page, 'Select all'));
    });

    test('the address of the table shows the messages in full, each with its menu', async ({
      page,
    }) => {
      await start(page, '/messages/table');
      const row = page.locator('app-messages-table-view app-message-details-row').first();
      await expect(row.getByText('Harbour number 1')).toBeVisible();
      await expectPressable(row.getByRole('button', { name: 'Message actions' }));
      await expect(page.getByRole('columnheader', { name: 'Title' })).toHaveCount(0);
      await foldOut(page).tap();
      const views = page.locator('app-messages-tab-menu').getByRole('link');
      await expect(views.filter({ visible: true })).toHaveText([
        /Grid/,
        /Details/,
        /Map/,
        /Selection/,
      ]);

      // Room for the table: it is back at the same address.
      await page.setViewportSize({ width: 1024, height: 768 });
      await expect(page.getByRole('columnheader', { name: 'Title' })).toBeVisible();
      expect(new URL(page.url()).pathname).toBe('/messages/table');
    });

    test('a message can be read to the end of its lines, in the list and in its window', async ({
      page,
    }) => {
      await start(page, '/messages/details');
      const text = page.locator('app-message-details-renderer *');
      await expect(text.first()).toBeVisible();
      await expectWithinReach(text, true);

      await page.goto(`/messages/details?messageId=${message(4).id}`);
      const body = page.getByRole('dialog').locator('app-message-details-renderer *');
      await expect(body.first()).toBeVisible();
      await expectWithinReach(body, true);
    });

    test('every entry of Actions and Filter does something', async ({ page }) => {
      await start(page, '/messages/grid');
      await expect(page.getByText('NW-001-26')).toBeVisible();
      const dialog = page.getByRole('dialog');
      for (const [menu, entry, header] of [
        ['Actions', 'Report...', /report/i],
        ['Actions', 'My mails...', /mails/i],
        ['Actions', 'Import...', /import/i],
        ['Filter', 'Save Filter...', /filter/i],
      ] as const) {
        await openMenu(page, menu);
        await menuItem(page, entry).tap();
        await expect(dialog.filter({ hasText: header }), entry).toBeVisible();
        await dialog.getByRole('button', { name: 'Close', exact: true }).first().tap();
        await expect(dialog).toHaveCount(0);
      }

      await openMenu(page, 'Actions');
      await menuItem(page, 'Select all').tap();
      const picker = page.locator('.picker-panel');
      for (const entry of ['Add selection to tag…', 'Remove selection from tag…']) {
        await openMenu(page, 'Actions');
        await menuItem(page, entry).tap();
        await expectPressable(picker.getByRole('button', { name: /^(Done|Close)$/ }).first());
        await page.keyboard.press('Escape');
        await expect(picker).toHaveCount(0);
      }
      await openMenu(page, 'Actions');
      await menuItem(page, 'Update selection status…').tap();
      await expect(dialog).toBeVisible();
    });

    test('a report of a mailing list can be run', async ({ page }) => {
      await start(page, '/messages/grid');
      await expect(page.getByText('NW-001-26')).toBeVisible();
      await openMenu(page, 'Actions');
      await menuItem(page, 'Report...').tap();
      const dialog = page.getByRole('dialog');
      const execute = dialog.getByRole('button', { name: 'Execute' });
      await expect(execute).toHaveCount(2);
      await expectOnScreenAtOnce(execute.first(), execute.last());
      await expectWithinReach(dialog.locator('td, td *'), true);
      await expect(
        dialog.getByText('America/Argentina/Buenos_Aires').filter({ visible: true }),
      ).toHaveCount(1);

      await execute.first().tap();
      await expectOnScreenAtOnce(dialog.getByRole('button', { name: 'Open in new window' }));
    });

    test('the buttons above the editor can be pressed', async ({ page }) => {
      await start(page, EDITOR);
      const header = page.locator('app-editor-view-header header');
      const button = (name: string) => header.getByRole('button', { name, exact: true });
      await expect(button('Preview')).toBeVisible();
      await expectWithinReach(header.getByRole('button'));
      await button('Preview').tap();
      const preview = page.getByRole('dialog');
      await expect(preview).toBeVisible();
      await preview.getByRole('button', { name: 'Close', exact: true }).first().tap();

      // A changed message: the longer line beside the buttons, and a Save that can be pressed.
      const row = await openRow(page, 'Title');
      await row.getByRole('textbox').first().fill('Another title');
      await expectPressable(button('Back'), button('Clear'), button('Save'), button('Preview'));
      await expectApart(header.getByText('Unsaved changes'), button('Clear'));
    });

    test('positions can be placed on the map', async ({ page }) => {
      await start(page, EDITOR);
      const row = await openRow(page, 'Positions');
      await expectPressable(row.getByRole('button', { name: 'Edit as text' }));
      const edit = row.getByRole('button', { name: 'Edit positions' });
      await expectPressable(edit);
      await expectApart(row.locator('app-ol-layer-switcher'), row.locator('.ol-attribution'));

      await edit.tap();
      const dialog = page.getByRole('dialog');
      const layers = dialog.locator('app-geometry-editor app-ol-layer-switcher');
      await expectPressable(
        dialog.locator('.ol-zoom-in'),
        dialog.locator('.ol-zoom-out'),
        dialog.getByRole('button', { name: 'OK', exact: true }),
      );
      await expectApart(layers, dialog.locator('app-geometry-editor .ol-attribution'));
    });

    test('the fields of the editor are whole', async ({ page }) => {
      await start(page, EDITOR);
      const dates = await openRow(page, 'Dates');
      const times = dates.locator('app-time-field button');
      await expect(times.first()).toBeVisible();
      await expectWithinReach(times);
      const events = await openRow(page, 'Event dates');
      await expectWithinReach(events.getByRole('button'));

      const description = await openRow(page, 'Description');
      const tools = description.locator('.rte-toolbar').first();
      await expect(tools).toBeVisible();
      await expectWithinReach(tools.locator('button, select, label'));
      await expectPressable(tools.getByRole('button', { name: /wrap/i }));

      // In a table the toolbar has three selectors more, for the table, the cell and the row.
      await description.locator('.ProseMirror td').first().tap();
      const selectors = tools.locator('select');
      await expect(selectors).toHaveCount(4);
      await expectWithinReach(tools.locator('button, select, label'));
      for (const selector of await selectors.all()) await expectPressable(selector);

      const promulgation = await openRow(page, 'Promulgation');
      const tabs = promulgation.getByRole('tab');
      await expect(tabs).toHaveCount(3);
      const generate = promulgation.getByRole('button', { name: 'Generate All' });
      await expectPressable(generate);
      await expectApart(generate, promulgation.getByRole('tablist'));
    });

    test('a tag can be made, changed, copied and deleted', async ({ page }) => {
      const written = await start(page, '/messages/grid');
      await expect(page.getByText('NW-001-26')).toBeVisible();
      await openMenu(page, 'Actions');
      await menuItem(page, 'Manage tags…').tap();
      const drawer = page.getByRole('dialog');
      const button = (name: string) => drawer.getByTitle(name, { exact: true });
      await expect(drawer.getByText('Harbours')).toBeVisible();
      await expectOnScreenAtOnce(button('Edit tag'), button('Copy tag'), button('Delete tag'));

      await drawer.getByRole('button', { name: 'New Tag' }).tap();
      const name = drawer.getByRole('row').getByRole('textbox').first();
      await name.fill('Buoys');
      await expectPressable(name);
      await expectOnScreenAtOnce(button('Cancel'), button('Save'));
      await button('Save').tap();
      await expect(name).toHaveCount(0);

      // The Enter key saves here as it does in the other forms.
      await drawer.getByRole('button', { name: 'New Tag' }).tap();
      await name.fill('Lights');
      await name.press('Enter');
      await expect(name).toHaveCount(0);
      expect(written.filter((call) => call.includes('tags/tag'))).toEqual([
        'POST tags/tag/',
        'POST tags/tag/',
      ]);
    });

    for (const [tab, edit] of [
      ['Users', 'Edit user'],
      ['Contacts', 'Edit contact'],
    ]) {
      test(`${tab}: a mailing list can be joined`, async ({ page }) => {
        await start(page, '/admin/users');
        await page.getByRole('tab', { name: tab }).tap();
        await page.getByRole('button', { name: edit }).tap();
        const drawer = page.getByRole('dialog');
        await drawer.getByRole('tab', { name: 'Mailing lists' }).tap();
        await expect(drawer.getByRole('row').filter({ hasText: 'Harbour masters' })).toBeVisible();
        await expectOnScreenAtOnce(drawer.getByRole('button', { name: /^(Join|Leave)$/ }));
        await expectWithinReach(drawer.locator('td *'), true);
      });
    }

    test('a firing period can be changed and saved', async ({ page }) => {
      const written = await start(page, '/schedule');
      const row = page.getByRole('row').filter({ hasText: 'Range 44' }).last();
      await row.getByRole('button', { name: 'Edit firing periods' }).tap();
      const button = (name: string) => row.getByRole('button', { name, exact: true });
      await expectOnScreenAtOnce(
        button('From'),
        button('To'),
        button('Remove'),
        button('Add'),
        button('Clear'),
        button('Cancel'),
        button('Save'),
      );
      await button('Save').tap();
      await expect.poll(() => written).toContain('PUT firing-schedules/firing-area-periods');
    });

    test('the filters fit the screen with their clear button', async ({ page }) => {
      await start(page, '/messages/grid');
      await expect(page.getByText('NW-001-26')).toBeVisible();
      for (const filter of ['Publication', 'Reference']) {
        await openMenu(page, 'Filter');
        await menuItem(page, filter).tap();
        const panel = page.getByRole('group', { name: filter });
        await expect(panel).toBeVisible();
        await page.keyboard.press('Escape');
        await expectPressable(panel.getByRole('button', { name: 'Clear filter' }));
        await expectWithinReach(panel);
      }
    });

    test('the recent drafts can be told apart', async ({ page }) => {
      await start(page, '/editor');
      const titles = page.locator('app-recently-edited-drafts').getByRole('button', {
        name: /^Northern Waters/,
      });
      await expect(titles).toHaveCount(2);
      const cut = await titles.evaluateAll((all) =>
        all.map((el) => el.scrollWidth > el.clientWidth),
      );
      expect(cut).toEqual([false, false]);
    });

    test('the layer box leaves the zoom buttons and the credit of the map free', async ({
      page,
    }) => {
      await start(page, '/messages/map');
      for (const map of [
        page.locator('app-messages-map-view'),
        page.getByRole('dialog').locator('app-ol-map'),
      ]) {
        const layers = page.locator('app-ol-layer-switcher').last();
        await expectApart(layers, map.locator('.ol-attribution'));
        await expectApart(layers, map.locator('.ol-zoom'));
        await expectPressable(map.locator('.ol-zoom-in'), map.locator('.ol-zoom-out'));
        await page.goto(`/messages/details?messageId=${message(4).id}`);
      }
    });
  });
}

// A phone on its side, a tablet held upright, and the width where the columns get their full room.
for (const viewport of [
  { width: 844, height: 390 },
  { width: 768, height: 1024 },
  { width: 1024, height: 768 },
]) {
  test.describe(`the table of the messages ${viewport.width} pixels wide`, () => {
    test.use({ viewport, isMobile: true, hasTouch: true });

    test('shows every column, the cog and the star among them', async ({ page }) => {
      await start(page, '/messages/table');
      const table = page.locator('app-messages-table-view table');
      const row = table.getByRole('row').filter({ hasText: 'NW-001-26' });
      await expect(row).toBeVisible();
      await expectWithinReach(table.locator('th, th *, td, td *:not(input)'));
      await expectOnScreenAtOnce(
        row.getByRole('button', { name: 'Message actions' }),
        row.locator('app-message-selection-toggle label'),
      );
      await row.locator('app-message-selection-toggle label').tap();
      await expect(row.getByRole('checkbox')).toBeChecked();
      await row.getByRole('button', { name: 'Message actions' }).tap();
      await expectPressable(page.getByRole('menuitem').first());
    });
  });
}

for (const width of [768, 1024]) {
  test(`the text of a message is not cut in a window ${width} pixels wide`, async ({ page }) => {
    await page.setViewportSize({ width, height: 900 });
    await start(page, '/messages/details');
    const text = page.locator('app-message-details-renderer *');
    await expect(text.first()).toBeVisible();
    await expectWithinReach(text, true);
  });
}
