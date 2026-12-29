import { UrlSerializer } from '@angular/router';
import { appConfig } from '../app.config';
import { TeaserUrlSerializer } from './teaser-url-serializer';

describe('TeaserUrlSerializer', () => {
  const serializer = new TeaserUrlSerializer();
  const read = (url: string) => serializer.serialize(serializer.parse(url));

  it('reads the teaser without its query and fragment when one of them cannot be decoded', () => {
    for (const url of [
      '/teaser?lang=%',
      '/teaser/?lang=%',
      '/teaser?lang=da&area=%E0%A4',
      '/teaser?%zz',
      '/teaser#%',
      '/teaser?lang=da#%',
    ]) {
      expect(read(url), url).toBe('/teaser');
    }
  });

  it('keeps the query and the fragment of a teaser address that can be read', () => {
    expect(serializer.parse('/teaser?lang=da&area=x%20y').queryParams).toEqual({
      lang: 'da',
      area: 'x y',
    });
    expect(read('/teaser?lang=da#top')).toBe('/teaser?lang=da#top');
  });

  it('leaves every other address that cannot be decoded to the router', () => {
    for (const url of ['/messages/map?area=%', '/?lang=%', '/teaser/x?lang=%', '/teasers#%']) {
      expect(() => serializer.parse(url), url).toThrow(URIError);
    }
  });

  it("is the site's own", () => {
    expect(appConfig.providers).toContainEqual({
      provide: UrlSerializer,
      useClass: TeaserUrlSerializer,
    });
  });
});
