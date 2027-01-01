import { inject, Injectable } from '@angular/core';
import { TranslocoService } from '@jsverse/transloco';

import { LanguageService } from '../../../core/main-shell/services/language.service';
import { NotificationService } from '../../../core/notifications/notification.service';
import type { Message } from '../../messages/models/message.model';
import { MessageDescService } from './message-desc.service';

/**
 * Tells how a request about a message went (a save, a status change). The answer may come when the
 * editor shows another message; the notice then names the message it is about, so that it is not
 * read as one about the message on the screen.
 */
@Injectable({ providedIn: 'root' })
export class MessageNoticeService {
  private readonly notify = inject(NotificationService);
  private readonly transloco = inject(TranslocoService);
  private readonly language = inject(LanguageService);
  private readonly desc = inject(MessageDescService);

  /** Show `key`; `shown` says whether `message` is the one on the screen. */
  tell(
    severity: 'success' | 'warn' | 'error',
    message: Message | undefined,
    shown: boolean,
    key: string,
    params?: Record<string, unknown>,
  ): void {
    if (!shown) {
      this.notify[severity]('editor.aboutMessage', {
        message: this.nameOf(message),
        notice: this.transloco.translate(key, params),
      });
    } else if (params) {
      this.notify[severity](key, params);
    } else {
      this.notify[severity](key);
    }
  }

  /** The message's ID, or its title while it has none. */
  private nameOf(message: Message | undefined): string {
    const lang = this.language.selectedLanguage();
    return (
      message?.shortId?.trim() ||
      this.desc.descForLangOrDefault(message?.descs, lang)?.title?.trim() ||
      this.transloco.translate('editor.header.untitled')
    );
  }
}
