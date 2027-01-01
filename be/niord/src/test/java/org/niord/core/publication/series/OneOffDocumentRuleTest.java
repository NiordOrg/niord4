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

package org.niord.core.publication.series;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Which settings a one-off may be saved with, given the documents its languages have. */
public class OneOffDocumentRuleTest {

    private static final String LINK = "https://example.test/a.pdf";

    /** One language's document: a file by its path, and a link. */
    private record Row(String path, String link) {
    }

    private static final Row NOTHING = new Row(null, null);

    private static final Row FILE_A = new Row("publications/1/a.pdf", null);

    private static final Row FILE_B = new Row("publications/1/b.pdf", null);

    /** The code the save is refused with, or null where it is accepted; the rows are as before and as after it. */
    private static String save(ContentMode from, boolean perLanguageBefore, ContentMode to, boolean perLanguage,
                               List<Row> stored, List<Row> rows) {
        PublicationSeries series = new PublicationSeries();
        series.setKind(SeriesKind.ONE_OFF);
        series.setContentMode(to);
        series.setLanguageSpecific(perLanguage);
        PublicationIssue issue = new PublicationIssue();
        issue.setId(1);
        issue.setSeries(series);
        Map<String, IssueLanguages.Document> documents = new LinkedHashMap<>();
        List<String> languages = List.of("da", "en");
        for (int i = 0; i < rows.size(); i++) {
            PublicationIssueDesc desc = issue.createDesc(languages.get(i));
            desc.setFilePath(rows.get(i).path());
            desc.setLink(rows.get(i).link());
            documents.put(languages.get(i), new IssueLanguages.Document(null, stored.get(i).link(), null));
        }
        IssueLanguages.Before before = from == null ? IssueLanguages.Before.NONE
                : new IssueLanguages.Before(languages, from, perLanguageBefore, Map.of(1, documents));
        try {
            OneOffDocumentRule.check(before, series, issue);
            return null;
        } catch (IssueLifecycleService.TransitionRefusedException e) {
            return e.code();
        }
    }

    private static String save(ContentMode from, boolean perLanguageBefore, ContentMode to, boolean perLanguage,
                               Row... rows) {
        return save(from, perLanguageBefore, to, perLanguage, Arrays.asList(rows), Arrays.asList(rows));
    }

    /** Turned off on an uploaded publication, or arrived at from another type */
    @Test
    public void oneFileForEveryLanguageIsRefusedWhileTheFilesDiffer() {
        String refused = OneOffDocumentRule.FILES_DIFFER_BY_LANGUAGE;
        ContentMode uploaded = ContentMode.UPLOADED_FILE;
        Row behindALink = new Row(FILE_B.path(), LINK);
        assertEquals(refused, save(uploaded, true, uploaded, false, FILE_A, FILE_B));
        assertEquals(refused, save(uploaded, true, uploaded, false, FILE_A, behindALink), "a file behind a link");
        for (boolean perLanguage : List.of(true, false)) {
            assertEquals(refused, save(ContentMode.EXTERNAL_LINK, perLanguage, uploaded, false, FILE_A, FILE_B));
        }

        assertEquals(null, save(uploaded, true, uploaded, false, FILE_A, FILE_A), "one file, shared");
        assertEquals(null, save(uploaded, true, uploaded, false, FILE_A, NOTHING));
        assertEquals(null, save(uploaded, true, uploaded, false, new Row(null, LINK), new Row(null, LINK + "2")));
    }

    /** The other direction, the same setting again, and the types whose documents the setting does not decide */
    @Test
    public void theSettingIsJudgedOnlyWhereItChangesAndDecides() {
        ContentMode uploaded = ContentMode.UPLOADED_FILE;
        assertEquals(null, save(uploaded, false, uploaded, true, FILE_A, FILE_A));
        assertEquals(null, save(uploaded, false, uploaded, false, FILE_A, FILE_B), "stored so before");
        for (ContentMode mode : List.of(ContentMode.EXTERNAL_LINK, ContentMode.GENERATED_FROM_QUERY)) {
            assertEquals(null, save(mode, true, mode, false, FILE_A, FILE_B));
            assertEquals(null, save(uploaded, true, mode, false, FILE_A, FILE_B));
        }
    }

    @Test
    public void referenceOnlyIsRefusedWhileALanguageHasADocument() {
        String refused = OneOffDocumentRule.DOCUMENT_STILL_SERVED;
        for (ContentMode from : new ContentMode[]{ContentMode.UPLOADED_FILE, ContentMode.EXTERNAL_LINK,
                ContentMode.GENERATED_FROM_QUERY, null}) {
            assertEquals(refused, save(from, true, ContentMode.NONE, true, NOTHING, FILE_A), "from " + from);
            assertEquals(refused, save(from, true, ContentMode.NONE, true, new Row(null, LINK), NOTHING));
            assertEquals(null, save(from, true, ContentMode.NONE, true, NOTHING, NOTHING), "from " + from);
        }
    }

    /** One stored with a document is saved as it is, and is given no other link */
    @Test
    public void aReferenceOnlyOneIsRefusedOnlyANewLink() {
        ContentMode none = ContentMode.NONE;
        Row linked = new Row(null, LINK);
        assertEquals(null, save(none, true, none, false, FILE_A, linked));
        assertEquals(OneOffDocumentRule.DOCUMENT_STILL_SERVED,
                save(none, true, none, true, List.of(NOTHING, FILE_A), List.of(linked, FILE_A)));
        assertEquals(OneOffDocumentRule.DOCUMENT_STILL_SERVED,
                save(none, true, none, true, List.of(linked), List.of(new Row(null, LINK + "2"))));
        assertEquals(null, save(none, true, none, true, List.of(linked, FILE_A), List.of(NOTHING, FILE_A)),
                "a link less");
    }

    @Test
    public void aPublicationWithoutAnIssueIsNotJudged() {
        OneOffDocumentRule.check(IssueLanguages.Before.NONE, new PublicationSeries(), null);
    }
}
