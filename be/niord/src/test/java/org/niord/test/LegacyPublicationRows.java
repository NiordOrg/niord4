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
package org.niord.test;

import org.niord.core.publication.Publication;
import org.niord.core.publication.PublicationService;
import org.niord.core.publication.vo.SystemPublicationVo;
import org.niord.core.util.JsonUtils;

import java.util.Map;

/**
 * Rows of the old publication model for the tests. No REST address makes, changes or removes one, so a test makes its
 * row the way the {@code publication-import} job does, through the service and from the same JSON shape, in a committed
 * transaction of its own, and removes it again.
 */
public final class LegacyPublicationRows {

    private LegacyPublicationRows() {
    }

    /** Commits the publication of the JSON body and answers its publicationId */
    public static String create(PublicationService service, Map<String, Object> body) {
        return Tx.requiringNew().call(() -> {
            SystemPublicationVo vo = JsonUtils.fromJson(JsonUtils.toJson(body), SystemPublicationVo.class);
            return service.createPublication(new Publication(vo)).getPublicationId();
        });
    }

    /** Removes the publication with its descriptions, if it is there */
    public static void remove(PublicationService service, String publicationId) {
        Tx.requiringNew().run(() -> {
            Publication publication = service.findByPublicationId(publicationId);
            if (publication != null) {
                service.remove(publication);
            }
        });
    }
}
