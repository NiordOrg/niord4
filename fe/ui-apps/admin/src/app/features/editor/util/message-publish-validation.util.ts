import type { Message } from '../../messages/models/message.model';
import { isMessageNumberEditable, isShortIdEditable } from './message-series-rules.util';
import { hasPromulgationText } from './promulgation-text.util';

/**
 * Result of the publish/verify validation. `missingFieldKeys` are Transloco
 * keys for the structural fields; `missingPromulgations` are the display names of MANDATORY
 * promulgations not set to promulgate, and `promulgationsWithoutText` those that lack their text as
 * well: ticking such a channel alone does not help, as a save does not store it without a text. The
 * caller builds the toast from all three.
 */
export interface PublishValidation {
  readonly ok: boolean;
  readonly missingFieldKeys: readonly string[];
  readonly missingPromulgations: readonly string[];
  readonly promulgationsWithoutText: readonly string[];
}

/**
 * Whether a message may be verified/published (the same gate governs BOTH actions):
 * a type, a message series, an ID where the series is numbered by hand (or the number the ID is
 * made from), ≥1 non-empty title, and every MANDATORY-requirement promulgation set to promulgate. Pure — the caller resolves field keys + appends promulgation names for the toast.
 */
export function canPublish(message: Message): PublishValidation {
  const missingFieldKeys: string[] = [];
  if (!message.type) {
    missingFieldKeys.push('editor.status.field.type');
  }
  if (!message.messageSeries) {
    missingFieldKeys.push('editor.status.field.series');
  }
  if (!message.shortId?.trim()) {
    if (isShortIdEditable(message.messageSeries)) {
      missingFieldKeys.push('editor.field.shortId');
    } else if (isMessageNumberEditable(message.messageSeries) && message.number == null) {
      missingFieldKeys.push('editor.field.number');
    }
  }
  if (!hasNonEmptyTitle(message)) {
    missingFieldKeys.push('editor.status.field.title');
  }

  const missingPromulgations: string[] = [];
  const promulgationsWithoutText: string[] = [];
  for (const promulgation of message.promulgations ?? []) {
    if (promulgation.type.requirement === 'MANDATORY' && !promulgation.promulgate) {
      const lacksText = hasPromulgationText(promulgation.type.serviceId, promulgation) === false;
      (lacksText ? promulgationsWithoutText : missingPromulgations).push(promulgation.type.name);
    }
  }

  return {
    ok:
      missingFieldKeys.length === 0 &&
      missingPromulgations.length === 0 &&
      promulgationsWithoutText.length === 0,
    missingFieldKeys,
    missingPromulgations,
    promulgationsWithoutText,
  };
}

function hasNonEmptyTitle(message: Message): boolean {
  return (message.descs ?? []).some((desc) => (desc.title?.trim().length ?? 0) > 0);
}

/**
 * Whether verifying or publishing `message` deserves a warning about its area: a navigational warning
 * without one is missing from public lists shown by region. Nothing is refused for it.
 */
export function isWarningWithoutArea(message: Message | undefined): boolean {
  return message?.mainType === 'NW' && !message.areas?.length;
}
