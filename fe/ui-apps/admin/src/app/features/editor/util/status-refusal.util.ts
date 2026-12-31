import { HttpErrorResponse } from '@angular/common/http';
import type { TranslocoService } from '@jsverse/transloco';

/** The texts of the coded reasons, shared with the list's Update status dialog. */
const REASON_KEYS: Readonly<Record<string, string>> = {
  NO_TITLE: 'messages.statusUpdate.reason.noTitle',
  MANDATORY_PROMULGATION_OFF: 'messages.statusUpdate.reason.mandatoryOff',
  SHORT_ID_TAKEN: 'messages.statusUpdate.reason.shortIdTaken',
  SHORT_ID_MISSING: 'messages.statusUpdate.reason.shortIdMissing',
};

interface CodedReason {
  readonly code?: string;
  readonly types?: readonly string[];
}

/**
 * The reasons of a refused status change as a sentence in the page's language, read from the
 * `refusals` of the backend's 409: `[{ reasons: [{ code, types? }] }]`. Undefined when the answer
 * carries none, or one without a text here: then the backend's own sentence says it all.
 */
export function codedRefusal(error: unknown, transloco: TranslocoService): string | undefined {
  if (!(error instanceof HttpErrorResponse)) {
    return undefined;
  }
  const refusals = (error.error as { refusals?: unknown } | null | undefined)?.refusals;
  if (!Array.isArray(refusals)) {
    return undefined;
  }
  const reasons = (refusals as { reasons?: readonly CodedReason[] }[]).flatMap(
    (refusal) => refusal.reasons ?? [],
  );
  const texts: string[] = [];
  for (const { code, types } of reasons) {
    const key = REASON_KEYS[code ?? ''];
    if (key === undefined) {
      return undefined;
    }
    texts.push(transloco.translate(key, { types: (types ?? []).join(', ') }));
  }
  return texts.length === 0 ? undefined : `${texts.join('; ')}.`;
}
