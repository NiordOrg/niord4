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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.niord.core.publication.series.vo.SystemPublicationIssueDescVo;
import org.niord.core.publication.series.vo.SystemPublicationIssueVo;

import java.util.Date;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which languages of an issue share a document, whose row it is filed under, and what readers get. */
public class IssueDocumentsTest {

    /** An issue in da, de and en; a dash is a language without a file. */
    private static PublicationIssue issue(ContentMode mode, boolean languageSpecific, IssueStatus status, String da,
                                          String de, String en) {
        PublicationSeries series = new PublicationSeries();
        series.setSeriesId("tables");
        series.setContentMode(mode);
        series.setLanguageSpecific(languageSpecific);
        PublicationIssue issue = new PublicationIssue();
        issue.setSeries(series);
        issue.setPublicId("issue");
        issue.setRepoPath("publications/issue");
        issue.setStatus(status);
        file(issue.createDesc("en"), en);
        file(issue.createDesc("da"), da);
        file(issue.createDesc("de"), de);
        return issue;
    }

    private static void file(PublicationIssueDesc desc, String file) {
        desc.setName("Tables");
        if (!"-".equals(file)) {
            desc.setFileName(file + ".pdf");
            desc.setFilePath("publications/issue/" + file + ".pdf");
        }
    }

    private static String heldBy(PublicationIssue issue) {
        return List.of("da", "de", "en").stream()
                .map(lang -> String.valueOf(IssueDocuments.fileHeldBy(issue.getDesc(lang))))
                .collect(Collectors.joining(" "));
    }

    /**
     * The files of da, de and en, the language of the upload, the rows it changes, and the row each language's file
     * is filed under. The file "a" was uploaded in en, where en has it.
     */
    @ParameterizedTest
    @CsvSource({
            // one file for every language: all that have it, in any status and with any type
            "UPLOADED_FILE,         false, OPEN,      a, a, a, da, da de en, en en en",
            "UPLOADED_FILE,         false, PUBLISHED, a, a, a, da, da de en, en en en",
            "UPLOADED_FILE,         false, RETIRED,   a, a, a, da, da de en, en en en",
            "GENERATED_FROM_QUERY,  false, OPEN,      a, a, a, de, da de en, en en en",
            "EXTERNAL_LINK,         false, RETIRED,   a, a, -, de, da de,    da da null",
            // a language without a file joins the one file of an uploaded publication, and no other
            "UPLOADED_FILE,         false, OPEN,      -, -, a, da, en,       en en en",
            "UPLOADED_FILE,         false, PUBLISHED, -, a, a, da, de en,    en en en",
            "GENERATED_FROM_QUERY,  false, OPEN,      -, a, a, da, da,       null en en",
            "UPLOADED_FILE,         false, OPEN,      -, -, -, de, de,       null null null",
            // a file per language: together once released, each alone before and after
            "UPLOADED_FILE,         true,  PUBLISHED, a, a, a, da, da de en, en en en",
            "UPLOADED_FILE,         true,  PUBLISHED, a, b, a, da, da en,    en de en",
            "UPLOADED_FILE,         true,  OPEN,      a, a, a, da, da,       da de en",
            "UPLOADED_FILE,         true,  RETIRED,   a, a, a, en, en,       da de en",
            "UPLOADED_FILE,         true,  PUBLISHED, -, a, a, da, da,       null en en",
            // files at different addresses never go together
            "UPLOADED_FILE,         false, PUBLISHED, b, c, a, de, de,       da de en",
    })
    public void theLanguagesThatShareAFile(ContentMode mode, boolean languageSpecific, IssueStatus status, String da,
                                           String de, String en, String uploadedFor, String together, String heldBy) {
        PublicationIssue issue = issue(mode, languageSpecific, status, da, de, en);
        if ("a".equals(en)) {
            issue.getDesc("en").setFileSource(FileSource.UPLOADED);
        }

        assertEquals(together, IssueDocuments.replacedTogether(issue.getDesc(uploadedFor)).stream()
                .map(PublicationIssueDesc::getLang).collect(Collectors.joining(" ")));
        assertEquals(heldBy, heldBy(issue));
    }

    /** A link to the language's own file is the file; any other link is a link, also one to the path on another host */
    @ParameterizedTest
    @CsvSource(nullValues = "null", value = {
            "a, null,                                                          FILE",
            "-, null,                                                          FILE", // da's, the one file of all
            "a, /rest/repo/file/publications/issue/a.pdf,                      FILE",
            "-, /rest/repo/file/publications/issue/a.pdf,                      FILE",
            "a, /rest/repo/file/publications/issue/b.pdf,                      LINK",
            "a, https://example.test/rest/repo/file/publications/issue/a.pdf,  LINK",
            "-, https://example.test/a.pdf,                                    LINK",
    })
    public void whatReadersOfALanguageGet(String file, String link, String servedBy) {
        PublicationIssue issue = issue(ContentMode.UPLOADED_FILE, false, IssueStatus.OPEN, "a", "-", file);
        issue.getDesc("en").setLink(link);

        assertEquals(servedBy, IssueDocuments.servedBy(issue.getDesc("en")));
    }

    /** An address with spaces or encoded characters names the file it is the address of, however it is spelled */
    @Test
    public void anAddressNamesItsFileInEverySpelling() {
        String path = "publications/issue/Tables æ 50%.pdf";
        for (String spelling : List.of("Tables æ 50%25.pdf", "Tables%20%C3%A6%2050%25.pdf")) {
            assertTrue(IssueFileService.namesFile("/rest/repo/file/publications/issue/" + spelling, path), spelling);
        }
        assertFalse(IssueFileService.namesFile("/rest/repo/file/publications/issue/Tables.pdf", path));
    }

    /** A language without a document has none of the two on the wire, and one that shares a file says whose it is */
    @Test
    public void theEditorsReadSaysWhatIsServedAndWhereTheFileIsFiled() {
        PublicationIssue issue = issue(ContentMode.UPLOADED_FILE, true, IssueStatus.PUBLISHED, "a", "-", "a");
        issue.getDesc("en").setLink("https://example.test/en.pdf");
        issue.setPublicFrom(new Date());

        List<SystemPublicationIssueDescVo> descs = issue.toVo(SystemPublicationIssueVo.class).getDescs().stream()
                .map(SystemPublicationIssueDescVo.class::cast).toList();

        assertEquals("LINK", descs.get(0).getServedBy());
        assertEquals("da", descs.get(0).getFileHeldBy(), "the file behind the link");
        assertEquals("FILE", descs.get(1).getServedBy());
        assertEquals("da", descs.get(1).getFileHeldBy());
        assertNull(descs.get(2).getServedBy());
        assertNull(descs.get(2).getFileHeldBy());
    }
}
