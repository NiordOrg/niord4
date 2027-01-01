/*
 * Copyright 2016 Danish Maritime Authority.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.niord.core.area;

import org.hibernate.collection.spi.PersistentBag;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.junit.jupiter.api.Test;
import org.niord.core.area.vo.SystemAreaVo.AreaMessageSorting;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;

/**
 * Unit tests for {@link Area#hasChanged(Area)}, which decides whether an area differs from a
 * template across the mutable, business-relevant fields (sort order, mrn, type, active, descriptions,
 * geometry, message sorting, origin and editor fields) — deliberately ignoring id, timestamps and tree
 * position.
 */
public class AreaHasChangedTest {

    /** A fully-populated reference area; each test mutates one field on the template. */
    private Area base() {
        Area a = baseWithoutSortOrder();
        a.setSiblingSortOrder(1.0);
        return a;
    }

    /** The same area as an import file without a sort order gives it */
    private Area baseWithoutSortOrder() {
        Area a = AreaTestFactory.area(1, "da", "Danmark");
        a.setMrn("urn:mrn:dma:area:dk");
        a.setType(AreaType.COUNTRY);
        a.setActive(true);
        a.setGeometry(AreaTestFactory.point(56.0, 10.0));
        a.setMessageSorting(AreaMessageSorting.CW);
        a.setOriginLatitude(55.5f);
        a.setOriginLongitude(11.25f);
        a.setOriginAngle(30);
        a.setEditorFields(new ArrayList<>(List.of("title", "charts")));
        return a;
    }

    @Test
    public void identicalAreasHaveNotChanged() {
        assertFalse(base().hasChanged(base()));
    }

    @Test
    public void differentSiblingSortOrderChanged() {
        Area template = base();
        template.setSiblingSortOrder(2.0);
        assertTrue(base().hasChanged(template));
    }

    /** 0 is an order given, and one left out is no change */
    @Test
    public void onlyASortOrderTheTemplateGivesIsCompared() {
        assertFalse(base().hasChanged(baseWithoutSortOrder()));

        Area first = baseWithoutSortOrder();
        first.setSiblingSortOrder(0.0);
        assertTrue(base().hasChanged(first));
    }

    @Test
    public void differentMrnChanged() {
        Area template = base();
        template.setMrn("urn:mrn:dma:area:other");
        assertTrue(base().hasChanged(template));
    }

    @Test
    public void differentTypeChanged() {
        Area template = base();
        template.setType(AreaType.FIRING_AREA);
        assertTrue(base().hasChanged(template));
    }

    @Test
    public void differentActiveFlagChanged() {
        Area template = base();
        template.setActive(false);
        assertTrue(base().hasChanged(template));
    }

    @Test
    public void additionalDescriptionChanged() {
        Area template = base();
        template.checkCreateDesc("en").setName("Denmark");
        assertTrue(base().hasChanged(template));
    }

    @Test
    public void renamedDescriptionChanged() {
        Area template = base();
        template.getDesc("da").setName("Kongeriget Danmark");
        assertTrue(base().hasChanged(template));
    }

    @Test
    public void descriptionLanguageMissingInTemplateChanged() {
        // Same number of descriptions, but a different set of languages.
        Area original = base();
        original.checkCreateDesc("en").setName("Denmark");

        Area template = base();
        template.checkCreateDesc("fr").setName("Danemark");

        assertTrue(original.hasChanged(template));
    }

    @Test
    public void geometryNullToNonNullChanged() {
        Area original = base();
        original.setGeometry(null);
        assertTrue(original.hasChanged(base()));
    }

    @Test
    public void differentGeometryChanged() {
        Area template = base();
        template.setGeometry(AreaTestFactory.point(10.0, 10.0));
        assertTrue(base().hasChanged(template));
    }

    @Test
    public void equalGeometryHasNotChanged() {
        // Distinct Geometry instances with identical coordinates are topologically equal.
        assertFalse(base().hasChanged(base()));
    }

    @Test
    public void differentMessageSortingChanged() {
        Area template = base();
        template.setMessageSorting(AreaMessageSorting.NS);
        assertTrue(base().hasChanged(template));
    }

    @Test
    public void differentOriginLatitudeChanged() {
        Area template = base();
        template.setOriginLatitude(56.25f);
        assertTrue(base().hasChanged(template));
    }

    @Test
    public void differentOriginLongitudeChanged() {
        Area template = base();
        template.setOriginLongitude(12.5f);
        assertTrue(base().hasChanged(template));
    }

    @Test
    public void differentOriginAngleChanged() {
        Area template = base();
        template.setOriginAngle(45);
        assertTrue(base().hasChanged(template));
    }

    @Test
    public void differentEditorFieldsChanged() {
        Area template = base();
        template.getEditorFields().remove("charts");
        assertTrue(base().hasChanged(template));
    }

    @Test
    public void reorderedEditorFieldsChanged() {
        Area template = base();
        template.setEditorFields(new ArrayList<>(List.of("charts", "title")));
        assertTrue(base().hasChanged(template));
    }

    @Test
    public void editorFieldsInAHibernateBagCompareByContent() {
        // A stored area holds its editor fields in a PersistentBag, whose equals() is identity. Hibernate always
        // makes the bag with a session, and reads the session's load settings while it does
        SharedSessionContractImplementor session =
                mock(SharedSessionContractImplementor.class, RETURNS_DEEP_STUBS);
        PersistentBag<String> bag = new PersistentBag<>(session, new ArrayList<>(List.of("title", "charts")));
        Area original = base();
        original.setEditorFields(bag);
        assertFalse(original.hasChanged(base()));

        // The same bag when its session is gone, as in an area kept after its transaction
        assertTrue(bag.unsetSession(session));
        assertNull(bag.getSession());
        assertFalse(original.hasChanged(base()));
        Area template = base();
        template.getEditorFields().remove("charts");
        assertTrue(original.hasChanged(template));
    }

    @Test
    public void missingEditorFieldsEqualAnEmptyList() {
        Area original = base();
        original.setEditorFields(new ArrayList<>());
        Area template = base();
        template.setEditorFields(null);
        assertFalse(original.hasChanged(template));
    }
}
