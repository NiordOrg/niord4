/*
 * Copyright 2026 Danish Emergency Management Agency.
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

package org.niord.web.publication;

import org.niord.core.publication.series.PublicationSeries;
import org.niord.core.publication.series.vo.PublicationSeriesDescVo;
import org.niord.core.publication.series.vo.SystemPublicationSeriesVo;
import org.niord.core.util.JsonUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The settings of a one-off that its editor can change, read off the series at one moment, so that a save can say in
 * the history what it changed.
 *
 * Named as the value object names them. What the one-off's shape forces, its status and its revision are left out:
 * nobody sets those in the editor.
 */
final class OneOffSettings {

    /** One setting; lang is null for one that is not kept per language. */
    private record Key(String field, String lang) {
    }

    /** The settings whose value is a document or a map: that they changed is recorded, and their content is not. */
    private static final List<String> WITHOUT_VALUES = List.of("criteria", "reportParams");

    private final Map<Key, Object> values = new LinkedHashMap<>();

    private OneOffSettings() {
    }

    static OneOffSettings of(PublicationSeries series) {
        SystemPublicationSeriesVo vo = series.toVo(SystemPublicationSeriesVo.class);
        OneOffSettings out = new OneOffSettings();
        List<PublicationSeriesDescVo> descs = vo.getDescs().stream()
                .filter(d -> d.getLang() != null)
                .sorted((a, b) -> a.getLang().compareTo(b.getLang()))
                .toList();
        for (PublicationSeriesDescVo desc : descs) {
            out.put("name", desc.getLang(), desc.getName());
        }
        out.put("categoryId", vo.getCategoryId());
        out.put("contentMode", vo.getContentMode());
        out.put("languages", sorted(vo.getLanguages()));
        out.put("languageSpecific", vo.getLanguageSpecific());
        for (PublicationSeriesDescVo desc : descs) {
            out.put("fileNamePattern", desc.getLang(), desc.getFileNamePattern());
            out.put("linkPattern", desc.getLang(), desc.getLinkPattern());
            out.put("messageReferenceFormat", desc.getLang(), desc.getMessageReferenceFormat());
        }
        out.put("domainId", vo.getDomainId());
        out.put("availability", vo.getAvailability());
        out.put("availableDomainIds", sorted(vo.getAvailableDomainIds()));
        out.put("messagePublication", vo.getMessagePublication());
        out.put("timeRelation", vo.getTimeRelation());
        out.put("aliveAtCutoff", vo.getAliveAtCutoff());
        out.put("criteria", canonical(vo.getCriteria()));
        out.put("reportId", vo.getReportId());
        out.put("pageSize", vo.getPageSize());
        out.put("pageOrientation", vo.getPageOrientation());
        out.put("mapThumbnails", vo.getMapThumbnails());
        out.put("messageSortBy", vo.getMessageSortBy());
        out.put("messageSortOrder", vo.getMessageSortOrder());
        out.put("reportParams", canonical(vo.getReportParams()));
        out.put("sortOrder", vo.getSortOrder());
        return out;
    }

    /**
     * What differs from these settings to the later ones: per setting its field, its language where it is kept per
     * language, and what it was and became, with no key for nothing. A language that came or went is told by the
     * languages alone and not again by its texts.
     */
    List<Map<String, Object>> changesTo(OneOffSettings later) {
        List<Map<String, Object>> changes = new ArrayList<>();
        List<Key> keys = new ArrayList<>(values.keySet());
        later.values.keySet().stream().filter(key -> !values.containsKey(key)).forEach(keys::add);
        for (Key key : keys) {
            Object before = values.get(key);
            Object after = later.values.get(key);
            if (Objects.equals(before, after)
                    || (key.lang() != null && !(publishes(key.lang()) && later.publishes(key.lang())))) {
                continue;
            }
            Map<String, Object> change = new LinkedHashMap<>();
            change.put("field", key.field());
            if (key.lang() != null) {
                change.put("lang", key.lang());
            }
            if (!WITHOUT_VALUES.contains(key.field())) {
                if (before != null) {
                    change.put("before", before);
                }
                if (after != null) {
                    change.put("after", after);
                }
            }
            changes.add(change);
        }
        return changes;
    }

    private boolean publishes(String lang) {
        return values.get(new Key("languages", null)) instanceof Collection<?> languages && languages.contains(lang);
    }

    private void put(String field, Object value) {
        put(field, null, value);
    }

    /** A blank text and an empty list are nothing, so that a form that sends one for a setting nobody made is no change */
    private void put(String field, String lang, Object value) {
        boolean nothing = value == null
                || value instanceof String text && text.isBlank()
                || value instanceof Collection<?> list && list.isEmpty()
                || value instanceof Map<?, ?> map && map.isEmpty();
        values.put(new Key(field, lang), nothing ? null : value);
    }

    /** The two lists are sets, and the database returns them in any order */
    private static List<String> sorted(List<String> values) {
        return values == null ? null : values.stream().sorted().toList();
    }

    /** The value as its JSON reads back, so that one from a request and the same one from the database are equal */
    private static Object canonical(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return JsonUtils.fromJson(JsonUtils.toJson(value), Object.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
