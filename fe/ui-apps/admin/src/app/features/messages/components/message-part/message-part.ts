import { Component, computed, inject, input } from '@angular/core';

import { TranslocoPipe } from '@jsverse/transloco';

import { ScrollRegion } from '@niord/html/scroll-region';
import { partTypeLabelKey } from '../../../../shared/utils/part-type-label-key';
import { MessagePart as MessagePartModel } from '../../models/message.model';
import { MessageDescriptionService } from '../../services/message-description.service';
import { SafeMessageHtmlPipe } from '../../pipes/safe-message-html.pipe';

@Component({
  selector: 'app-message-part',
  host: { class: 'contents' },
  templateUrl: './message-part.html',
  imports: [SafeMessageHtmlPipe, ScrollRegion, TranslocoPipe],
})
export class MessagePart {
  private readonly descriptionService = inject(MessageDescriptionService);

  readonly part = input.required<MessagePartModel>();
  readonly subject = input(true);
  /** The text is cut off, as in a grid card: a wide part of it takes no tab stop to scroll it by. */
  readonly excerpt = input(false);

  /**
   * Content language for desc selection. Omitted by default → the active app
   * language (behavior-identical for existing callers); a live-preview surface
   * passes an explicit code to render this part in a chosen language.
   */
  readonly language = input<string>();

  /** Names the box a wide text scrolls in: what kind of part the text is. */
  protected readonly labelKey = computed(() => partTypeLabelKey(this.part().type ?? ''));

  readonly subjectText = computed(() => {
    const desc = this.descriptionService.getDescription(this.part().descs, this.language());
    return desc?.subject ?? '';
  });

  readonly details = computed(() => {
    const desc = this.descriptionService.getDescription(this.part().descs, this.language());
    return desc?.details ?? '';
  });
}
