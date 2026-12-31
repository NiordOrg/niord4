import { Component, computed, inject } from '@angular/core';
import { httpResource } from '@angular/common/http';
import { Router } from '@angular/router';
import { TranslocoPipe } from '@jsverse/transloco';

import { AuthFacade } from '../../../../core/auth/facades/auth.facade';
import { APP_CONFIG } from '../../../../core/config/app-config.token';
import { Card } from '../../../../shared/components/card/card';
import { ErrorBanner } from '../../../../shared/components/error-banner/error-banner';
import { Icon } from '../../../../shared/icons/icon';
import { LanguageService } from '../../../../core/main-shell/services/language.service';
import { MessageIdBadge } from '../../../messages/components/message-id-badge/message-id-badge';
import type { Message } from '../../../messages/models/message.model';
import { MessageDetailsDialogService } from '../../../messages/services/message-details-dialog.service';
import { MessageEditShortcutService } from '../../../messages/services/message-edit-shortcut.service';

/**
 * The current user's recently-edited drafts, a quick-access list inside the editor. This is the
 * ONLY editor fetch that refetches on language change — the editable working copy
 * never does. Hidden entirely when there are no drafts; a failed read says so, with a retry.
 */
@Component({
  selector: 'app-recently-edited-drafts',
  imports: [TranslocoPipe, Card, ErrorBanner, MessageIdBadge, Icon],
  template: `
    @if (resource.error()) {
      <app-card [header]="'editor.recently_edited' | transloco">
        <app-error-banner
          [title]="'common.fetchError' | transloco"
          [retryLabel]="'common.retry' | transloco"
          (retry)="resource.reload()"
        />
      </app-card>
    } @else if (drafts().length) {
      <app-card [header]="'editor.recently_edited' | transloco" [padded]="false">
        <table class="niord-table">
          <tbody>
            @for (draft of drafts(); track draft.id) {
              <!-- On a phone the title stands whole under the badge: titles begin with the same
                   area, and cut off beside the badge they all read alike. -->
              <tr
                class="row-interactive max-md:grid max-md:grid-cols-[minmax(0,1fr)_auto] max-md:border-b max-md:border-surface-200 max-md:last:border-b-0 max-md:*:border-b-0"
              >
                <td class="w-px whitespace-nowrap">
                  <app-message-id-badge [message]="draft" />
                </td>
                <td class="max-w-0 max-md:row-start-2 max-md:max-w-none max-md:pt-0">
                  <button
                    type="button"
                    class="block w-full truncate text-left hover:underline max-md:whitespace-normal"
                    (click)="openDetails(draft.id)"
                  >
                    {{ titleOf(draft) || ('messages.common.untitled' | transloco) }}
                  </button>
                </td>
                <td
                  class="w-px whitespace-nowrap max-md:row-span-2 max-md:w-auto max-md:self-center"
                >
                  <button
                    type="button"
                    class="icon-button text-xs"
                    [attr.aria-label]="'editor.drafts.edit' | transloco"
                    (click)="edit(draft.id)"
                  >
                    <app-icon name="lucidePencil" />
                  </button>
                </td>
              </tr>
            }
          </tbody>
        </table>
      </app-card>
    }
  `,
  host: { class: 'contents' },
})
export class RecentlyEditedDrafts {
  private readonly auth = inject(AuthFacade);
  private readonly language = inject(LanguageService);
  private readonly router = inject(Router);
  private readonly detailsDialog = inject(MessageDetailsDialogService);
  // Load-bearing injection, not decorative: this root service installs the document key
  // listeners in its constructor, so without a consumer here the shortcut would stay dead
  // for anyone who lands on the editor without passing through the message list first.
  private readonly editShortcut = inject(MessageEditShortcutService);
  private readonly apiBaseUrl = inject(APP_CONFIG).apiBaseUrl;

  // A failed fetch leaves the resource in its error state (value() throws): the list is read via
  // hasValue(), and the template shows the failure in its place. The endpoint asks for the user role
  // in the session domain, while the start page opens for anyone signed in: no request without it.
  protected readonly resource = httpResource<readonly Message[]>(
    () =>
      this.auth.hasDomainUserRole()
        ? {
            url: `${this.apiBaseUrl}/messages/recently-edited-drafts`,
            params: { lang: this.language.selectedLanguage(), maxMessageNo: '20' },
          }
        : undefined,
    { defaultValue: [] },
  );

  protected readonly drafts = computed<readonly Message[]>(() =>
    this.resource.hasValue() ? this.resource.value() : [],
  );

  protected titleOf(draft: Message): string {
    // descs[0] is deliberate, not a missing lang-lookup: the fetch sends `lang`, and the backend's
    // DataFilter returns ONLY that language's desc (first-desc fallback when absent) — the payload
    // never carries more than one desc, and a language switch refetches.
    return draft.descs?.[0]?.title ?? '';
  }

  /** Navigate by UUID (the badge renders shortId/placeholder, but navigation always uses `id`). */
  protected edit(id: string): void {
    void this.router.navigate(['/editor/edit', id]);
  }

  /** Open the details dialog seeded with the whole drafts list so prev/next navigation works. */
  protected openDetails(id: string): void {
    // Hold-E turns the row into a direct edit, matching how the message list behaves. The
    // per-message permission check the list performs has nothing to check here: this endpoint
    // returns only the current user's own drafts in the active domain, and its payload is
    // trimmed to the title — so editability is a property of the list, not of the row.
    if (this.editShortcut.editKeyHeld()) {
      this.edit(id);
      return;
    }
    this.detailsDialog.open(
      id,
      this.drafts().map((draft) => draft.id),
    );
  }
}
