import { Component, computed, inject } from '@angular/core';
import { translateSignal } from '@jsverse/transloco';

import type { CommentsValue } from '../../../models/messages-filter-params.model';
import { FilterPanel } from '../../../../../shared/components/filter-panel/filter-panel';
import { MessagesFacade } from '../../../services/messages-facade.service';

interface CommentsOption {
  readonly label: string;
  readonly value: CommentsValue;
}

@Component({
  selector: 'app-comments-filter-panel',
  templateUrl: './comments-filter-panel.html',
  imports: [FilterPanel],
})
export class CommentsFilterPanel {
  private readonly messages = inject(MessagesFacade);

  private readonly ignoreLabel = translateSignal('messages.filter.comments.option.ignore');
  private readonly anyLabel = translateSignal('messages.filter.comments.option.any');
  private readonly ownLabel = translateSignal('messages.filter.comments.option.own');
  private readonly anyUnackLabel = translateSignal('messages.filter.comments.option.anyUnack');
  private readonly ownUnackLabel = translateSignal('messages.filter.comments.option.ownUnack');

  readonly value = computed(() => this.messages.filter.slice('comments')().value);

  readonly options = computed<CommentsOption[]>(() => [
    { label: this.ignoreLabel(), value: '' },
    { label: this.anyLabel(), value: 'ANY' },
    { label: this.ownLabel(), value: 'OWN' },
    { label: this.anyUnackLabel(), value: 'ANY_UNACK' },
    { label: this.ownUnackLabel(), value: 'OWN_UNACK' },
  ]);

  onChange(value: CommentsValue): void {
    this.messages.filter.setSliceValue('comments', { value });
  }

  clear(): void {
    this.messages.filter.clearFilter('comments');
  }
}
