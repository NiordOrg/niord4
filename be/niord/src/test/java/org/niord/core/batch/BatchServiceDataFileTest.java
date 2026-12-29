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
package org.niord.core.batch;

import java.nio.file.Files;
import org.junit.jupiter.api.io.TempDir;
import org.niord.core.web.NiordWebException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.unit.DataSize;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link BatchService#resolveDataFile}: a batch data file lies directly inside its job's execution folder.
 * Below the batch-job root is not enough: the sibling {@code in} folders start the job they are named after
 * with whatever file lands in them.
 */
class BatchServiceDataFileTest {

    /** An execution folder as BatchService computes it: [root]/[jobName]/execution/[year]/[month]/[jobNo] */
    private static final Path JOB_FOLDER = Paths.get("batch-jobs", "chart-import", "execution", "2026", "9", "7")
            .toAbsolutePath().normalize();

    @Test
    void aBareNameResolvesDirectlyInsideTheJobFolder() {
        assertEquals(JOB_FOLDER.resolve("charts.json"), BatchService.resolveDataFile(JOB_FOLDER, "charts.json"));
        assertEquals(JOB_FOLDER.resolve("Søkort (2).json"), BatchService.resolveDataFile(JOB_FOLDER, "Søkort (2).json"));
    }

    @Test
    void aNameThatClimbsOutOfTheJobFolderIsRefused() {
        for (String name : new String[] {
                "../../../../other-job/in/x.json",
                "../x.json",
                "sub/../../x.json" }) {
            assertThrows(IllegalArgumentException.class, () -> BatchService.resolveDataFile(JOB_FOLDER, name),
                    "'" + name + "' must be refused");
        }
    }

    @Test
    void aNameInASubFolderOrInAbsoluteFormIsRefused() {
        String absolute = JOB_FOLDER.getRoot().resolve("x.json").toString();
        for (String name : new String[] { "sub/x.json", absolute, "", ".", ".." }) {
            assertThrows(IllegalArgumentException.class, () -> BatchService.resolveDataFile(JOB_FOLDER, name),
                    "'" + name + "' must be refused");
        }
    }

    @Test
    void aMissingNameIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> BatchService.resolveDataFile(JOB_FOLDER, null));
    }

    // ------------------------------------------------------------------ the room for an upload

    /** A service on the given batch job root, with an upload limit of 100 bytes */
    private static BatchService service(Path root, DataSize minFree) {
        BatchService service = new BatchService();
        ReflectionTestUtils.setField(service, "batchJobRoot", root);
        ReflectionTestUtils.setField(service, "batchFileExpiryDays", 10);
        service.uploadLimit = DataSize.ofBytes(100);
        service.uploadMinFree = minFree;
        return service;
    }

    @Test
    void anUploadIsTakenWhileTheBatchFilesStayWithinTheLimitTogether(@TempDir Path root) throws Exception {
        BatchService service = service(root, DataSize.ofBytes(0));
        service.checkRoomForUpload(100);

        Files.write(Files.createDirectories(root.resolve("chart-import/execution/2026/9/7")).resolve("charts.json"),
                new byte[40]);
        Files.write(Files.createDirectories(root.resolve("batch-set/execution/x")).resolve("a.json"), new byte[20]);
        service.checkRoomForUpload(40);

        NiordWebException e = assertThrows(NiordWebException.class, () -> service.checkRoomForUpload(41));
        assertEquals(413, e.getStatusCode().value());
        assertTrue(e.getReason().contains("deleted after 10 days"), e.getReason());
    }

    @Test
    void anUploadThatWouldFillTheVolumeIsRefused(@TempDir Path root) {
        // The folder is not made before the first job: its volume is that of the folder above it
        BatchService service = service(root.resolve("not/made/yet"), DataSize.ofTerabytes(1_000_000));

        NiordWebException e = assertThrows(NiordWebException.class, () -> service.checkRoomForUpload(1));

        assertEquals(413, e.getStatusCode().value());
        assertTrue(e.getReason().contains("nearly full"), e.getReason());
        service(root.resolve("not/made/yet"), DataSize.ofBytes(1)).checkRoomForUpload(1);
    }
}
