import { describe, expect, it } from 'vitest';

import type { BasePromulgation, Message } from '../../messages/models/message.model';
import { canPublish } from './message-publish-validation.util';

const base: Message = {
  id: 'm',
  type: 'COASTAL_WARNING',
  messageSeries: { seriesId: 's' },
  descs: [{ lang: 'en', title: 'A title' }],
};

describe('canPublish', () => {
  it('is ok when type + series + title are present and no MANDATORY promulgation is unset', () => {
    const result = canPublish(base);
    expect(result.ok).toBe(true);
    expect(result.missingFieldKeys).toEqual([]);
    expect(result.missingPromulgations).toEqual([]);
  });

  it('flags a missing type', () => {
    const result = canPublish({ ...base, type: undefined });
    expect(result.ok).toBe(false);
    expect(result.missingFieldKeys).toContain('editor.status.field.type');
  });

  it('flags a missing series', () => {
    expect(canPublish({ ...base, messageSeries: undefined }).missingFieldKeys).toContain(
      'editor.status.field.series',
    );
  });

  it('flags a missing or whitespace-only title', () => {
    expect(canPublish({ ...base, descs: [] }).missingFieldKeys).toContain(
      'editor.status.field.title',
    );
    expect(
      canPublish({ ...base, descs: [{ lang: 'en', title: '   ' }] }).missingFieldKeys,
    ).toContain('editor.status.field.title');
  });

  it('flags each unset MANDATORY promulgation by name (OPTIONAL / set ones are fine)', () => {
    const result = canPublish({
      ...base,
      promulgations: [
        {
          type: { typeId: 'navtex', serviceId: 'navtex', name: 'NAVTEX', requirement: 'MANDATORY' },
          promulgate: false,
          text: 'A text',
        } as BasePromulgation,
        {
          type: { typeId: 'tw', serviceId: 'tw', name: 'Twitter', requirement: 'OPTIONAL' },
          promulgate: false,
        },
        {
          type: { typeId: 'audio', serviceId: 'audio', name: 'Audio', requirement: 'MANDATORY' },
          promulgate: true,
        },
      ],
    });
    expect(result.ok).toBe(false);
    expect(result.missingPromulgations).toEqual(['NAVTEX']);
    expect(result.promulgationsWithoutText).toEqual([]);
  });

  it('tells an unset MANDATORY channel that lacks its text from one that is only unticked', () => {
    const required = (serviceId: string, name: string) => ({
      type: { typeId: serviceId, serviceId, name, requirement: 'MANDATORY' as const },
      promulgate: false,
    });
    const result = canPublish({
      ...base,
      // Which field holds the text of a service a country has added is not known.
      promulgations: [required('audio', 'Audio'), required('country', 'Country channel')],
    });
    expect(result.ok).toBe(false);
    expect(result.promulgationsWithoutText).toEqual(['Audio']);
    expect(result.missingPromulgations).toEqual(['Country channel']);
  });

  describe('the ID of a series numbered by hand', () => {
    const typed = { seriesId: 's', numberSequenceType: 'MANUAL' };
    const formatted = { ...typed, shortFormat: 'A/${number}' };

    it('flags a missing or blank ID where the editor types the whole ID', () => {
      expect(canPublish({ ...base, messageSeries: typed }).missingFieldKeys).toEqual([
        'editor.field.shortId',
      ]);
      expect(canPublish({ ...base, messageSeries: typed, shortId: ' ' }).ok).toBe(false);
      expect(canPublish({ ...base, messageSeries: typed, shortId: 'B-1' }).ok).toBe(true);
    });

    it('flags a missing number where the ID is made from it', () => {
      expect(canPublish({ ...base, messageSeries: formatted }).missingFieldKeys).toEqual([
        'editor.field.number',
      ]);
      expect(canPublish({ ...base, messageSeries: formatted, number: 7 }).ok).toBe(true);
      expect(canPublish({ ...base, messageSeries: formatted, shortId: 'A/7' }).ok).toBe(true);
    });

    it.each(['YEARLY', 'CONTINUOUS', 'NONE'])('asks for no ID in a %s series', (type) => {
      const messageSeries = { seriesId: 's', numberSequenceType: type };
      expect(canPublish({ ...base, messageSeries }).ok).toBe(true);
    });
  });

  it('is ok when there are no promulgations at all', () => {
    expect(canPublish({ ...base, promulgations: [] }).ok).toBe(true);
  });
});
