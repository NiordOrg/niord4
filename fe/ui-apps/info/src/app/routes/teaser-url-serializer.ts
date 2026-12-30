import { Injectable } from '@angular/core';
import { DefaultUrlSerializer, UrlTree } from '@angular/router';
import { TEASER_PATH } from './hash-url';

/**
 * Reads an address as the router does, except that an address on the teaser always reads as the
 * teaser.
 *
 * The router cannot read an address whose query or fragment is not valid percent-encoding, and
 * goes on as if it were the site's root, which leads to the message list. The teaser is the one
 * page another site may frame, and such a frame must show the teaser and nothing else, so there
 * the part that cannot be read is dropped instead: the teaser without its query and fragment.
 * Every other address is the router's own business.
 */
@Injectable()
export class TeaserUrlSerializer extends DefaultUrlSerializer {
  override parse(url: string): UrlTree {
    try {
      return super.parse(url);
    } catch (err) {
      if (TEASER_PATH.test(url.split(/[?#]/, 1)[0])) return super.parse('/teaser');
      throw err;
    }
  }
}
