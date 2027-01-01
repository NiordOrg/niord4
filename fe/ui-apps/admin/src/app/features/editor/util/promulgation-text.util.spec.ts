import { describe, expect, it } from 'vitest';

import type { BasePromulgation } from '../../messages/models/message.model';
import { channelsNotStored } from './promulgation-text.util';

const channel = (serviceId: string, promulgate: boolean, extra: object = {}) =>
  ({
    type: { typeId: serviceId, serviceId, name: serviceId.toUpperCase() },
    promulgate,
    ...extra,
  }) as unknown as BasePromulgation;

describe('channelsNotStored', () => {
  it('names every ticked channel without a text, whatever its requirement', () => {
    const mandatory = channel('twitter', true, { tweet: ' ' });
    expect(
      channelsNotStored(
        [
          channel('audio', true),
          { ...mandatory, type: { ...mandatory.type, requirement: 'MANDATORY' } },
          channel('navtex', true, { transmitters: { Skagen: false } }),
          channel('safetynet', true),
        ],
        [],
      ),
    ).toEqual(['AUDIO', 'TWITTER', 'NAVTEX', 'SAFETYNET']);
  });

  it('names none that a save stores, that is not ticked, or whose text is not known here', () => {
    expect(
      channelsNotStored(
        [
          channel('navtex', true, { transmitters: { Skagen: true } }),
          channel('safetynet', true, { areaName: 'NAVAREA I' }),
          channel('audio', false),
          channel('twitter', true, { tweet: 'A' }),
          channel('country', true),
        ],
        [],
      ),
    ).toEqual([]);
  });

  it('adds what the saves left out, unless the channel is ticked now', () => {
    const now = [channel('audio', false), channel('twitter', true, { tweet: 'A' })];
    expect(channelsNotStored(now, ['AUDIO', 'TWITTER'])).toEqual(['AUDIO']);
    expect(channelsNotStored([channel('audio', true)], ['AUDIO'])).toEqual(['AUDIO']);
    expect(channelsNotStored(undefined, [])).toEqual([]);
  });
});
