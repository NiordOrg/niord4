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

package org.niord.core.publication.series.vo;

import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.niord.model.publication.PublicationVo;

/**
 * A publication as the public API answers with it: {@link PublicationVo}, and the edition of an issue whose name does
 * not tell it from another edition.
 *
 * A class of its own, because PublicationVo is a published format that gains no field. The JSON of a publication
 * without an edition is that of PublicationVo to the byte.
 */
@Schema(name = "Publication", description = "Publication model")
public class PublicPublicationVo extends PublicationVo {

    /** Set only where another edition of the issue has the same name; see IssueEditions. */
    private String edition;

    public String getEdition() {
        return edition;
    }

    public void setEdition(String edition) {
        this.edition = edition;
    }
}
