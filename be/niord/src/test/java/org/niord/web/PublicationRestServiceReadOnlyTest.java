/*
 * Copyright 2026 Danish Maritime Authority.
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
package org.niord.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The old publication model is read-only over REST: every handler of {@link PublicationRestService} is a GET. An issue
 * imported from an old publication serves its files from that publication's folder, so an address that wrote an old
 * publication or its files could change a released document. New publications are made as series, issues and one-offs.
 */
class PublicationRestServiceReadOnlyTest {

    @Test
    void everyHandlerIsAGet() {
        Map<Method, RequestMapping> handlers = MethodIntrospector.selectMethods(PublicationRestService.class,
                (MethodIntrospector.MetadataLookup<RequestMapping>) method ->
                        AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class));
        assertTrue(handlers.size() >= 6, "the reads are still served: " + handlers.keySet());

        Set<String> notReads = new TreeSet<>();
        handlers.forEach((method, mapping) -> {
            // A mapping that names no verb takes every verb
            if (!Set.of(RequestMethod.GET).equals(Set.of(mapping.method()))) {
                notReads.add(method.getName());
            }
        });
        assertEquals(Set.of(), notReads, "handlers of the old publications that are not a GET");
    }
}
