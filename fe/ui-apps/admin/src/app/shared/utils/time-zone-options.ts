/**
 * The zones a browser may list under a former name, with the name the time zone database gives them
 * now. Chromium's list holds the former ones, the other browsers' lists the present ones. Both
 * names mean the same zone.
 */
export const RENAMED_ZONES: Readonly<Record<string, string>> = {
  'Africa/Asmera': 'Africa/Asmara',
  'America/Buenos_Aires': 'America/Argentina/Buenos_Aires',
  'America/Catamarca': 'America/Argentina/Catamarca',
  'America/Coral_Harbour': 'America/Atikokan',
  'America/Cordoba': 'America/Argentina/Cordoba',
  'America/Godthab': 'America/Nuuk',
  'America/Indianapolis': 'America/Indiana/Indianapolis',
  'America/Jujuy': 'America/Argentina/Jujuy',
  'America/Louisville': 'America/Kentucky/Louisville',
  'America/Mendoza': 'America/Argentina/Mendoza',
  'Asia/Calcutta': 'Asia/Kolkata',
  'Asia/Katmandu': 'Asia/Kathmandu',
  'Asia/Rangoon': 'Asia/Yangon',
  'Asia/Saigon': 'Asia/Ho_Chi_Minh',
  'Atlantic/Faeroe': 'Atlantic/Faroe',
  'Europe/Kiev': 'Europe/Kyiv',
  'Pacific/Enderbury': 'Pacific/Kanton',
  'Pacific/Ponape': 'Pacific/Pohnpei',
  'Pacific/Truk': 'Pacific/Chuuk',
};

/**
 * The time zones a picker offers: the browser's own list, each zone under its present name, with
 * `UTC` first where that list leaves it out (Chromium's does), and a stored zone the list lacks (an
 * alias, a former name or a deprecated id) before everything, so it still displays and survives an
 * untouched save. A blank stored value adds nothing: blank renders empty and cannot be picked.
 */
export function timeZoneOptions(stored: string | undefined): readonly string[] {
  const present = Intl.supportedValuesOf('timeZone').map((zone) => RENAMED_ZONES[zone] ?? zone);
  const listed = [...new Set(present)].sort();
  const zones = listed.includes('UTC') ? listed : ['UTC', ...listed];
  return stored && !zones.includes(stored) ? [stored, ...zones] : zones;
}
