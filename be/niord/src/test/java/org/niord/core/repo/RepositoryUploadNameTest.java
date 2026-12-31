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
package org.niord.core.repo;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockMultipartHttpServletRequest;
import org.springframework.util.unit.DataSize;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * An upload takes the first free name of its folder ({@link RepositoryService#uploadRows}), and the file, which can
 * be 50 MB, is sent to the database for that name alone, not once for each name that is taken.
 */
class RepositoryUploadNameTest {

    private static final String FOLDER = "temp/edit/1";

    private final RepoStore store = mock(RepoStore.class);

    /** The paths that have a row */
    private final Set<String> rows = new HashSet<>();

    /** The paths another upload takes between the look-up of the name and the write */
    private final Set<String> takenMeanwhile = new HashSet<>();

    /** The paths the file was sent to the store for, in order */
    private final List<String> sent = new ArrayList<>();

    @BeforeEach
    void setUp() {
        when(store.usageBelow(anyString())).thenReturn(new RepoStore.Usage(0, 0));
        when(store.exists(anyString())).thenAnswer(call -> rows.contains(call.<String>getArgument(0)));
        when(store.writeNew(anyString(), any(), anyLong(), any())).thenAnswer(call -> {
            String path = call.getArgument(0);
            sent.add(path);
            if (takenMeanwhile.contains(path) || !rows.add(path)) {
                return Optional.empty();
            }
            Instant now = Instant.now();
            return Optional.of(new RepoFileInfo(path, RepoPaths.folderOf(path), RepoPaths.nameOf(path),
                    call.<Long>getArgument(2), null, now, now, null));
        });
    }

    private List<String> upload(String... names) throws Exception {
        RepositoryService service = new RepositoryService(store, null, null, null, null, null, null,
                DataSize.ofMegabytes(1), DataSize.ofMegabytes(1));
        MockMultipartHttpServletRequest request = new MockMultipartHttpServletRequest();
        for (String name : names) {
            request.addFile(new MockMultipartFile("file", name, "application/pdf",
                    "content".getBytes(StandardCharsets.UTF_8)));
        }
        return service.uploadRows(FOLDER, request).stream().map(RepoFileInfo::path).toList();
    }

    @Test
    void aFileWhoseNameIsTakenIsSentOnceForTheFirstFreeName() throws Exception {
        rows.addAll(List.of(FOLDER + "/report.pdf", FOLDER + "/report 2.pdf", FOLDER + "/report 3.pdf"));

        assertEquals(List.of(FOLDER + "/report 4.pdf"), upload("report.pdf"));
        assertEquals(List.of(FOLDER + "/report 4.pdf"), sent);
    }

    @Test
    void twoFilesOfOneNameInOneUploadAreSentOnceEach() throws Exception {
        List<String> expected = List.of(FOLDER + "/report.pdf", FOLDER + "/report 2.pdf");

        assertEquals(expected, upload("report.pdf", "report.pdf"));
        assertEquals(expected, sent);
    }

    /** The number is the end of the name when there is no extension: no full stop follows it */
    @Test
    void aTakenNameWithoutAnExtensionGetsNoFullStop() throws Exception {
        assertEquals(List.of(FOLDER + "/README", FOLDER + "/README 2", FOLDER + "/README 3"),
                upload("README", "README", "README"));
    }

    /** The write decides: a name that was free when it was looked up may be taken by another upload meanwhile */
    @Test
    void aNameTakenByAnotherUploadMeanwhileGivesTheNextFreeName() throws Exception {
        rows.add(FOLDER + "/report 2.pdf");
        takenMeanwhile.add(FOLDER + "/report.pdf");

        assertEquals(List.of(FOLDER + "/report 3.pdf"), upload("report.pdf"));
        assertEquals(List.of(FOLDER + "/report.pdf", FOLDER + "/report 3.pdf"), sent);
    }
}
