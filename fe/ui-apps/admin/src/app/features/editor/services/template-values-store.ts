import { Injectable } from '@angular/core';

import type { Message } from '../../messages/models/message.model';
import type { SystemCategory, TemplateParamValues } from '../../messages/models/template.model';

/**
 * The subjects and descriptions a template run wrote, to compare with those of a message opened
 * later. Without markup, white space and empty languages: saving may change those, not the words.
 */
function wordsOf(message: Message): string {
  const words = (html: string | undefined) =>
    (new DOMParser().parseFromString(html ?? '', 'text/html').body.textContent ?? '').replace(
      /\s+/g,
      '',
    );
  return JSON.stringify(
    (message.parts ?? [])
      .filter((part) => part.type === 'DETAILS')
      .map((part) =>
        (part.descs ?? [])
          .map((desc) => [desc.lang, words(desc.subject), words(desc.details)])
          .filter(([, subject, details]) => subject || details)
          .sort(([a], [b]) => (a ?? '').localeCompare(b ?? '')),
      ),
  );
}

/**
 * The parameter values of the last Execute, so that running the templates again on the same message
 * opens with what was typed. A message does not carry them and the server does not keep them: they
 * are gone with a reload, and for a message executed before the last one.
 *
 * They are kept before the result is saved, so the message opened next under the same id may hold
 * another text: the result was discarded, or somebody else has changed the message since.
 * {@link wrote} tells.
 *
 * Root-provided like the two hand-off stores: the execution view that writes it is destroyed before
 * the one that reads it exists.
 */
@Injectable({ providedIn: 'root' })
export class TemplateValuesStore {
  private last?: {
    readonly messageId: string;
    readonly words: string;
    readonly byTemplate: ReadonlyMap<number, TemplateParamValues>;
  };

  /** Keep the values (index-aligned with `templates`) the result was made from. */
  set(
    result: Message,
    templates: readonly SystemCategory[],
    values: readonly TemplateParamValues[],
  ): void {
    this.last = {
      messageId: result.id,
      words: wordsOf(result),
      byTemplate: new Map(templates.map((template, i) => [template.id, values[i]])),
    };
  }

  /** The values the template was last executed with on that message, if they are still known. */
  get(messageId: string, templateId: number): TemplateParamValues | undefined {
    return messageId && this.last?.messageId === messageId
      ? this.last.byTemplate.get(templateId)
      : undefined;
  }

  /** Whether the message still has the text the last Execute wrote. */
  wrote(message: Message): boolean {
    return this.last?.messageId === message.id && this.last.words === wordsOf(message);
  }
}
