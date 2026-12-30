import { Injectable } from '@angular/core';

import type { SystemCategory, TemplateParamValues } from '../../messages/models/template.model';

/**
 * The parameter values of the last Execute, so that running the templates again on the same message
 * opens with what was typed. A message does not carry them and the server does not keep them: they
 * are gone with a reload, and for a message executed before the last one.
 *
 * Root-provided like the two hand-off stores: the execution view that writes it is destroyed before
 * the one that reads it exists.
 */
@Injectable({ providedIn: 'root' })
export class TemplateValuesStore {
  private last?: {
    readonly messageId: string;
    readonly byTemplate: ReadonlyMap<number, TemplateParamValues>;
  };

  /** Keep the values (index-aligned with `templates`) the message was made from. */
  set(
    messageId: string,
    templates: readonly SystemCategory[],
    values: readonly TemplateParamValues[],
  ): void {
    this.last = {
      messageId,
      byTemplate: new Map(templates.map((template, i) => [template.id, values[i]])),
    };
  }

  /** The values the template was last executed with on that message, if they are still known. */
  get(messageId: string, templateId: number): TemplateParamValues | undefined {
    return messageId && this.last?.messageId === messageId
      ? this.last.byTemplate.get(templateId)
      : undefined;
  }
}
