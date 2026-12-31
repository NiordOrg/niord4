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

/**
 * The names of the channels that were ticked in `sent` and came back from the save unticked, or not at
 * all: the backend stores no channel that holds nothing to send. A channel known to have a text is left
 * out, as something else held it back.
 */
export function channelsWithoutText(
  sent: readonly BasePromulgation[] | undefined,
  stored: readonly BasePromulgation[] | undefined,
): string[] {
  const kept = new Set(
    (stored ?? []).filter((entry) => entry.promulgate).map((entry) => entry.type.typeId),
  );
  return (sent ?? [])
    .filter(
      (entry) =>
        entry.promulgate &&
        !kept.has(entry.type.typeId) &&
        hasPromulgationText(entry.type.serviceId, entry) !== true,
    )
    .map((entry) => entry.type.name);
}
