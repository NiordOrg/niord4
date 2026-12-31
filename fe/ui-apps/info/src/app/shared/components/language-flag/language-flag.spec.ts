import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';

import { LanguageService } from '../../../core/services/language.service';
import { getTranslocoTestingModule, provideTestNiordConfig } from '../../../testing/test-config';
import { LanguageFlag } from './language-flag';

function mark(lang: string) {
  TestBed.configureTestingModule({
    imports: [getTranslocoTestingModule()],
    providers: [provideTestNiordConfig()],
  });
  const fixture = TestBed.createComponent(LanguageFlag);
  fixture.componentRef.setInput('lang', lang);
  fixture.detectChanges();
  return { fixture, host: fixture.nativeElement as HTMLElement };
}

describe('LanguageFlag', () => {
  it('marks nothing in the language of the page, and follows a switch of it', () => {
    const { fixture, host } = mark('en');
    expect(host.childElementCount).toBe(0);

    TestBed.inject(LanguageService).language.set('zz');
    fixture.detectChanges();
    const flag = host.querySelector('img')!;
    expect(flag.getAttribute('src')).toBe('assets/img/flags/en.png');
    expect(flag.alt).toBe('[English flág]');
  });

  // A flag path is never made up from a language code: it would be a broken image.
  it('shows the code of a language the build ships no flag for, to the eye only', () => {
    const { host } = mark('de');
    expect(host.querySelector('img')).toBeNull();
    const code = host.querySelector('span')!;
    expect(code.textContent).toBe('DE');
    expect(code.getAttribute('aria-hidden')).toBe('true');
  });
});
