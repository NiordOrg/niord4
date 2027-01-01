import { Component, inject } from '@angular/core';
import type { Observable } from 'rxjs';

import { TreePicker } from '../../../../shared/components/tree-picker/tree-picker';
import { EntityMultiselectControl } from '../../../../shared/forms/entity-multiselect-control/entity-multiselect-control';
import type { EntityMultiselectMagnifier } from '../../../../shared/forms/entity-multiselect-field';
import { parentBreadcrumb } from '../../../../shared/forms/parent-breadcrumb';
import type { AreaRef } from '../../models/messages-filter-params.model';
import { AreasApiService } from '../../services/api/areas-api.service';
import { TreeEntityField } from '../tree-entity-field.base';

@Component({
  selector: 'app-areas-field',
  templateUrl: './areas-field.html',
  imports: [EntityMultiselectControl, TreePicker],
})
export class AreasField extends TreeEntityField<AreaRef> {
  private readonly api = inject(AreasApiService);

  protected readonly searchPath = '/areas/search';
  override readonly optionLabel = (area: AreaRef): string => this.nameOf(area) ?? `area-${area.id}`;
  override readonly optionSuffix = parentBreadcrumb;
  override readonly magnifier: EntityMultiselectMagnifier = {
    icon: 'lucideSearch',
    tooltipKey: 'messages.filter.area.dialog.openTooltip',
    onClick: (event) => this.openPicker(event),
  };

  protected getRoots(domainId: string | undefined): Observable<readonly AreaRef[]> {
    return this.api.getRoots({ domainId });
  }
  protected searchEntities(query: string): Observable<readonly AreaRef[]> {
    return this.api.search(query, { domainId: this.domainId() ?? undefined });
  }
  protected resolveByIds(ids: readonly number[]): Observable<readonly AreaRef[]> {
    return this.api.getByIds(ids);
  }
}
