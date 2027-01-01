import { describe, expect, it } from 'vitest';

import { fileCount, filePlaces, languageTag, type DocumentDesc } from './file-holder';

const file = (lang: string, heldBy = lang): DocumentDesc => ({
  lang,
  fileName: `${heldBy}.pdf`,
  servedBy: 'FILE',
  fileHeldBy: heldBy,
});
const link = (lang: string, heldBy: string | null = null): DocumentDesc => ({
  lang,
  servedBy: 'LINK',
  fileHeldBy: heldBy,
});
const none = (lang: string): DocumentDesc => ({ lang, servedBy: null, fileHeldBy: null });

/** The places in short: the languages, the file, and where an upload goes. */
const short = (descs: readonly DocumentDesc[], oneFile: boolean) =>
  filePlaces(descs, oneFile).map((place) => [
    place.langs.join(),
    place.fileName,
    place.readers.join(),
    place.uploadLang,
  ]);

describe('filePlaces', () => {
  it.each([
    [
      'one file, filed under the second',
      true,
      [file('da', 'en'), file('en')],
      [['da,en', 'en.pdf', 'da,en', 'en']],
    ],
    ['one file, none yet', true, [none('da'), none('en')], [['da,en', undefined, 'da,en', 'da']]],
    [
      'a file each, none yet',
      false,
      [none('da'), none('en')],
      [
        ['da', undefined, 'da', 'da'],
        ['en', undefined, 'en', 'en'],
      ],
    ],
    [
      'two files under one file for all',
      true,
      [file('da'), file('en')],
      [
        ['da', 'da.pdf', 'da', 'da'],
        ['en', 'en.pdf', 'en', 'en'],
      ],
    ],
    [
      'a shared file under a file each',
      false,
      [file('da'), file('en', 'da')],
      [['da,en', 'da.pdf', 'da,en', 'da']],
    ],
    // An upload takes away the link of the language it is sent for, so it is sent for the other one.
    [
      'a link where the file is filed',
      false,
      [link('da', 'da'), file('en', 'da')],
      [['da,en', undefined, 'en', 'en']],
    ],
    ['links in every language', true, [link('da'), link('en')], [['da,en', undefined, '', 'da']]],
  ] as const)('%s', (_case, oneFile, descs, places) => {
    expect(short(descs, oneFile)).toEqual(places);
  });

  it('takes a file name without a file for no file', () => {
    const [place] = filePlaces([{ ...none('da'), fileName: 'tailored.pdf' }], false);
    expect(place.holder).toBeUndefined();
    expect(place.fileName).toBeUndefined();
  });

  /** A server that says neither is read as one that says there is nothing. */
  it('reads absent fields as null', () => {
    expect(filePlaces([{ lang: 'da' }], false)).toEqual(filePlaces([none('da')], false));
  });
});

describe('fileCount', () => {
  it.each([
    ['one file', true, [file('da'), file('en', 'da')], 'one'],
    ['one file still to come', true, [none('da'), none('en')], 'one'],
    ['no language yet, one file', true, [], 'one'],
    ['no language yet, a file each', false, [], 'each'],
    ['two files under one file for all', true, [file('da'), file('en')], 'each'],
    ['a shared file under a file each', false, [file('da'), file('en', 'da')], 'one'],
    ['a file each', false, [file('da'), none('en')], 'each'],
    ['one language with a file of its own', false, [file('da')], 'each'],
    ['a link beside the file', true, [file('da'), link('en', 'da')], undefined],
    [
      'two languages that share and one that does not',
      false,
      [file('da'), file('en', 'da'), file('kl')],
      undefined,
    ],
  ] as const)('%s', (_case, oneFile, descs, count) => {
    expect(fileCount(filePlaces(descs, oneFile), oneFile)).toBe(count);
  });
});

it('names the languages of a row', () => {
  expect(languageTag(['da', 'en'])).toBe('DA, EN');
});
