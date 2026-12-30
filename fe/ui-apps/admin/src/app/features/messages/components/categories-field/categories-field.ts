import { Component, inject } from '@angular/core';
import type { Observable } from 'rxjs';

import { TreePicker } from '../../../../shared/components/tree-picker/tree-picker';
import { EntityMultiselectControl } from '../../../../shared/forms/entity-multiselect-control/entity-multiselect-control';
import type { EntityMultiselectMagnifier } from '../../../../shared/forms/entity-multiselect-field';
import { parentBreadcrumb } from '../../../../shared/forms/parent-breadcrumb';
import type { CategoryRef } from '../../models/messages-filter-params.model';
import { CategoriesApiService } from '../../services/api/categories-api.service';
import { TreeEntityField } from '../tree-entity-field.base';

function categoryLabel(category: CategoryRef): string {
  return category.descs?.[0]?.name ?? `category-${category.id}`;
}

@Component({
  selector: 'app-categories-field',
  templateUrl: './categories-field.html',
  imports: [EntityMultiselectControl, TreePicker],
})
export class CategoriesField extends TreeEntityField<CategoryRef> {
  private readonly api = inject(CategoriesApiService);

  override readonly optionLabel = categoryLabel;
  override readonly optionSuffix = parentBreadcrumb;
  override readonly magnifier: EntityMultiselectMagnifier = {
    icon: 'lucideSearch',
    tooltipKey: 'messages.filter.category.dialog.openTooltip',
    onClick: (event) => this.openPicker(event),
  };

  protected getRoots(domainId: string | undefined): Observable<readonly CategoryRef[]> {
    return this.api.getRoots({ domainId });
  }
  protected searchEntities(query: string): Observable<readonly CategoryRef[]> {
    return this.api.search(query, { domainId: this.domainId() ?? undefined });
  }
  protected resolveByIds(ids: readonly number[]): Observable<readonly CategoryRef[]> {
    return this.api.getByIds(ids);
  }
}
