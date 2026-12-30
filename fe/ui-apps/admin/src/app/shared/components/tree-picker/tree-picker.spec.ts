import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { TranslocoService } from '@jsverse/transloco';
import { afterEach, describe, expect, it } from 'vitest';

import type { HierarchicalEntity } from '../entity-tree/hierarchical-entity.model';
import type { EntityTreeNode } from '../entity-tree/to-tree-nodes';

/** The picker works over numeric-id entities (areas/categories). */
type NumericEntity = HierarchicalEntity & { readonly id: number };
import { provideNiordIcons } from '../../icons/niord-icons';
import { provideTestTransloco } from '../../testing/transloco-testing';
import { TreePicker } from './tree-picker';

function area(id: number, name: string, children: NumericEntity[] = []): NumericEntity {
  return { id, descs: [{ lang: 'en', name }], children };
}

@Component({
  imports: [TreePicker],
  template: `
    <app-tree-picker
      [entities]="entities()"
      [selectedIds]="selectedIds()"
      (selectionChange)="emitted = $event"
    />
  `,
})
class Host {
  readonly entities = signal<readonly NumericEntity[]>([]);
  readonly selectedIds = signal<readonly number[]>([]);
  emitted: readonly NumericEntity[] | null = null;
}

interface PickerInternals {
  nodes(): EntityTreeNode<NumericEntity>[];
  selection(): EntityTreeNode<NumericEntity>[];
  selectedCount(): number;
  onSelectionChange(
    value: EntityTreeNode<NumericEntity> | EntityTreeNode<NumericEntity>[] | null | undefined,
  ): void;
  clear(): void;
}

function setup(entities: NumericEntity[], selectedIds: number[] = []) {
  TestBed.configureTestingModule({
    providers: [provideTestTransloco(), provideNiordIcons()],
  });
  const fixture = TestBed.createComponent(Host);
  fixture.componentInstance.entities.set(entities);
  fixture.componentInstance.selectedIds.set(selectedIds);
  fixture.detectChanges();
  const picker = fixture.debugElement.query(By.directive(TreePicker))
    .componentInstance as TreePicker;
  return { fixture, host: fixture.componentInstance, p: picker as unknown as PickerInternals };
}

describe('TreePicker', () => {
  afterEach(() => {
    document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren());
  });

  it('marks stored names with their language and leaves blank-name placeholders unmarked', async () => {
    const { fixture } = setup([
      { id: 1, descs: [{ lang: 'kl', name: 'Kisarsivik Nunaat' }] },
      { id: 2, descs: [{ lang: 'da', name: 'Ankerland' }] },
      { id: 3, descs: [{ lang: 'kl', name: '   ' }] },
    ]);
    const picker = fixture.debugElement.query(By.directive(TreePicker))
      .componentInstance as TreePicker;
    picker.open(fixture.nativeElement);
    fixture.detectChanges();
    await fixture.whenStable();
    const labels = document.querySelectorAll<HTMLElement>('.picker-panel .tree-row-label');
    expect([...labels].map((label) => label.textContent)).toEqual([
      'Kisarsivik Nunaat',
      'Ankerland',
      'messages.common.untitled',
    ]);
    expect(labels[0].lang).toBe('kl');
    expect(labels[1].lang).toBe('da');
    expect(labels[2].hasAttribute('lang')).toBe(false);
  });

  // The picker can render before the bundle lands, and the reader can switch language: the
  // placeholder follows both rather than keeping the raw key it was first read as.
  it('takes the untitled label from the bundle when it lands and after a language switch', () => {
    const { fixture, p } = setup([{ id: 7, descs: [{ lang: 'en', name: ' ' }] }]);
    const transloco = TestBed.inject(TranslocoService);

    transloco.setTranslation({ 'messages.common.untitled': 'Untitled' }, 'en');
    fixture.detectChanges();
    expect(p.nodes()[0].label).toBe('Untitled');

    transloco.setTranslation({ 'messages.common.untitled': 'Uden titel' }, 'da');
    transloco.setActiveLang('da');
    fixture.detectChanges();
    expect(p.nodes()[0].label).toBe('Uden titel');
  });

  it('maps entities to a tree (roots expanded, children nested, keyed by id)', () => {
    const { p } = setup([area(1, 'Anchorland', [area(2, 'The Sound'), area(3, 'Kattegat')])]);
    const nodes = p.nodes();
    expect(nodes).toHaveLength(1);
    expect(nodes[0].key).toBe('1');
    expect(nodes[0].label).toBe('Anchorland');
    expect(nodes[0].expanded).toBe(true);
    expect(nodes[0].children?.map((c) => c.label)).toEqual(['The Sound', 'Kattegat']);
    expect(nodes[0].children?.[0].expanded).toBe(false);
  });

  it('selection mirrors selectedIds across nesting levels', () => {
    const { p } = setup(
      [area(1, 'Anchorland', [area(2, 'The Sound'), area(3, 'Kattegat')])],
      [1, 3],
    );
    expect(
      p
        .selection()
        .map((n) => (n.data as HierarchicalEntity).id)
        .sort(),
    ).toEqual([1, 3]);
    expect(p.selectedCount()).toBe(2);
  });

  it('onSelectionChange emits the selected entity data', () => {
    const { host, p } = setup([area(1, 'Anchorland', [area(2, 'The Sound')])]);
    const node: EntityTreeNode<NumericEntity> = {
      key: '2',
      label: 'The Sound',
      data: area(2, 'The Sound'),
      expanded: false,
      styleClass: '',
      children: [],
    };
    p.onSelectionChange([node]);
    expect(host.emitted?.map((e) => e.id)).toEqual([2]);
  });

  it('leaves only the path to a nested match in the open panel, and all rows when cleared', async () => {
    const { fixture } = setup([
      area(1, 'Anchorland', [area(2, 'Kattegat', [area(3, 'Læsø')]), area(4, 'Skagerrak')]),
      area(5, 'Sweden', [area(6, 'Göteborg')]),
    ]);
    const picker = fixture.debugElement.query(By.directive(TreePicker))
      .componentInstance as TreePicker;
    picker.open(fixture.nativeElement);
    const settle = async () => {
      fixture.detectChanges();
      await fixture.whenStable();
      fixture.detectChanges();
    };
    const search = async (query: string) => {
      const input = document.querySelector<HTMLInputElement>('.picker-panel .tree-filter-input')!;
      input.value = query;
      input.dispatchEvent(new Event('input'));
      await settle();
    };
    const labels = () =>
      [...document.querySelectorAll<HTMLElement>('.picker-panel .tree-row-label')].map(
        (label) => label.textContent,
      );
    await settle();
    const all = ['Anchorland', 'Kattegat', 'Læsø', 'Skagerrak', 'Sweden', 'Göteborg'];
    expect(labels()).toEqual(all);

    await search('Læsø');
    expect(labels()).toEqual(['Anchorland', 'Kattegat', 'Læsø']);

    await search('');
    expect(labels()).toEqual(all);
  });

  it('clear emits an empty selection', () => {
    const { host, p } = setup([area(1, 'Anchorland')], [1]);
    p.clear();
    expect(host.emitted).toEqual([]);
  });

  describe('an entry that is there only for one below it', () => {
    const pathOnly = (entity: NumericEntity): NumericEntity => ({ ...entity, offered: false });

    const open = async (entities: NumericEntity[], selectedIds: number[] = []) => {
      const { fixture, host } = setup(entities, selectedIds);
      const picker = fixture.debugElement.query(By.directive(TreePicker))
        .componentInstance as TreePicker;
      picker.open(fixture.nativeElement);
      fixture.detectChanges();
      await fixture.whenStable();
      fixture.detectChanges();
      const items = [...document.querySelectorAll<HTMLElement>('.picker-panel [role="treeitem"]')];
      const row = (index: number) => ({
        item: items[index],
        box: items[index].querySelector<HTMLInputElement>('.tree-row-check')!,
        label: items[index].querySelector<HTMLButtonElement>('.tree-row-main')!,
      });
      return { fixture, host, row };
    };

    it('is shown but cannot be ticked, by its box, its name or the keyboard', async () => {
      const { host, row } = await open([pathOnly(area(1, 'Anchorland', [area(2, 'Kattegat')]))]);
      const parent = row(0);
      expect(parent.box.disabled).toBe(true);
      expect(parent.label.disabled).toBe(true);
      expect(parent.item.getAttribute('aria-disabled')).toBe('true');
      parent.item.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
      parent.box.click();
      parent.label.click();
      expect(host.emitted).toBeNull();

      const child = row(1);
      expect(child.box.disabled).toBe(false);
      child.label.click();
      expect(host.emitted?.map((e) => e.id)).toEqual([2]);
    });

    it('can still be taken away when it was chosen before', async () => {
      const { host, row } = await open(
        [pathOnly(area(1, 'Anchorland', [area(2, 'Kattegat')]))],
        [1, 2],
      );
      expect(row(0).box.disabled).toBe(false);
      row(0).box.click();
      expect(host.emitted?.map((e) => e.id)).toEqual([2]);
    });
  });
});
