import { HttpErrorResponse } from '@angular/common/http';
import { signal, type Type } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { NEVER, throwError } from 'rxjs';
import { describe, expect, it, vi } from 'vitest';

import en from '../../../../../../../languages/en/i18n/admin/en.json';
import { TicketedDownloadService } from '../../../core/auth/services/ticketed-download.service';
import { APP_CONFIG } from '../../../core/config/app-config.token';
import { DomainFacade } from '../../../core/domain/facades/domain.facade';
import { DomainService } from '../../../core/domain/services/domain.service';
import { LanguageService } from '../../../core/main-shell/services/language.service';
import { LocaleFormatService } from '../../../core/main-shell/services/locale-format.service';
import { NotificationService } from '../../../core/notifications/notification.service';
import { ConfirmService } from '../../../shared/services/confirm.service';
import { provideFakeAuthFacade } from '../../../shared/testing/fake-auth';
import { provideTestTransloco } from '../../../shared/testing/transloco-testing';
import { MessagePrintService } from '../../messages/services/message-print.service';
import { SourcesApiService } from '../../messages/services/api/sources-api.service';
import { AreasAdminApiService } from '../services/api/areas-admin-api.service';
import { CategoriesAdminApiService } from '../services/api/categories-admin-api.service';
import { ChartsAdminApiService } from '../services/api/charts-admin-api.service';
import { DictionariesApiService } from '../services/api/dictionaries-api.service';
import { DomainsAdminApiService } from '../services/api/domains-admin-api.service';
import { FiringSchedulesApiService } from '../services/api/firing-schedules-api.service';
import { MailingListsApiService } from '../services/api/mailing-lists-api.service';
import { MessageReportsAdminApiService } from '../services/api/message-reports-admin-api.service';
import { MessageSeriesAdminApiService } from '../services/api/message-series-admin-api.service';
import { NiordIntegrationsApiService } from '../services/api/niord-integrations-api.service';
import { ParamTypesAdminApiService } from '../services/api/param-types-admin-api.service';
import { PromulgationAdminApiService } from '../services/api/promulgation-admin-api.service';
import { ScriptResourcesApiService } from '../services/api/script-resources-api.service';
import { ModelLanguageSelection } from '../services/model-language-selection';
import { AreaEditor } from './admin/areas/area-editor';
import { ChartEditor } from './admin/charts/chart-editor';
import { ChartsFacade } from './admin/charts/charts.facade';
import { ChartsPage } from './admin/charts/charts-page';
import { MailingListEditor } from './admin/mailing-lists/mailing-list-editor';
import { MailingListsFacade } from './admin/mailing-lists/mailing-lists.facade';
import { MailingListsPage } from './admin/mailing-lists/mailing-lists-page';
import { SourceEditor } from './admin/sources/source-editor';
import { SourcesFacade } from './admin/sources/sources.facade';
import { SourcesPage } from './admin/sources/sources-page';
import { CategoryEditor } from './sysadmin/categories/category-editor';
import { DictionaryEntryEditor } from './sysadmin/dictionaries/dictionary-entry-editor';
import { DomainEditor } from './sysadmin/domains/domain-editor';
import { DomainsFacade } from './sysadmin/domains/domains.facade';
import { DomainsPage } from './sysadmin/domains/domains-page';
import { NiordIntegrationEditor } from './sysadmin/niord-integration/niord-integration-editor';
import { NiordIntegrationsFacade } from './sysadmin/niord-integration/niord-integrations.facade';
import { NiordIntegrationsPage } from './sysadmin/niord-integration/niord-integrations-page';
import { ParamTypeEditor } from './sysadmin/param-types/param-type-editor';
import { ParamTypesFacade } from './sysadmin/param-types/param-types.facade';
import { ParamTypesPage } from './sysadmin/param-types/param-types-page';
import { PromulgationTypeEditor } from './sysadmin/promulgation/promulgation-type-editor';
import { PromulgationTypesFacade } from './sysadmin/promulgation/promulgation-types.facade';
import { PromulgationTypesPage } from './sysadmin/promulgation/promulgation-types-page';
import { PrintReportsPage } from './sysadmin/reports/print-reports-page';
import { ReportEditor } from './sysadmin/reports/report-editor';
import { ReportsFacade } from './sysadmin/reports/reports.facade';
import { ScriptResourceEditor } from './sysadmin/script-resources/script-resource-editor';
import { ScriptResourcesFacade } from './sysadmin/script-resources/script-resources.facade';
import { ScriptResourcesPage } from './sysadmin/script-resources/script-resources-page';
import { FiringScheduleEditor } from './sysadmin/schedules/firing-schedule-editor';
import { FiringSchedulesFacade } from './sysadmin/schedules/firing-schedules.facade';
import { FiringSchedulesPage } from './sysadmin/schedules/firing-schedules-page';
import { SeriesEditor } from './sysadmin/series/series-editor';
import { SeriesFacade } from './sysadmin/series/series.facade';

/**
 * Every editor's save and every page's delete in Administration and Sysadmin that the server can
 * refuse: the toast holds the server's sentence, and the plain text stays for an answer without one.
 */

const DETAIL = 'The thing is used by another thing; remove it there first';

const refused = new HttpErrorResponse({ status: 409, error: { status: 409, detail: DETAIL } });
/** A server fault: its detail may be raw exception text, which no page shows. */
const fault = new HttpErrorResponse({ status: 500, error: { status: 500, detail: 'raw text' } });

/** Stands in for an API service: each write it is given fails; any other call never answers. */
function failingApi(writes: readonly string[], error: HttpErrorResponse): object {
  return new Proxy(
    {},
    {
      get: (_target, name) =>
        typeof name === 'string' && name !== 'ngOnDestroy'
          ? () => (writes.includes(name) ? throwError(() => error) : NEVER)
          : undefined,
    },
  );
}

interface Case {
  readonly component: Type<unknown>;
  readonly api: Type<unknown>;
  /** The API's write, and the component's method that asks for it. */
  readonly write: string;
  readonly act: (component: never) => void;
  readonly model?: object;
  readonly prefix: string;
  readonly refusedKey: string;
  readonly plainKey: string;
}

const WRITES = [
  'create',
  'update',
  'delete',
  'remove',
  'createType',
  'updateType',
  'deleteType',
  'createEntry',
  'updateEntry',
];

function editor(
  component: Type<unknown>,
  api: Type<unknown>,
  prefix: string,
  model: object,
  names: { write?: string; plainKey?: string } = {},
): Case {
  return {
    component,
    api,
    write: names.write ?? 'create',
    act: (c: { save: () => void }) => c.save(),
    model: { mode: 'add', ...model },
    prefix,
    refusedKey: 'saveRefused',
    plainKey: names.plainKey ?? 'saveError',
  };
}

function page(
  component: Type<unknown>,
  api: Type<unknown>,
  prefix: string,
  method: string,
  row: object,
  write = 'delete',
): Case {
  return {
    component,
    api,
    write,
    act: (c: Record<string, (row: object) => void>) => c[method](row),
    prefix,
    refusedKey: 'deleteRefused',
    plainKey: 'deleteError',
  };
}

const CASES: readonly Case[] = [
  editor(ChartEditor, ChartsAdminApiService, 'admin.charts', { chart: {} }),
  editor(MailingListEditor, MailingListsApiService, 'admin.mailingLists', { mailingList: {} }),
  editor(AreaEditor, AreasAdminApiService, 'admin.areas', { area: {} }),
  editor(SourceEditor, SourcesApiService, 'admin.sources', { source: {} }),
  editor(SeriesEditor, MessageSeriesAdminApiService, 'admin.series', { series: {} }),
  editor(ScriptResourceEditor, ScriptResourcesApiService, 'admin.scriptResources', {
    resource: {},
  }),
  editor(
    DictionaryEntryEditor,
    DictionariesApiService,
    'admin.dictionaries',
    { dictionaryName: 'web', entry: {} },
    { write: 'createEntry' },
  ),
  editor(CategoryEditor, CategoriesAdminApiService, 'admin.categories', { category: {} }),
  editor(DomainEditor, DomainsAdminApiService, 'admin.domains', { domain: {} }),
  editor(NiordIntegrationEditor, NiordIntegrationsApiService, 'admin.niord-integration', {
    integration: {},
  }),
  editor(ParamTypeEditor, ParamTypesAdminApiService, 'admin.paramTypes', {
    paramType: { type: 'LIST' },
  }),
  editor(ReportEditor, MessageReportsAdminApiService, 'admin.reports', { report: {} }),
  editor(
    PromulgationTypeEditor,
    PromulgationAdminApiService,
    'admin.promulgation',
    { type: { typeId: 'navtex' } },
    { write: 'createType', plainKey: 'createError' },
  ),
  editor(FiringScheduleEditor, FiringSchedulesApiService, 'admin.schedules', { schedule: {} }),
  page(ChartsPage, ChartsAdminApiService, 'admin.charts', 'deleteChart', { chartNumber: '1' }),
  page(
    MailingListsPage,
    MailingListsApiService,
    'admin.mailingLists',
    'deleteMailingList',
    { mailingListId: 'nm' },
    'remove',
  ),
  page(SourcesPage, SourcesApiService, 'admin.sources', 'deleteSource', { id: 1, descs: [] }),
  page(ParamTypesPage, ParamTypesAdminApiService, 'admin.paramTypes', 'deleteParamType', {
    id: 1,
    type: 'LIST',
  }),
  page(ScriptResourcesPage, ScriptResourcesApiService, 'admin.scriptResources', 'deleteResource', {
    id: 1,
    path: 'a.js',
  }),
  page(DomainsPage, DomainsAdminApiService, 'admin.domains', 'deleteDomain', { domainId: 'nw' }),
  page(
    NiordIntegrationsPage,
    NiordIntegrationsApiService,
    'admin.niord-integration',
    'deleteIntegration',
    { id: 1, url: 'https://example.org' },
  ),
  page(
    PromulgationTypesPage,
    PromulgationAdminApiService,
    'admin.promulgation',
    'deleteType',
    { typeId: 'navtex' },
    'deleteType',
  ),
  page(FiringSchedulesPage, FiringSchedulesApiService, 'admin.schedules', 'deleteSchedule', {
    id: 1,
  }),
  page(PrintReportsPage, MessageReportsAdminApiService, 'admin.reports', 'deleteReport', {
    reportId: 'standard',
  }),
];

/** Runs the case's action against a server that answers every write with the error. */
function run(testCase: Case, error: HttpErrorResponse) {
  const notifications = { success: vi.fn(), error: vi.fn() };
  const facade = { refresh: vi.fn() };
  const pageProviders = [
    ChartsFacade,
    MailingListsFacade,
    SourcesFacade,
    ParamTypesFacade,
    ScriptResourcesFacade,
    DomainsFacade,
    NiordIntegrationsFacade,
    PromulgationTypesFacade,
    ReportsFacade,
    FiringSchedulesFacade,
    SeriesFacade,
  ].map((provide) => ({
    provide,
    // Every list a page or an editor reads is empty.
    useValue: new Proxy(facade, {
      get: (target, name) =>
        name === 'refresh' ? target.refresh : name === 'ngOnDestroy' ? undefined : () => [],
    }),
  }));
  TestBed.configureTestingModule({
    providers: [
      provideTestTransloco(),
      provideFakeAuthFacade({ sysadmin: true }),
      { provide: testCase.api, useValue: failingApi(WRITES, error) },
      {
        provide: APP_CONFIG,
        useValue: {
          apiBaseUrl: '/rest',
          appName: 'Niord',
          helpUrls: {},
          keycloak: { url: '', realm: '' },
        },
      },
      { provide: NotificationService, useValue: notifications },
      {
        provide: DomainFacade,
        useValue: {
          availableDomains: signal([]),
          editableDomains: signal([]),
          sessionDomain: signal(undefined),
          mapDefaults: () => ({}),
        },
      },
      { provide: DomainService, useValue: { refresh: vi.fn() } },
      {
        provide: LanguageService,
        useValue: { selectedLanguage: signal('en'), modelLanguages: [{ value: 'en' }] },
      },
      { provide: LocaleFormatService, useValue: {} },
      { provide: TicketedDownloadService, useValue: {} },
      { provide: MessagePrintService, useValue: {} },
      {
        provide: ActivatedRoute,
        useValue: { snapshot: { queryParamMap: convertToParamMap({}) } },
      },
    ],
  });
  TestBed.overrideComponent(testCase.component, {
    set: {
      // The class alone: what the screens draw has its own specs.
      template: '',
      imports: [],
      providers: [
        ...pageProviders,
        { provide: ConfirmService, useValue: { confirmDestructive: accept } },
        { provide: ModelLanguageSelection, useValue: { selected: signal('en') } },
      ],
    },
  });
  const fixture = TestBed.createComponent(testCase.component);
  if (testCase.model) {
    fixture.componentRef.setInput('model', testCase.model);
    // The gate that keeps an unchanged or incomplete form back is not under test here.
    Object.defineProperty(fixture.componentInstance, 'saveDisabled', { value: () => false });
  }
  testCase.act(fixture.componentInstance as never);
  return notifications;
}

function accept(options: { accept: () => void }): void {
  options.accept();
}

/** The English text of a key, or undefined when the bundle has none. */
function englishOf(key: string): unknown {
  return key
    .split('.')
    .reduce<unknown>((node, part) => (node as Record<string, unknown> | undefined)?.[part], en);
}

describe('a save or delete the server refuses', () => {
  for (const testCase of CASES) {
    const name = `${testCase.component.name} (${testCase.write})`;

    it(`${name} shows the server's reason`, () => {
      const notifications = run(testCase, refused);
      const key = `${testCase.prefix}.toast.${testCase.refusedKey}`;
      expect(notifications.error).toHaveBeenCalledExactlyOnceWith(key, { detail: DETAIL });
      expect(notifications.success).not.toHaveBeenCalled();
      expect(englishOf(key)).toContain('{{detail}}');
    });

    it(`${name} keeps the plain text for a server fault`, () => {
      const notifications = run(testCase, fault);
      const key = `${testCase.prefix}.toast.${testCase.plainKey}`;
      expect(notifications.error).toHaveBeenCalledExactlyOnceWith(key);
      expect(englishOf(key)).toEqual(expect.any(String));
    });
  }
});
