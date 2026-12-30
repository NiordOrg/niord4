/** Where the repository serves its files, as the server reports the addresses: root-relative. */
const REPOSITORY = '/rest/repo/file/';

/**
 * Whether a document opens with a ticket instead of by a plain link.
 *
 * The files of an issue that is not released are given to a user of the owning
 * domain only, and a followed link carries no sign-in: opened that way the
 * document is not found. From the release on, the same address is everybody's.
 *
 * Judged on the address the SERVER reported, before it is made absolute: a
 * ticket is a credential, so it goes to this installation's own repository and
 * never to a document somebody else hosts.
 */
export function opensWithTicket(
  issueStatus: string | undefined,
  address: string | undefined,
): boolean {
  return issueStatus === 'OPEN' && address?.startsWith(REPOSITORY) === true;
}
