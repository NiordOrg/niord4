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
package org.niord.build;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The image references the chart renders ({@code niord.image} in
 * {@code be/k8s/helm/niord/templates/_helpers.tpl}), with and without a content hash
 * ({@code <component>.image.digest}), read from what {@code helm template} prints.
 *
 * <p>Without helm on the machine the tests are skipped; in CI, whose runners have it, they fail instead.
 */
class ChartImageTest {

    /** The chart, from niord-base's directory, where Surefire runs */
    static final Path CHART = Path.of("../k8s/helm/niord");

    static final String APP_DIGEST = "sha256:" + "0123456789abcdef".repeat(4);

    static final String INFO_DIGEST = "sha256:" + "fedcba9876543210".repeat(4);

    static final String[] INFO = {"--set", "info.enabled=true", "--set", "info.image.repository=niord-xx-info"};

    static final Pattern IMAGE = Pattern.compile("(?m)^\\s*(?:- )?image: \"?([^\"\\s]+)\"?\\s*$");

    @TempDir
    Path dir;

    /** The result of a render */
    record Render(int status, String out, String err) {

        List<String> images() {
            assertEquals(0, status, err);
            List<String> images = new ArrayList<>();
            Matcher m = IMAGE.matcher(out);
            while (m.find()) {
                images.add(m.group(1));
            }
            return images;
        }

        /** The one reference to an image of the repository */
        String image(String repository) {
            List<String> found = images().stream().filter(i -> i.contains(repository + ":")).distinct().toList();
            assertEquals(1, found.size(), repository + " in " + images());
            return found.getFirst();
        }
    }

    @BeforeAll
    static void helmIsInstalled() {
        boolean helm;
        try {
            Process p = new ProcessBuilder("helm", "version", "--short")
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            helm = p.waitFor(30, TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (IOException e) {
            helm = false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            helm = false;
        }
        if (System.getenv("CI") != null) {
            assertTrue(helm, "helm is on the CI runner");
        }
        assumeTrue(helm, "no helm on this machine");
    }

    @Test
    void withoutADigestEveryImageIsNamedByItsTag() throws Exception {
        Render render = helm(INFO);

        assertEquals("niord/niord-app-en:" + appVersion(), render.image("niord-app-en"));
        assertEquals("niord-xx-info:" + appVersion(), render.image("niord-xx-info"));
        assertTrue(render.images().size() > 5, render.images().toString());
        assertTrue(render.images().stream().noneMatch(i -> i.contains("@")), render.images().toString());
    }

    /** Values of an older release have no digest key, which reads as an empty one */
    @Test
    void anEmptyAndAMissingDigestRenderTheSame() throws Exception {
        Render empty = helm(INFO);
        Render missing = helm(INFO, "--set", "app.image.digest=null", "--set", "info.image.digest=null");

        assertEquals(0, missing.status(), missing.err());
        assertEquals(empty.out(), missing.out());
    }

    @Test
    void aDigestFollowsTheTag() throws Exception {
        Render render = helm(INFO, "--set", "global.imageRegistry=registry.example.org/niord",
                "--set-string", "app.image.tag=4.0.1", "--set-string", "info.image.tag=4.0.2",
                "--set", "app.image.digest=" + APP_DIGEST, "--set", "info.image.digest=" + INFO_DIGEST);

        assertEquals("registry.example.org/niord/niord/niord-app-en:4.0.1@" + APP_DIGEST,
                render.image("niord-app-en"));
        assertEquals("registry.example.org/niord/niord-xx-info:4.0.2@" + INFO_DIGEST,
                render.image("niord-xx-info"));
    }

    @Test
    void theInfoImageTakesTheAppsTagAndItsOwnDigest() throws Exception {
        Render render = helm(INFO, "--set-string", "app.image.tag=4.0.1",
                "--set", "app.image.digest=" + APP_DIGEST, "--set", "info.image.digest=" + INFO_DIGEST);

        assertEquals("niord-xx-info:4.0.1@" + INFO_DIGEST, render.image("niord-xx-info"));
    }

    @Test
    void theInfoImageDoesNotTakeTheAppsDigest() throws Exception {
        Render render = helm(INFO, "--set-string", "app.image.tag=4.0.1", "--set", "app.image.digest=" + APP_DIGEST);

        assertEquals("niord/niord-app-en:4.0.1@" + APP_DIGEST, render.image("niord-app-en"));
        assertEquals("niord-xx-info:4.0.1", render.image("niord-xx-info"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"proxy", "postgres", "keycloak", "mailhog", "busybox"})
    void everyOtherComponentTakesADigestToo(String component) throws Exception {
        List<String> before = helm().images();
        List<String> after = helm("--set", component + ".image.digest=" + APP_DIGEST).images();

        assertNotEquals(before, after);
        assertEquals(before, after.stream().map(i -> i.replace("@" + APP_DIGEST, "")).toList());
        assertEquals(1, after.stream().filter(i -> i.contains("@")).distinct().count(), after.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
            "sha256:0123456789abcdef",
            "sha256:0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF",
            "@sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
            "sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0",
            "false"})
    void aMalformedDigestFailsTheRender(String digest) throws Exception {
        for (String component : List.of("app", "info")) {
            Render render = helm(INFO, "--set", component + ".image.digest=" + digest);

            assertNotEquals(0, render.status(), component + ": " + digest);
            assertTrue(render.err().contains(component + ".image.digest is \"" + digest
                    + "\": it is the image's content hash, sha256: and 64 lower-case hex digits, or empty"),
                    render.err());
        }
    }

    // ------------------------------------------------------------------------------------------- //

    Render helm(String[] first, String... more) throws Exception {
        List<String> args = new ArrayList<>(List.of(first));
        args.addAll(List.of(more));
        return helm(args.toArray(String[]::new));
    }

    /** Renders the chart with the arguments; the mode is the one value it requires */
    Render helm(String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("helm", "template", "niord", CHART.toString(),
                "--set", "app.settings.mode=test"));
        command.addAll(List.of(args));
        Path out = dir.resolve("out");
        Path err = dir.resolve("err");
        Process p = new ProcessBuilder(command).redirectOutput(out.toFile()).redirectError(err.toFile()).start();
        if (!p.waitFor(60, TimeUnit.SECONDS)) {
            p.destroyForcibly().waitFor();
            throw new AssertionError("helm template did not end within a minute");
        }
        return new Render(p.exitValue(), Files.readString(out, StandardCharsets.UTF_8),
                Files.readString(err, StandardCharsets.UTF_8));
    }

    static String appVersion() throws IOException {
        Matcher m = Pattern.compile("(?m)^appVersion: \"([^\"]+)\"")
                .matcher(Files.readString(CHART.resolve("Chart.yaml"), StandardCharsets.UTF_8));
        assertTrue(m.find(), "Chart.yaml has an appVersion");
        return m.group(1);
    }
}
