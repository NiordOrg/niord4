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
package org.niord.core.publication.series.legacy;

import org.junit.jupiter.api.Test;
import org.niord.core.publication.series.PublicationTxRunner;
import org.niord.core.web.NiordWebException;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One dry run of the legacy import at a time ({@link LegacyImportService#dryRun()}). No database. */
class LegacyImportOneDryRunTest {

    @Test
    void aSecondDryRunIsRefusedUntilTheFirstHasEndedOrFailed() throws Exception {
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        LegacyImportService service = new LegacyImportService();
        service.txRunner = new PublicationTxRunner() {
            @Override
            public <T> T callWithImportBudget(Supplier<T> work) {
                running.countDown();
                try {
                    assertTrue(release.await(30, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return null;
            }
        };

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<LegacyImportReportVo> first = executor.submit(service::dryRun);
            assertTrue(running.await(10, TimeUnit.SECONDS), "the first dry run is under way");

            NiordWebException refused = assertThrows(NiordWebException.class, service::dryRun);
            assertEquals(409, refused.getStatusCode().value());

            release.countDown();
            assertNull(first.get(10, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            executor.shutdownNow();
        }

        // After the first a dry run is accepted, and after one that failed too
        service.txRunner = new PublicationTxRunner() {
            @Override
            public <T> T callWithImportBudget(Supplier<T> work) {
                throw new IllegalStateException("the estate cannot be read");
            }
        };
        assertThrows(IllegalStateException.class, service::dryRun);
        assertThrows(IllegalStateException.class, service::dryRun);
    }
}
