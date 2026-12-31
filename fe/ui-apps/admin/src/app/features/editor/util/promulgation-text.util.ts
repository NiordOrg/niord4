import type { BasePromulgation } from '../../messages/models/message.model';

/** The field each of the base product's services keeps its text in. */
const TEXT_FIELDS: ReadonlyMap<string, string> = new Map([
  ['navtex', 'text'],
  ['safetynet', 'text'],
  ['audio', 'text'],
  ['twitter', 'tweet'],
]);

/**
 * Whether `entry` holds a text for the service. `undefined` for a service a country has added: which
 * of its fields is the text is not known here, so the caller must not conclude that there is none.
 */
export function hasPromulgationText(
  serviceId: string,
  entry: BasePromulgation,
): boolean | undefined {
  const field = TEXT_FIELDS.get(serviceId);
  if (field === undefined) {
    return undefined;
  }
  const text = (entry as unknown as Record<string, unknown>)[field];
  return typeof text === 'string' && text.trim() !== '';
}
