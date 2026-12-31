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

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What a release of an open issue at one cut-off would be called, and whether it opens the next issue.
 *
 * An issue is named from the cut-off it is stamped with, so both names depend on the instant the question is asked
 * for: a week released a few days early is the week it goes out in, whatever the open issue has been called.
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
@JsonPropertyOrder({"names", "opensNext", "nextNames"})
public class IssueReleaseVo {

    /** The name the issue gets, by language. */
    private Map<String, String> names = new LinkedHashMap<>();

    /** Whether the release opens the next issue of the series. */
    private boolean opensNext;

    /** The next issue's name, by language; empty where none opens. */
    private Map<String, String> nextNames = new LinkedHashMap<>();

    public Map<String, String> getNames() {
        return names;
    }

    public void setNames(Map<String, String> names) {
        this.names = names;
    }

    public boolean isOpensNext() {
        return opensNext;
    }

    public void setOpensNext(boolean opensNext) {
        this.opensNext = opensNext;
    }

    public Map<String, String> getNextNames() {
        return nextNames;
    }

    public void setNextNames(Map<String, String> nextNames) {
        this.nextNames = nextNames;
    }
}
