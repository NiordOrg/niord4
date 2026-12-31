/** Where the repository serves its files. A carried-over issue stores its own file's address like this. */
const REPOSITORY = '/rest/repo/file/';

/**
 * Whether a stored link is a document of its own, and not the address of the issue's own file.
 *
 * The server serves a stored link before any file. A carried-over issue holds
 * the address of its own file as its link, which names that file and is no link
 * somebody gave. Every other address is one, also another publication's file in
 * this repository and a repository on another host.
 *
 * The own file is known by its name, the one part of its address the server
 * reports. One file may serve every language and carry its name in one of them
 * only, so the names of all the issue's languages count.
 */
export function isExternalLink(
  link: string | undefined,
  issueFiles: readonly { readonly fileName?: string }[] | undefined,
): link is string {
  const address = link?.trim();
  if (!address) {
    return false;
  }
  if (!address.startsWith(REPOSITORY)) {
    return true;
  }
  const names = spellings(address.slice(address.lastIndexOf('/') + 1));
  return !issueFiles?.some(({ fileName }) => !!fileName && names.includes(fileName));
}

/** The names an address may write, as the server reads them: as it stands, decoded, and with `+` for a space. */
function spellings(written: string): readonly string[] {
  try {
    return [written, decodeURIComponent(written), decodeURIComponent(written.replaceAll('+', ' '))];
  } catch {
    // A percent sign that starts no escape: a name written as it is.
    return [written];
  }
}
