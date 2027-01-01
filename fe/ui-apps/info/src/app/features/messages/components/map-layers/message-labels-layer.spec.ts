import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Map as OlMapImpl } from 'ol';
import VectorLayer from 'ol/layer/Vector';
import type Style from 'ol/style/Style';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';

import { MapShellService } from '@niord/map/map-shell.service';
import { COORDINATE_NAME_OFFSET_Y } from '@niord/map/map-styles';
import { GeoJsonGeometry, Message } from '../../../../core/models/message.model';
import { provideTestNiordConfig, provideTranslocoSpy } from '../../../../testing/test-config';
import { MessageLabelsLayer } from './message-labels-layer';

/** Two features, the first with a name and two coordinates, the second with one. */
const MESSAGE: Message = {
  id: 'm1',
  mainType: 'NM',
  parts: [
    {
      type: 'DETAILS',
      geometry: {
        type: 'FeatureCollection',
        features: [
          {
            type: 'Feature',
            geometry: {
              type: 'LineString',
              coordinates: [
                [12, 55],
                [12.5, 55.5],
              ],
            },
            properties: { 'name:en': 'The channel' },
          },
          {
            type: 'Feature',
            geometry: { type: 'Point', coordinates: [13, 56] },
            properties: {},
          },
        ],
      },
    },
  ],
};

@Component({
  template: `<app-message-labels-layer [message]="message()" [name]="name()" />`,
  imports: [MessageLabelsLayer],
  providers: [MapShellService],
})
class HostComponent {
  readonly message = signal<Message | undefined>(undefined);
  readonly name = signal('Labels');
}

describe('MessageLabelsLayer', () => {
  let fixture: ReturnType<typeof TestBed.createComponent<HostComponent>>;
  let shell: MapShellService;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideTestNiordConfig(), provideTranslocoSpy()],
    });
    fixture = TestBed.createComponent(HostComponent);
    shell = fixture.debugElement.injector.get(MapShellService);
    shell.setMap(new OlMapImpl({}));
  });

  afterEach(() => fixture.destroy());

  function labelLayer(): VectorLayer {
    return shell.layers().find((layer) => layer instanceof VectorLayer) as VectorLayer;
  }

  function styleTexts(): string[] {
    const texts: string[] = [];
    for (const feature of labelLayer().getSource()?.getFeatures() ?? []) {
      for (const style of (feature.getStyle() as Style[]) ?? []) {
        const text = style.getText()?.getText();
        if (typeof text === 'string') texts.push(text);
      }
    }
    return texts;
  }

  /** How far under the position each text is drawn, by the text. */
  function styleOffsets(): Record<string, number> {
    const offsets: Record<string, number> = {};
    for (const feature of labelLayer().getSource()?.getFeatures() ?? []) {
      for (const style of (feature.getStyle() as Style[]) ?? []) {
        const text = style.getText();
        if (text) offsets[String(text.getText())] = text.getOffsetY();
      }
    }
    return offsets;
  }

  /** A message with one feature. */
  function messageWith(geometry: GeoJsonGeometry, properties: Record<string, unknown>): Message {
    return {
      id: 'm1',
      mainType: 'NW',
      parts: [
        {
          type: 'DETAILS',
          geometry: {
            type: 'FeatureCollection',
            features: [{ type: 'Feature', geometry, properties }],
          },
        },
      ],
    };
  }

  it('offers itself to the layer switcher under the name it is given', () => {
    fixture.detectChanges();
    expect(labelLayer().get('name')).toBe('Labels');
    expect(labelLayer().get('showInLayerSwitcher')).toBe(true);
  });

  it('draws the name a geometry carries in the reader language', () => {
    fixture.componentInstance.message.set(MESSAGE);
    fixture.detectChanges();

    expect(styleTexts()).toContain('The channel');
  });

  it('numbers every coordinate once, running on across the features', () => {
    fixture.componentInstance.message.set(MESSAGE);
    fixture.detectChanges();

    expect(styleTexts().filter((text) => /^\d+$/.test(text))).toEqual(['1', '2', '3']);
  });

  // The circle of a single position lies exactly where the feature's name is placed.
  it.each([
    ['Point', [13, 56]],
    ['MultiPoint', [[13, 56]]],
  ])('writes the name of a single position (%s) under its numbered circle', (type, coordinates) => {
    fixture.componentInstance.message.set(
      messageWith({ type, coordinates }, { 'name:en': 'The light' }),
    );
    fixture.detectChanges();

    expect(styleOffsets()).toEqual({ 'The light': COORDINATE_NAME_OFFSET_Y, '1': 0 });
  });

  it('writes the name of a single position under the name its coordinate carries', () => {
    fixture.componentInstance.message.set(
      messageWith(
        { type: 'Point', coordinates: [13, 56] },
        { 'name:en': 'The harbour', 'name:0:en': 'The light' },
      ),
    );
    fixture.detectChanges();

    const offsets = styleOffsets();
    expect(offsets['The light']).toBe(COORDINATE_NAME_OFFSET_Y);
    // The names are 12 px high.
    expect(offsets['The harbour']).toBeGreaterThanOrEqual(COORDINATE_NAME_OFFSET_Y + 12);
  });

  it('keeps the name of a geometry without a circle at its middle close to it', () => {
    fixture.componentInstance.message.set(MESSAGE);
    fixture.detectChanges();
    expect(styleOffsets()['The channel']).toBeLessThan(COORDINATE_NAME_OFFSET_Y);

    // The position of an affected area is not one the message gives, so it has no circle.
    fixture.componentInstance.message.set(
      messageWith(
        { type: 'Point', coordinates: [13, 56] },
        { 'name:en': 'The affected spot', restriction: 'affected' },
      ),
    );
    fixture.detectChanges();
    expect(styleOffsets()['The affected spot']).toBeLessThan(COORDINATE_NAME_OFFSET_Y);
  });

  it('draws nothing for a message with no geometry', () => {
    fixture.componentInstance.message.set({ id: 'm2', mainType: 'NW', parts: [] });
    fixture.detectChanges();

    expect(labelLayer().getSource()?.getFeatures()).toHaveLength(0);
  });
});
