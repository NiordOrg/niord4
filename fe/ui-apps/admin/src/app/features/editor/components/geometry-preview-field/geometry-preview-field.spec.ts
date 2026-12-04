import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it } from 'vitest';

import { AuthFacade } from '../../../../core/auth/facades/auth.facade';
import { APP_CONFIG } from '../../../../core/config/app-config.token';
import { DomainFacade } from '../../../../core/domain/facades/domain.facade';
import { LanguageService } from '../../../../core/main-shell/services/language.service';
import { provideNiordIcons } from '../../../../shared/icons/niord-icons';
import { provideTestTransloco } from '../../../../shared/testing/transloco-testing';
import { MessageGeometryService } from '../../../messages/services/message-geometry.service';
import { GeometryPreviewField } from './geometry-preview-field';

// jsdom lacks ResizeObserver, which ol.Map's constructor references (the field renders a read-only
// preview map).
const ResizeObserverStub = class {
  observe = (): void => undefined;
  unobserve = (): void => undefined;
  disconnect = (): void => undefined;
} as unknown as typeof ResizeObserver;
globalThis.ResizeObserver ??= ResizeObserverStub;

async function setup(heightClass?: string) {
  TestBed.configureTestingModule({
    providers: [
      provideTestTransloco(),
      provideNiordIcons(),
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
      { provide: AuthFacade, useValue: { isAuthenticated: signal(true) } },
      { provide: DomainFacade, useValue: { mapDefaults: () => ({}) } as unknown as DomainFacade },
      { provide: LanguageService, useValue: { selectedLanguage: () => 'en' } },
      { provide: MessageGeometryService, useValue: { serializeReadableCoordinates: () => [] } },
    ],
  });
  const fixture = TestBed.createComponent(GeometryPreviewField);
  if (heightClass) {
    fixture.componentRef.setInput('heightClass', heightClass);
  }
  await fixture.whenStable();
  const map = (fixture.nativeElement as HTMLElement).querySelector('app-ol-map');
  return { map, box: map?.parentElement ?? null };
}

describe('GeometryPreviewField', () => {
  afterEach(() => {
    document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren());
  });

  it('starts the map box at the part card height and lets the browser grip resize it within bounds', async () => {
    const { map, box } = await setup();
    expect(map).not.toBeNull();
    expect(map!.querySelector('app-base-map-layers')).not.toBeNull();
    expect(box!.classList).toContain('h-72');
    expect(box!.classList).toContain('resize-y');
    expect(box!.classList).toContain('min-h-40');
    expect(box!.classList).toContain('max-h-[80vh]');
    expect(box!.classList).toContain('overflow-hidden');
  });

  it("starts the map box at the host's height when one is given, still resizable", async () => {
    const { box } = await setup('h-64');
    expect(box!.classList).toContain('h-64');
    expect(box!.classList).not.toContain('h-72');
    expect(box!.classList).toContain('resize-y');
  });
});
