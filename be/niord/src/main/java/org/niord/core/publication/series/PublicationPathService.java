/*
 * Copyright 2016 Danish Maritime Authority.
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

import org.niord.core.settings.annotation.Setting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

/**
 * Where the publication previews live: a cache on the application's volume, which nothing backs up.
 * <p>
 * A publication's own files and the archive of its superseded editions are rows of the repository store
 * ({@link org.niord.core.repo.RepoStore}), the archive under a root no repository endpoint serves
 * ({@link IssueArchiveService}); the preview of an open issue is the one publication file that stays on disk,
 * found by listing its folder and swept after seven days ({@link IssuePreviewService}). The preview folder is
 * created at start, when the settings are in.
 */
@Service
public class PublicationPathService {

    private static final Logger log = LoggerFactory.getLogger(PublicationPathService.class);

    private static final Pattern LANGUAGE_FOLDER = Pattern.compile("[A-Za-z0-9_-]+");

    @Setting(value = "publicationPreviewRootPath", defaultValue = "${niord.home}/publication-preview", editable = false,
            description = "Root directory for publication previews: a cache on the application's volume, swept after"
                    + " seven days. Deployment configuration, not on the Settings page: set by an environment variable or system property of this name, or the settings file.")
    Path previewRoot;


    @EventListener(ApplicationReadyEvent.class)
    void init() {
        if (previewRoot == null) {
            throw new IllegalStateException("publicationPreviewRootPath is not configured");
        }
        try {
            Files.createDirectories(previewRoot);
        } catch (IOException e) {
            throw new IllegalStateException("could not create " + previewRoot + ": " + e.getMessage());
        }
        log.info("Publication preview root: {}", previewRoot);
    }

    public Path previewRoot() {
        return previewRoot;
    }

    /**
     * Where a preview generation is rendered to.
     *
     * @throws IllegalArgumentException when the language is not a plain folder name, or the file would not lie
     *         below the preview root
     */
    public Path previewPathFor(String issuePublicId, String lang, long generation, String fileName) {
        return belowPreviewRoot(previewFolderFor(issuePublicId, lang).resolve(generation + "-" + fileName));
    }

    /** The folder one language's previews of an issue lie in; refuses what {@link #previewPathFor} refuses */
    Path previewFolderFor(String issuePublicId, String lang) {
        return belowPreviewRoot(previewRoot.resolve(issuePublicId).resolve(languageFolder(lang)));
    }

    private Path belowPreviewRoot(Path path) {
        Path normalized = path.normalize();
        Path root = previewRoot.normalize();
        if (!normalized.startsWith(root) || normalized.equals(root)) {
            throw new IllegalArgumentException("a preview lies below the preview folder, which this does not: " + path);
        }
        return normalized;
    }

    /**
     * Whether a language can name a folder of its own: letters, digits, hyphens and underscores only. Wider than
     * the codes a series may be saved with, so a language stored before that rule keeps its files.
     */
    static boolean isLanguageFolder(String lang) {
        return lang != null && LANGUAGE_FOLDER.matcher(lang).matches();
    }

    /** The language as the name of its folder; one that cannot name a folder is refused */
    static String languageFolder(String lang) {
        if (!isLanguageFolder(lang)) {
            throw new IllegalArgumentException("not a language code: " + lang);
        }
        return lang;
    }
}
