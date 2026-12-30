import { Component, effect, inject, input, signal } from '@angular/core';

import { BatchApiService } from '../../../services/api/batch-api.service';

/**
 * The icon of a batch instance's data file. The endpoint asks for the sysadmin role, which an
 * `<img src>` cannot show, so the icon is fetched with the sign-in and shown from an object URL.
 * It is decoration beside the file's name: until it is there, or when it fails, nothing is drawn.
 */
@Component({
  selector: 'app-batch-file-icon',
  template: `
    @if (src(); as url) {
      <img [src]="url" alt="" class="h-4 w-4" />
    }
  `,
  host: { class: 'contents' },
})
export class BatchFileIcon {
  private readonly api = inject(BatchApiService);

  readonly instanceId = input.required<number>();

  protected readonly src = signal<string | undefined>(undefined);

  constructor() {
    effect((onCleanup) => {
      let url: string | undefined;
      const request = this.api.getThumbnail(this.instanceId()).subscribe({
        next: (icon) => {
          url = URL.createObjectURL(icon);
          this.src.set(url);
        },
        error: () => this.src.set(undefined),
      });
      onCleanup(() => {
        request.unsubscribe();
        this.src.set(undefined);
        if (url !== undefined) URL.revokeObjectURL(url);
      });
    });
  }
}
