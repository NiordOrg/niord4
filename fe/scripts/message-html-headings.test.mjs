/**
 * Tailwind's preflight takes size and weight from every heading, and nothing but
 * `styles/message-html.css` gives them back to the headings a message's text carries. Without those
 * rules a heading reads as body text in the editor and in every view, and is large in print only.
 *
 *   npm run test:guards      # from fe/
 */
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { it } from 'node:test';
import { fileURLToPath } from 'node:url';

const FE = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const css = fs.readFileSync(path.join(FE, 'styles/message-html.css'), 'utf8');

it('the headings the editor offers are larger than the text, each larger than the next', () => {
  const sizes = [1, 2, 3, 4].map((level) => {
    const [, size] =
      new RegExp(`\\.message-details-html h${level} \\{[^}]*font-size: ([\\d.]+)em;`).exec(css) ??
      [];
    assert.ok(size, `h${level} has no font-size in em`);
    return Number(size);
  });
  assert.ok(
    sizes.every((size, i) => size > (sizes[i + 1] ?? 1)),
    `not descending: ${sizes}`,
  );
});
