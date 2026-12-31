/**
 * Whether a stored link points outside the application's own repository.
 *
 * A carried-over issue holds the address of its own file as its link; that one
 * names a file and is no link somebody else serves.
 */
export function isExternalLink(link: string | undefined): link is string {
  return !!link?.trim() && !link.includes('/repo/');
}
