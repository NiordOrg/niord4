import { SecurityContext } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { DomSanitizer } from '@angular/platform-browser';
import { type MockInstance, vi } from 'vitest';

import { MESSAGE_HTML_CLASSES } from './message-html-classes';
import { MESSAGE_HTML_ELEMENTS } from './message-html-elements';
import { MessageHtmlSanitizer } from './message-html-sanitizer';

/**
 * The text a fragment renders. The sanitiser's own serialiser writes non-ASCII as a character
 * reference and the DOM's writes the character, so a spec about the text reads the text.
 */
function textOf(html: string): string {
  return new DOMParser().parseFromString(html, 'text/html').body.textContent ?? '';
}

/** The elements of a fragment that match a selector. */
function select(html: string, selector: string): Element[] {
  return [...new DOMParser().parseFromString(html, 'text/html').body.querySelectorAll(selector)];
}

describe('MessageHtmlSanitizer', () => {
  let service: MessageHtmlSanitizer;

  beforeEach(() => {
    TestBed.configureTestingModule({});
    service = TestBed.inject(MessageHtmlSanitizer);
  });

  it('answers with an empty string for nothing to render', () => {
    expect(service.sanitizeToString(null)).toBe('');
    expect(service.sanitizeToString(undefined)).toBe('');
    expect(service.sanitizeToString('')).toBe('');
  });

  it('keeps ordinary text marks', () => {
    const result = service.sanitizeToString('<p>Hello <strong>world</strong></p>');
    expect(result).toContain('<p>');
    expect(result).toContain('<strong>');
    expect(result).toContain('world');
  });

  it('drops script elements and their content', () => {
    const result = service.sanitizeToString('<p>Safe</p><script>alert("xss")</script>');
    expect(result).not.toContain('<script');
    expect(result).not.toContain('alert');
    expect(result).toContain('Safe');
  });

  it('drops event attributes', () => {
    expect(service.sanitizeToString('<img src="x" onerror="alert(1)">')).not.toContain('onerror');
  });

  it('neutralises a javascript: URL and keeps the link text', () => {
    expect(service.sanitizeToString('<a href="javascript:alert(1)">click</a>')).toBe(
      '<a>click</a>',
    );
  });

  it('neutralises a javascript: URL on an element that also carries a kept declaration', () => {
    const result = service.sanitizeToString(
      '<a href="javascript:alert(1)" style="text-align: center">click</a>',
    );
    expect(result).toBe('<a style="text-align: center">click</a>');
  });

  // The message-HTML stylesheet styles the position tables by class, so the classes an editor
  // writes are the contract; these are the ones the shipped notices carry.
  describe('the class vocabulary the shared stylesheet renders', () => {
    it('keeps a position table with its row and cell classes', () => {
      const result = service.sanitizeToString(
        '<table class="position-table"><tr class="underline">' +
          '<td class="pos-index">1</td><td class="pos-col">55&deg; N</td></tr></table>',
      );
      expect(result).toContain('class="position-table"');
      expect(result).toContain('class="underline"');
      expect(result).toContain('class="pos-index"');
      expect(result).toContain('class="pos-col"');
      expect(textOf(result)).toContain('55° N');
    });

    it('keeps a multi-class table', () => {
      const result = service.sanitizeToString(
        '<table class="no-border condensed"><tbody><tr><td class="underline">x</td></tr></tbody></table>',
      );
      expect(result).toContain('class="no-border condensed"');
      expect(result).toContain('class="underline"');
    });

    it('keeps a no-wrap span', () => {
      const result = service.sanitizeToString('<span class="no-wrap">55° 43.2\' N</span>');
      expect(result).toContain('class="no-wrap"');
      expect(textOf(result)).toContain("55° 43.2' N");
    });

    it('keeps the lists and the repository images a message carries', () => {
      const result = service.sanitizeToString(
        '<ul class="positions"><li><p>one</p><p>two</p></li></ul>' +
          '<img src="/rest/repo/file/messages/a.png">',
      );
      expect(result).toContain('class="positions"');
      expect(result).toContain('<li>');
      expect(result).toContain('src="/rest/repo/file/messages/a.png"');
    });

    it('keeps a class the message already carried alongside a kept declaration', () => {
      const result = service.sanitizeToString(
        '<p class="no-wrap" style="text-align: justify">Position 1</p>',
      );
      expect(result).toContain('class="no-wrap"');
      expect(result).toContain('text-align: justify');
      expect(result).toContain('Position 1');
    });
  });

  // The seven properties the shipped messages actually carry in a `style` attribute. Two of them
  // are an editor's decision about the text and are kept; the other five are residue of a paste
  // out of a word processor and would override the site's own type scale.
  describe('the seven properties the messages carry', () => {
    it('keeps a justified paragraph', () => {
      const result = service.sanitizeToString(
        '<p style="text-align: justify;">Indtil videre er der etableret et restriktionsområde.</p>',
      );
      expect(result).toContain('style="text-align: justify"');
      expect(result).toContain('Indtil videre');
    });

    it('keeps an indented paragraph', () => {
      const result = service.sanitizeToString(
        '<p style="padding-left: 30px;"><strong>19. - 20. september 2026</strong></p>',
      );
      expect(result).toContain('style="padding-left: 30px"');
      expect(result).toContain('<strong>');
    });

    it('keeps both when one element carries both', () => {
      const result = service.sanitizeToString(
        '<p style="padding-left: 30px; text-align: justify;">both</p>',
      );
      expect(result).toContain('style="padding-left: 30px; text-align: justify"');
    });

    it('drops the five a word processor left behind, and keeps the text', () => {
      const result = service.sanitizeToString(
        '<p style="margin: 0cm 0cm 2.25pt 0cm;">' +
          '<span style="font-size: 8.5pt; font-family: \'Verdana\',sans-serif; color: black;">' +
          'Der kan forekomme opankrede skydemål i området.</span></p>' +
          '<span style="background-color: #ffffff;">,</span>' +
          '<span style="color: #000000;">Oplysning om skydning</span>',
      );
      expect(result).not.toContain('style=');
      expect(result).not.toContain('margin');
      expect(result).not.toContain('font-size');
      expect(result).not.toContain('font-family');
      expect(result).not.toContain('Verdana');
      expect(result).not.toContain('color');
      expect(result).not.toContain('#ffffff');
      expect(result).toContain('Der kan forekomme opankrede skydem');
      expect(result).toContain('Oplysning om skydning');
    });

    it('drops an empty style attribute without leaving a class behind', () => {
      const result = service.sanitizeToString('<p style="">text</p>');
      expect(result).toBe('<p>text</p>');
    });

    it('drops a style attribute whose declarations are all malformed', () => {
      const result = service.sanitizeToString('<p style="padding-left;text-align">text</p>');
      expect(result).toBe('<p>text</p>');
    });
  });

  describe('the values the two allowed properties accept', () => {
    it('accepts the four alignment keywords, whatever their case', () => {
      for (const alignment of ['left', 'right', 'center', 'justify']) {
        expect(service.sanitizeToString(`<p style="text-align: ${alignment}">x</p>`)).toContain(
          `text-align: ${alignment}`,
        );
      }
      expect(service.sanitizeToString('<p style="TEXT-ALIGN: JUSTIFY">x</p>')).toContain(
        'text-align: justify',
      );
    });

    it('drops an alignment keyword that is not one of the four', () => {
      expect(service.sanitizeToString('<p style="text-align: end">x</p>')).not.toContain('style=');
      expect(service.sanitizeToString('<p style="text-align: inherit">x</p>')).not.toContain(
        'style=',
      );
    });

    it('accepts a length in each unit a word processor emits', () => {
      for (const length of ['30px', '2rem', '1.5em', '18pt', '1cm']) {
        expect(service.sanitizeToString(`<p style="padding-left: ${length}">x</p>`)).toContain(
          `padding-left: ${length}`,
        );
      }
    });

    it('drops an indent wider than the cap, in whatever unit it is written', () => {
      for (const length of ['161px', '11rem', '11em', '121pt', '5cm']) {
        expect(service.sanitizeToString(`<p style="padding-left: ${length}">x</p>`)).not.toContain(
          'style=',
        );
      }
      expect(service.sanitizeToString('<p style="padding-left: 160px">x</p>')).toContain(
        'padding-left: 160px',
      );
    });

    it('drops a negative, a unitless and a percentage indent', () => {
      for (const length of ['-30px', '30', '50%', '0']) {
        expect(service.sanitizeToString(`<p style="padding-left: ${length}">x</p>`)).not.toContain(
          'style=',
        );
      }
    });

    it('drops an expression()', () => {
      const result = service.sanitizeToString(
        '<p style="padding-left: expression(alert(1)); text-align: expression(alert(2))">x</p>',
      );
      expect(result).toBe('<p>x</p>');
      expect(result).not.toContain('expression');
    });

    it('drops a url()', () => {
      const result = service.sanitizeToString(
        '<p style="padding-left: url(javascript:alert(1)); background: url(//evil/x.png)">x</p>',
      );
      expect(result).toBe('<p>x</p>');
      expect(result).not.toContain('url(');
    });

    it('drops a calc() and a var()', () => {
      const result = service.sanitizeToString(
        '<p style="padding-left: calc(100% - 2px); text-align: var(--x)">x</p>',
      );
      expect(result).toBe('<p>x</p>');
    });

    it('drops a declaration that tries to close the attribute', () => {
      const result = service.sanitizeToString(
        '<p style=\'padding-left: 30px" onmouseover="alert(1)\'>x</p>',
      );
      expect(result).not.toContain('onmouseover');
      expect(result).not.toContain('alert');
    });
  });

  describe('an element the sanitiser removes', () => {
    // The sanitiser drops an element it does not know but hoists its children, so every element
    // after it moves up: a mark that travels WITH the element is the only one that still fits.
    // `<o:p>`, which a paste out of a word processor leaves behind, is taken out before the
    // sanitiser sees it; `<blink>` is left for the sanitiser to drop.
    it('does not shift the marks of the elements around it', () => {
      const result = service.sanitizeToString(
        '<p style="text-align: justify">first</p>' +
          '<o:p>hoisted</o:p>' +
          '<p style="padding-left: 30px">second</p>' +
          '<o:p><span style="text-align: center">nested</span></o:p>' +
          '<blink style="padding-left: 30px"><span style="text-align: left">blinked</span></blink>' +
          '<p style="text-align: right">third</p>',
      );
      expect(result).toContain('<p style="text-align: justify">first</p>');
      expect(result).toContain('<p style="padding-left: 30px">second</p>');
      expect(result).toContain('<span style="text-align: center">nested</span>');
      expect(result).toContain('<span style="text-align: left">blinked</span>');
      expect(result).toContain('<p style="text-align: right">third</p>');
      expect(result).not.toContain('o:p');
      expect(result).not.toContain('blink>');
      expect(result).toContain('hoisted');
    });

    it('takes its own mark with it', () => {
      const result = service.sanitizeToString(
        '<blink style="padding-left: 30px">gone</blink><p>kept</p>',
      );
      expect(result).not.toContain('style=');
      expect(result).not.toContain('class=');
      expect(result).toContain('gone');
      expect(result).toContain('<p>kept</p>');
    });

    it('does not leave a mark on a message that forged one', () => {
      const result = service.sanitizeToString(
        '<p class="niord-inline-style-0">forged</p><p style="padding-left: 30px">real</p>',
      );
      expect(result).toContain('<p>forged</p>');
      expect(result).toContain('<p style="padding-left: 30px">real</p>');
      expect(result).not.toContain('niord-inline-style');
    });
  });

  // The stored messages carry what earlier editors left in them: the comments and data attributes
  // of the position lists, a word processor's `<o:p>`, TinyMCE's and AngularJS's attributes. The
  // sanitiser drops all of it and warns each time, which buries a warning about markup nobody
  // expected under hundreds of these; they are taken out before it, with the same result.
  describe('what earlier editors left in the markup', () => {
    let dom: DomSanitizer;
    let warn: MockInstance<typeof console.warn>;

    beforeEach(() => {
      dom = TestBed.inject(DomSanitizer);
      warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    });

    afterEach(() => warn.mockRestore());

    /** Angular's own result for the markup, and the warnings it gave producing it. */
    function sanitizedByAngular(html: string): { result: string; warnings: number } {
      warn.mockClear();
      const result = dom.sanitize(SecurityContext.HTML, html) ?? '';
      const warnings = warn.mock.calls.length;
      warn.mockClear();
      return { result, warnings };
    }

    const leftovers: [string, string][] = [
      ['a comment', "<p>1</p><!-- from position --><p>55° 30,0' N</p><!-- to position -->"],
      ['what a word processor writes as a comment', '<?xml:namespace prefix="o" ?><p>x</p>'],
      [
        'the data attributes of a position',
        '<span data-latitude="55.5" data-longitude="10.25">55° 30,0\' N</span>',
      ],
      ['an id', '<p id="section-1">x</p>'],
      ['a TinyMCE attribute', '<span mce-data-marked="1">x</span>'],
      ['AngularJS attributes', '<div ng-if="part.descs" ng-bind-html="part.descs">x</div>'],
      [
        'a caption attribute',
        '<table caption="Positions"><tbody><tr><td>1</td></tr></tbody></table>',
      ],
      [
        'a publication reference',
        '<a publication="800d2c57-672a-494a-81dd-90d1c6480b32" href="https://example.org/p">[J. no. 1].</a>',
      ],
      [
        'the attributes of a case-system link',
        '<a href="https://example.org/case?recno=1" VerID="7" recno="575780">case</a>',
      ],
      [
        'the elements a word processor writes',
        '<p>Skydning<o:p>&nbsp;</o:p></p><o:p><strong>nested</strong> <o:p>twice</o:p></o:p>',
      ],
      [
        'the AngularJS directive that was saved with its message part',
        '<render-message-part part="part" subject="true"><div>x</div></render-message-part>',
      ],
    ];

    for (const [what, html] of leftovers) {
      it(`removes ${what} as the sanitiser does, without its warning`, () => {
        const angular = sanitizedByAngular(html);
        expect(angular.warnings).toBeGreaterThan(0);

        expect(service.sanitizeToString(html)).toBe(angular.result);
        expect(warn).not.toHaveBeenCalled();
      });
    }

    it('removes them in the same parse that records a kept declaration', () => {
      const result = service.sanitizeToString(
        '<p style="padding-left: 30px" data-latitude="55.5" id="p1">x<o:p></o:p></p><!-- c -->',
      );
      expect(result).toBe('<p style="padding-left: 30px">x</p>');
      expect(warn).not.toHaveBeenCalled();
    });

    it('reads the markup as the sanitiser does, keeping a leading line break', () => {
      const html = '\n<p data-latitude="55.5">x</p>';
      expect(service.sanitizeToString(html)).toBe(sanitizedByAngular(html).result);
    });

    it('still removes a script, an event attribute and a javascript: URL beside them, and warns', () => {
      const html =
        '<p data-latitude="55.5">a</p><o:p><script>alert("xss")</script></o:p>' +
        '<img src="x" onerror="alert(1)" id="i"><a href="javascript:alert(2)" id="l">click</a>';
      const angular = sanitizedByAngular(html);

      const result = service.sanitizeToString(html);
      expect(result).toBe(angular.result.replace(' href="unsafe:javascript:alert(2)"', ''));
      expect(result).not.toContain('<script');
      expect(result).not.toContain('alert("xss")');
      expect(result).not.toContain('onerror');
      expect(result).toContain('<a>click</a>');
      const warnings = warn.mock.calls.map(([message]) => String(message));
      expect(warnings.some((w) => w.includes('sanitizing HTML stripped some content'))).toBe(true);
      expect(warnings.some((w) => w.includes('sanitizing unsafe URL value'))).toBe(true);
    });

    it('still warns about an element nobody expected', () => {
      service.sanitizeToString(
        '<p data-latitude="55.5">a</p><iframe src="https://example.com"></iframe>',
      );
      expect(warn).toHaveBeenCalledTimes(1);
    });

    // Taking `<o:p>` out of `<h1><o:p><h2>` leaves `<h1><h2>`, which the parser reads as two
    // headings side by side: the sanitiser would be handed a different tree.
    it('leaves a leftover whose removal would change how the markup parses', () => {
      const html = '<h1><o:p><h2 data-end="1">x</h2></o:p></h1>';
      const angular = sanitizedByAngular(html);

      expect(service.sanitizeToString(html)).toBe(angular.result);
      expect(warn).toHaveBeenCalled();
    });

    // In a browser a field inside a form stands in for the form's own property of the same name, so
    // `form.attributes` or `form.classList` may be an input that a pass reading them trips over.
    // The DOM these specs run on does not do that, so here the result is only compared.
    it('reads nothing off a form, whose fields can stand in for its properties', () => {
      const html =
        '<form style="text-align: center" data-x="1"><input name="attributes">' +
        '<input name="classList"><input name="nodeName"><p data-latitude="55.5">x</p></form>';
      expect(service.sanitizeToString(html)).toBe(sanitizedByAngular(html).result);
    });

    describe('markup with none of them', () => {
      let parse: MockInstance<DOMParser['parseFromString']>;

      beforeEach(() => {
        // The sanitiser builds its parser on first use; build it before counting.
        dom.sanitize(SecurityContext.HTML, '<p>x</p>');
        parse = vi.spyOn(DOMParser.prototype, 'parseFromString');
      });

      afterEach(() => parse.mockRestore());

      /** How often the markup is parsed on its way through a sanitiser. */
      function parsesOf(sanitize: () => unknown): number {
        parse.mockClear();
        sanitize();
        return parse.mock.calls.length;
      }

      it('is parsed no more often than the sanitiser alone parses it', () => {
        const html = "<p>Hello <strong>world</strong></p><ul><li>55° 30,0' N</li></ul>";
        const alone = parsesOf(() => dom.sanitize(SecurityContext.HTML, html));

        expect(parsesOf(() => service.sanitizeToString(html))).toBe(alone);
        // The count sees the preparing pass where there is one.
        const leftover = '<p data-latitude="55.5">x</p>';
        expect(parsesOf(() => service.sanitizeToString(leftover))).toBeGreaterThan(
          parsesOf(() => dom.sanitize(SecurityContext.HTML, leftover)),
        );
      });
    });
  });

  // Both applications' stylesheets carry global utilities, and a class out of a message reaches
  // them as surely as one out of a template.
  describe('a class outside the vocabulary', () => {
    it('is dropped, so a message cannot lay itself over the page', () => {
      const result = service.sanitizeToString(
        '<div class="fixed inset-0 z-50 bg-surface-0"><p>Log in again</p></div>',
      );
      expect(result).not.toContain('class=');
      expect(result).not.toContain('fixed');
      expect(textOf(result)).toContain('Log in again');
    });

    it('is dropped beside a class the vocabulary keeps', () => {
      const result = service.sanitizeToString(
        '<table class="position-table sr-only"><tr><td class="pos-col hidden">1</td></tr></table>',
      );
      expect(select(result, 'table')[0].getAttribute('class')).toBe('position-table');
      expect(select(result, 'td')[0].getAttribute('class')).toBe('pos-col');
    });

    it('is dropped on an element that also carries a kept declaration', () => {
      const result = service.sanitizeToString(
        '<p class="absolute top-0" style="padding-left: 30px">indented</p>',
      );
      expect(result).toBe('<p style="padding-left: 30px">indented</p>');
    });

    it('keeps every class of the vocabulary', () => {
      for (const name of MESSAGE_HTML_CLASSES) {
        expect(select(service.sanitizeToString(`<p class="${name}">x</p>`), 'p')[0].className).toBe(
          name,
        );
      }
    });
  });

  // A link that opens a new tab hands the opened page `window.opener` unless it says otherwise,
  // and `rel="opener"` says it outright.
  describe('a link that names a target', () => {
    it('is given noopener and noreferrer', () => {
      const [link] = select(
        service.sanitizeToString('<a href="https://example.com" target="_blank">x</a>'),
        'a',
      );
      expect(link.getAttribute('rel')).toBe('noopener noreferrer');
      expect(link.getAttribute('target')).toBe('_blank');
      expect(link.getAttribute('href')).toBe('https://example.com');
    });

    it('loses a rel that would hand the opened page this one', () => {
      const [link] = select(
        service.sanitizeToString(
          '<a href="https://example.com" target="_blank" rel="opener">x</a>',
        ),
        'a',
      );
      expect(link.getAttribute('rel')).toBe('noopener noreferrer');
    });

    it('is given it whatever the target is called', () => {
      const [link] = select(
        service.sanitizeToString('<a href="https://example.com" target="chart">x</a>'),
        'a',
      );
      expect(link.getAttribute('rel')).toBe('noopener noreferrer');
    });

    it('is given it on an element that also carries a kept declaration', () => {
      const [link] = select(
        service.sanitizeToString(
          '<a href="https://example.com" target="_blank" rel="opener" style="text-align: center">x</a>',
        ),
        'a',
      );
      expect(link.getAttribute('rel')).toBe('noopener noreferrer');
      expect(link.getAttribute('style')).toBe('text-align: center');
    });

    it('leaves a link without a target as it was', () => {
      const html = '<a href="/rest/repo/file/a.pdf">x</a>';
      expect(service.sanitizeToString(html)).toBe(html);
    });
  });

  // The list is the backend's too (`MessageHtmlCleaner`): a message looks the same here, in a mail
  // and in print.
  describe('the list of elements a message may hold', () => {
    /** Each kind of formatting the rich-text editor writes, and what the templates write. */
    const ordinary = [
      'Skagen Havn. Entrance obstructed.',
      '<p>A <strong>bold</strong>, <em>italic</em>, <u>underlined</u> and <s>struck</s> word<br>and a line</p>',
      '<p><mark>Highlighted</mark>, <code>code</code>, H<sub>2</sub>O, 5 m<sup>2</sup></p>',
      '<h1>1</h1><h2>2</h2><h3>3</h3><h4>4</h4><h5>5</h5><h6>6</h6>',
      '<ul><li><p>first</p></li><li><p>second</p><ol start="3" type="a"><li><p>nested</p></li></ol></li></ul>',
      '<blockquote><p>A quotation</p></blockquote><hr><pre><code>lines\n  of code</code></pre>',
      '<p style="text-align: right">right</p><h2 style="text-align: center">centre</h2>',
      '<p style="padding-left: 40px">in</p><p style="padding-left: 2em; text-align: justify">further in</p>',
      '<table class="condensed no-border"><tbody><tr class="underline"><th colspan="2" rowspan="1"><p>Period</p></th></tr>' +
        '<tr><td colspan="1" rowspan="1" class="underline" style="text-align: right"><p>1</p></td><td><p>2</p></td></tr></tbody></table>',
      '<table width="100%" border="1" cellpadding="3" cellspacing="0" align="center"><caption>Tides</caption>' +
        '<colgroup><col span="2" width="5cm"></colgroup><thead><tr><th scope="col">h</th></tr></thead>' +
        '<tbody><tr><td nowrap="" valign="top">c</td></tr></tbody></table>',
      '<p><span class="no-wrap">Skagen Havn</span> <span lang="fr" dir="ltr" title="t">quai</span></p>',
      '<ul class="positions"><li>55° 42.0\'N - 012° 36.0\'E</li></ul>',
      '<table class="position-table"><tbody><tr><td class="pos-index">1)</td><td class="pos-col">55° 42.0\'N</td></tr></tbody></table>',
      '<p><a href="https://example.com/x?a=1&amp;b=2" title="t">web</a> <a href="mailto:a@example.com">mail</a></p>',
      '<p><a target="_blank" rel="noopener noreferrer" href="https://example.com">new window</a></p>',
      '<p><img src="/rest/repo/file/messages/a/ab/uid/1/chart.png" alt="Chart" title="t" width="200" height="5cm"></p>',
      '<p><img src="data:image/png;base64,iVBORw0KGgo="></p>',
      '<dl><dt>term</dt><dd>meaning</dd></dl><p><del>old</del><ins>new</ins> <small>small</small> <q>q</q> <cite>c</cite> <b>b</b> <i>i</i> <strike>x</strike></p>',
    ];

    for (const html of ordinary) {
      it(`leaves an ordinary text as it was written: ${html.slice(0, 40)}`, () => {
        // Compared as the page reads it: the sanitiser writes some characters as references.
        const { body } = new DOMParser().parseFromString(
          service.sanitizeToString(html),
          'text/html',
        );
        expect(body.innerHTML).toBe(html);
      });
    }

    it('keeps every element of the list', () => {
      // A part of a table stands only in a table; the texts above hold them.
      const inTable = /^(?:caption|col|colgroup|tbody|td|tfoot|th|thead|tr)$/;
      for (const name of Object.keys(MESSAGE_HTML_ELEMENTS).filter((n) => !inTable.test(n))) {
        expect(select(service.sanitizeToString(`<${name}>`), name)).toHaveLength(1);
      }
    });

    it('turns a block that is not on the list into a plain one and keeps its words', () => {
      expect(service.sanitizeToString('<dialog open>a</dialog>b')).toBe('<div>a</div>b');
      expect(service.sanitizeToString('<section>a</section><article>b</article>')).toBe(
        '<div>a</div><div>b</div>',
      );
      expect(service.sanitizeToString('<details open><summary>a</summary>b</details>')).toBe(
        '<div><div>a</div>b</div>',
      );
      expect(
        service.sanitizeToString('<center style="text-align: right" lang="da">a</center>'),
      ).toBe('<div lang="da" style="text-align: right">a</div>');
    });

    it('takes the tag of any other element and keeps its words', () => {
      expect(service.sanitizeToString('a<font color="red">b <kbd>c</kbd></font>d')).toBe('ab cd');
    });

    it('drops a drawing and an embedded document with their content', () => {
      expect(
        service.sanitizeToString(
          '<p>before</p><svg><text>drawn</text></svg><math><mi>x</mi></math>' +
            '<iframe>frame</iframe><object>object</object><p>after</p>',
        ),
      ).toBe('<p>before</p><p>after</p>');
    });

    it('keeps the words after a drawing that is never closed', () => {
      expect(textOf(service.sanitizeToString('Buoy <svg> off station'))).toBe('Buoy  off station');
    });

    // An end tag closes only an element that started before it.
    for (const name of ['svg', 'math', 'iframe', 'object']) {
      it(`keeps the words after a ${name} that is not closed when an end tag stands before it`, () => {
        const result = service.sanitizeToString(`Buoy</${name}> 7 <${name}>off station`);
        expect(textOf(result).replace(/\s+/g, ' ')).toBe('Buoy 7 off station');
      });
    }

    it('drops an attribute that is not on the list', () => {
      expect(
        service.sanitizeToString('<p hidden tabindex="1" role="alert" aria-label="x">a</p>'),
      ).toBe('<p>a</p>');
      expect(
        service.sanitizeToString(
          '<table bgcolor="red"><tbody><tr><td height="9">a</td></tr></tbody></table>',
        ),
      ).toBe('<table><tbody><tr><td>a</td></tr></tbody></table>');
    });

    it('keeps a link of an allowed scheme and a relative one, and the text of any other', () => {
      for (const href of [
        'http://example.com/',
        'https://example.com/',
        'mailto:a@example.com',
        'tel:+4512345678',
        '/rest/repo/file/a.pdf#page=7',
        '//example.com/x',
        '#top',
      ]) {
        expect(service.sanitizeToString(`<a href="${href}">x</a>`)).toBe(`<a href="${href}">x</a>`);
      }
      for (const href of ['ftp://example.com/x', 'sms:12345678', 'data:text/html,x', 'app:x']) {
        expect(service.sanitizeToString(`<a href="${href}">x</a>`)).toBe('<a>x</a>');
      }
    });

    it('keeps a value within its limits and drops the attribute beyond them', () => {
      const cases: [string, string, boolean][] = [
        ['colspan', '100', true],
        ['colspan', '101', false],
        ['colspan', '0', false],
        ['rowspan', '99999999999999', false],
        ['width', '2000px', true],
        ['width', '2001', false],
        ['width', '100%', true],
        ['width', '101%', false],
        ['width', '50cm', true],
        ['width', '53cm', false],
        ['width', '*', false],
        ['align', 'center', true],
        ['align', 'float', false],
        ['valign', 'middle', true],
        ['valign', 'fixed', false],
        ['dir', 'rtl', true],
        ['dir', 'up', false],
      ];
      for (const [name, value, kept] of cases) {
        const [cell] = select(
          service.sanitizeToString(
            `<table><tbody><tr><td ${name}="${value}">a</td></tr></tbody></table>`,
          ),
          'td',
        );
        expect(cell.getAttribute(name), `${name}=${value}`).toBe(kept ? value : null);
      }
      expect(
        service.sanitizeToString('<table border="51" cellpadding="50"><tbody></tbody></table>'),
      ).toBe('<table cellpadding="50"><tbody></tbody></table>');
    });

    it('gives the same when its own result is sanitised again', () => {
      const once = service.sanitizeToString(
        '<dialog open><p class="fixed no-wrap" style="padding-left: 30px">a<font>b</font></p></dialog>',
      );
      expect(service.sanitizeToString(once)).toBe(once);
    });
  });

  // One text costs only its own formatting: an error here would take the page's rendering with it.
  describe('a text that cannot be shown with its formatting', () => {
    let warn: MockInstance<typeof console.warn>;

    beforeEach(() => {
      warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    });

    afterEach(() => warn.mockRestore());

    // The two reasons Angular's sanitiser gives up on a text and throws.
    for (const reason of ['the element is clobbered', 'the input is unstable']) {
      it(`is shown as its words when ${reason}`, () => {
        vi.spyOn(TestBed.inject(DomSanitizer), 'sanitize').mockImplementation(() => {
          throw new Error(`Failed to sanitize html because ${reason}: Buoy`);
        });

        const result = service.sanitizeToString(
          '<p>Buoy <b>off</b> station</p><script>code</script><p>Depth &lt; 5 m &amp; falling</p>',
        );

        expect(result).toBe('Buoy off station Depth &lt; 5 m &amp; falling');
        expect(warn).toHaveBeenCalledTimes(1);
        expect(String(warn.mock.calls[0])).not.toContain('Buoy');
      });
    }

    it('hands the sanitiser a form without the names of its fields', () => {
      const dom = vi.spyOn(TestBed.inject(DomSanitizer), 'sanitize');
      const html =
        '<form id="a"><p>Buoy</p><input name="firstChild"></form><input form="a" name="b">';

      expect(service.sanitizeToString(html)).toBe('<p>Buoy</p>');
      expect(String(dom.mock.calls[0][1])).not.toMatch(/ (?:name|id)=/);
    });

    // The fields of a form can stand in for the form's own properties, the ones a pass reads to
    // find its way through the text among them.
    for (const name of ['attributes', 'childNodes', 'firstChild', 'nextSibling', 'nodeName']) {
      it(`shows the words of a form with a field called ${name}`, () => {
        const html = `<form><p>Buoy <b>off</b> station</p><input name="${name}"></form><p>Unlit</p>`;

        const real = service.sanitizeToString(html);
        expect(textOf(real).replace(/\s+/g, '')).toBe('BuoyoffstationUnlit');

        // The words alone, as they are shown when the sanitiser refuses the form.
        vi.spyOn(TestBed.inject(DomSanitizer), 'sanitize').mockImplementation(() => {
          throw new Error('refused');
        });
        expect(service.sanitizeToString(html)).toBe('Buoy off station Unlit');
      });
    }

    for (const [what, html, words] of [
      ['a comment', 'Buoy <!-- off <b>station</b> and unlit', 'Buoy off station and unlit'],
      ['a declaration', 'Buoy <!off station', 'Buoy off station'],
      ['a style', '<p>Buoy</p><style>off <i>station</i>', 'Buoy off station'],
      ['a script', '<p>Buoy</p><script>off station', 'Buoy off station'],
      ['an embedded page', '<p>Buoy</p><iframe>off <i>station</i>', 'Buoy off station'],
      ['a template', '<p>Buoy</p><template><p>off</p> station', 'Buoy off station'],
      ['a comment in a template', 'Buoy <template>off <!-- station', 'Buoy off station'],
      [
        'a comment after a closed one',
        'Buoy <!-- a --> 7 <!-- off &amp; unlit',
        'Buoy 7 off &amp; unlit',
      ],
    ]) {
      it(`is shown as its words when it leaves ${what} open before some of them`, () => {
        expect(service.sanitizeToString(html)).toBe(words);
        expect(warn).toHaveBeenCalledTimes(1);
        expect(String(warn.mock.calls[0])).not.toContain('Buoy');
      });
    }

    it('keeps its formatting when what is left open holds no words, or all of it is closed', () => {
      expect(service.sanitizeToString('<p><b>Buoy</b></p><!-- ')).toBe('<p><b>Buoy</b></p>');
      expect(
        service.sanitizeToString(
          '<!--[if gte mso 9]><xml>x</xml><![endif]--><p><b>Buoy</b></p>' +
            '<style>p {}</style><template>x</template><!-- x -->',
        ),
      ).toBe('<p><b>Buoy</b></p>');
    });

    it('shows the words however many comments are left open inside each other', () => {
      const result = service.sanitizeToString('Buoy ' + '<!-- '.repeat(5000) + 'off station');
      expect(result).toMatch(/^Buoy .*off station$/);
    });

    it('is shown as its words when it is nested deeper than formatting is', () => {
      const nested = (depth: number) => '<div>'.repeat(depth) + 'Buoy' + '</div>'.repeat(depth);
      expect(service.sanitizeToString(nested(50))).toBe(nested(50));
      expect(service.sanitizeToString(nested(51))).toBe('Buoy');
      expect(warn).toHaveBeenCalledTimes(1);
      // Elements side by side are not nested.
      const list = '<ul>' + '<li>a<br></li>'.repeat(200) + '</ul>';
      expect(service.sanitizeToString(list)).toBe(list);
    });
  });

  describe('the result a template binds', () => {
    it('is marked safe, so the two declarations survive the binding', () => {
      const html = '<p style="padding-left: 30px">indented</p>';
      const dom = TestBed.inject(DomSanitizer);

      expect(dom.sanitize(SecurityContext.HTML, service.sanitize(html))).toBe(
        service.sanitizeToString(html),
      );
      // The same string bound as a plain string would lose the declaration again.
      expect(dom.sanitize(SecurityContext.HTML, service.sanitizeToString(html))).not.toContain(
        'style=',
      );
    });
  });
});
