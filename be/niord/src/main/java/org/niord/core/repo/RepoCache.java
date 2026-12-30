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
package org.niord.core.repo;

import jakarta.inject.Inject;
import org.apache.commons.io.FilenameUtils;
import org.apache.commons.lang3.StringUtils;
import org.niord.core.settings.SettingsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.HexFormat;
import java.util.List;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The cache tree on the application's volume: the derived files the repository used to keep next to their
 * originals, the image thumbnails ({@code <name>_thumb_<size>.<ext>}) and the generated map images
 * ({@code map_<size>_<version>.png}), now mirrored under {@code <home>/cache/<repository path>}, and the copies of
 * stored PDFs a non-production deployment serves with the test-data mark ({@code testdata_...pdf}, see
 * {@link #testDataCopyName}). Nothing backs the tree up; a file that is missing is made again on the next request.
 * <p>
 * The home is the {@code niord.home} setting, which a deployment points at its volume; when nothing names it the
 * tree lives under the JVM's temporary folder, as the tile cache does.
 */
@Service
public class RepoCache {

    /** The folder under the home that holds the cache tree */
    public static final String CACHE_FOLDER = "cache";

    /**
     * The name of a thumbnail of the days the repository was on disk, {@code <name>_thumb_<size>.<ext>}, which the
     * import meets beside its source and the cache adopts once: group 1 the source's base name, group 2 the size
     * (one of {@link IconSize}), group 3 the extension. A thumbnail the cache draws carries its content's hash too.
     */
    public static final Pattern THUMBNAIL = Pattern.compile("(.+)_thumb_(32|64|128)\\.([A-Za-z0-9]+)");

    /** The characters of a row's hash a thumbnail's name carries */
    private static final int HASH_IN_NAME = 16;

    /**
     * The longest file name, in UTF-8 bytes, a thumbnail's name carries whole. A volume takes names of 255 bytes, and
     * the thumbnail's adds up to 36: the size, the hash and the mark of a refusal
     */
    private static final int MAX_NAME_IN_NAME = 200;

    /** The start of the name of a stored PDF's copy with the test-data mark */
    static final String TEST_DATA_COPY = "testdata_";

    /**
     * The name of a generated map image, {@code map_<size>[_<version>].png}: group 1 the size in pixels, group 2 the
     * portrayal's image version when the name has one
     */
    public static final Pattern MAP_IMAGE = Pattern.compile("map_(\\d{1,4})(?:_([0-9a-f]{1,32}))?\\.png");

    private static final Logger log = LoggerFactory.getLogger(RepoCache.class);

    @Inject
    SettingsService settingsService;

    private volatile Path home;

    /**
     * The home folder: the {@code niord.home} setting, else {@code <java.io.tmpdir>/niord}. Read once, at the first
     * use (a tile request or a thumbnail does not open a transaction for it); a changed setting needs a restart.
     */
    public Path home() {
        Path resolved = home;
        if (resolved == null) {
            resolved = resolveHome();
            home = resolved;
        }
        return resolved;
    }

    private Path resolveHome() {
        Object home = settingsService.get(SettingsService.NIORD_HOME);
        if (home != null && StringUtils.isNotBlank(home.toString())) {
            try {
                return Path.of(home.toString().trim());
            } catch (InvalidPathException e) {
                log.warn("niord.home {} is not a path; the cache lives under the temporary folder", home);
            }
        }
        return Path.of(System.getProperty("java.io.tmpdir"), "niord");
    }

    /** The root of the cache tree */
    public Path root() {
        return home().resolve(CACHE_FOLDER);
    }

    /**
     * The place of a repository path in the cache tree. The path is normalised first, and one that is no path of the
     * repository is refused here, whoever hands it over: a row's path was normalised when it was written, but a
     * message's or an issue's folder is a stored string, and the place it names is read and written on the volume.
     *
     * @param repoPath the repository path
     * @return its place under the cache root
     * @throws IllegalArgumentException for null, the root, an absolute path or one that climbs out of the repository
     */
    public Path pathFor(String repoPath) {
        String key = RepoPaths.normalize(repoPath);
        if (key == null || key.isEmpty()) {
            throw new IllegalArgumentException("Not a path of the repository: " + repoPath);
        }
        return root().resolve(key);
    }

    /**
     * The name of the cached thumbnail of a row: {@code <name>_thumb_<size>_<hash>.<ext>}, the hash the start of the
     * row's content's. The thumbnail is the content's, so a file written again under its name, a save that copies
     * an older row over it, or a database restored to an earlier state names another thumbnail, drawn on request.
     * A name too long for the volume is replaced by its hash ({@link #thumbnailBase}).
     */
    public static String thumbnailName(String fileName, IconSize size, String sha256) {
        String hash = sha256 == null ? "0" : sha256.substring(0, Math.min(HASH_IN_NAME, sha256.length()));
        return String.format("%s_thumb_%d_%s.%s",
                thumbnailBase(fileName), size.getSize(), hash, FilenameUtils.getExtension(fileName));
    }

    /**
     * The start of the name of a file's thumbnails: its name without the extension or, for a name above
     * {@value #MAX_NAME_IN_NAME} bytes, the start of the hash of its name
     */
    private static String thumbnailBase(String fileName) {
        return fileName.getBytes(StandardCharsets.UTF_8).length > MAX_NAME_IN_NAME
                ? nameHash(fileName)
                : FilenameUtils.removeExtension(fileName);
    }

    /** The thumbnail's name of the days the repository was on disk: {@code <name>_thumb_<size>.<ext>} */
    public static String legacyThumbnailName(String fileName, IconSize size) {
        return String.format("%s_thumb_%d.%s",
                FilenameUtils.removeExtension(fileName), size.getSize(), FilenameUtils.getExtension(fileName));
    }

    /** The cached thumbnail of a row: {@link #thumbnailName} in the file's cache folder */
    public Path thumbnailFor(RepoFileInfo file, IconSize size) {
        return pathFor(file.folder()).resolve(thumbnailName(file.name(), size, file.sha256()));
    }

    /** Where the import put the thumbnail of the days the repository was on disk, if it did */
    public Path legacyThumbnailFor(RepoFileInfo file, IconSize size) {
        return pathFor(file.folder()).resolve(legacyThumbnailName(file.name(), size));
    }

    /**
     * The name of the copy of a stored PDF that a non-production deployment serves with the test-data mark:
     * {@code testdata_<name>_v<version>_<content>.pdf}. The name part is the start of the hash of the file's name, so
     * a file name of any length gives a name the volume takes and the copies of one file are found by it; the content
     * part is the start of the row's content hash (its time and size while it has none), so a file written again gets
     * another copy, as it gets another thumbnail; the version is the stamp's, so a changed mark makes every copy again.
     *
     * @param file the row
     * @param version the stamp's version
     * @return the copy's name
     */
    public static String testDataCopyName(RepoFileInfo file, int version) {
        String content = file.sha256() == null
                ? "u" + file.updated().toEpochMilli() + "-" + file.size()
                : file.sha256().substring(0, Math.min(HASH_IN_NAME, file.sha256().length()));
        return testDataCopyPrefix(file.name()) + "v" + version + "_" + content + ".pdf";
    }

    /** The start of the name of every test-data copy of a file of the name: {@code testdata_<name hash>_} */
    static String testDataCopyPrefix(String fileName) {
        return TEST_DATA_COPY + nameHash(fileName) + "_";
    }

    /** The start of the hash of a file's name, which stands for the name where it may be too long */
    private static String nameHash(String fileName) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(fileName.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, HASH_IN_NAME / 2);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The test-data copy of a row: {@link #testDataCopyName} in the file's cache folder */
    public Path testDataCopyFor(RepoFileInfo file, int version) {
        return pathFor(file.folder()).resolve(testDataCopyName(file, version));
    }

    /**
     * Every test-data copy of a repository path, of every content and stamp version, and the markers of the refused
     * ones
     */
    public List<Path> testDataCopiesOf(String repoPath) {
        String prefix = testDataCopyPrefix(RepoPaths.nameOf(repoPath));
        return cachedFilesOf(repoPath, name -> name.startsWith(prefix));
    }

    /**
     * Every cached file derived from a repository path, and the markers of the refused ones: its thumbnails, of every
     * size, content and age, and its test-data copies. What a delete of the row removes. The copies' name is hashed
     * only when the folder holds a copy, which a production deployment never makes.
     */
    public List<Path> thumbnailsOf(String repoPath) {
        String name = RepoPaths.nameOf(repoPath);
        String prefix = thumbnailBase(name) + "_thumb_";
        // A thumbnail of the days on disk carries the name itself, also a long one
        String legacyPrefix = FilenameUtils.removeExtension(name) + "_thumb_";
        return cachedFilesOf(repoPath, n -> n.startsWith(prefix) || n.startsWith(legacyPrefix)
                || n.startsWith(TEST_DATA_COPY) && n.startsWith(testDataCopyPrefix(name)));
    }

    /** The files of a repository path's cache folder whose names match */
    private List<Path> cachedFilesOf(String repoPath, Predicate<String> nameMatches) {
        String repoFolder = RepoPaths.folderOf(repoPath);
        if (repoFolder.isEmpty()) {
            // Nothing is written directly under the root, so nothing is cached there either
            return List.of();
        }
        Path folder = pathFor(repoFolder);
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(folder)) {
            return files.filter(p -> nameMatches.test(p.getFileName().toString())).toList();
        } catch (IOException e) {
            log.debug("Could not list the cache folder {}: {}", folder, e.toString());
            return List.of();
        }
    }

    /**
     * Deletes the cached files of a repository folder whose rows are gone, and the folder's place in the tree:
     * the thumbnails and map images of a deleted issue or message are not made again.
     *
     * @param folder the repository folder
     * @return the number of files deleted
     */
    public int evict(String folder) {
        Path root = pathFor(folder);
        if (!Files.isDirectory(root)) {
            return 0;
        }
        int deleted = 0;
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                try {
                    // Asked before the delete: afterwards nothing is a directory any more
                    boolean file = !Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS);
                    if (Files.deleteIfExists(p) && file) {
                        deleted++;
                    }
                } catch (IOException e) {
                    log.debug("Could not delete the cached file {}: {}", p, e.toString());
                }
            }
        } catch (IOException e) {
            log.warn("Could not evict the cache folder {}: {}", root, e.toString());
        }
        return deleted;
    }

    /**
     * Deletes the cached files of the temp root that are older than the given age, and the folders they leave
     * empty: a thumbnail of a temp upload goes with the upload's row.
     *
     * @param maxAge the age past which a cached temp file is deleted
     * @return the number of files deleted
     */
    public int sweepTemp(Duration maxAge) {
        return sweep(pathFor(RepoPaths.TEMP_ROOT), maxAge, p -> false);
    }

    /**
     * Deletes the files below a cache folder that are older than the given age, except those to keep, and the
     * folders the sweep leaves empty. A file it cannot delete is logged and left.
     *
     * @param root the cache folder; nothing happens when it does not exist
     * @param maxAge the age past which a file is deleted
     * @param keep the files that stay whatever their age
     * @return the number of files deleted
     */
    public int sweep(Path root, Duration maxAge, Predicate<Path> keep) {
        if (!Files.isDirectory(root)) {
            return 0;
        }
        Instant cutoff = Instant.now().minus(maxAge);
        int deleted = 0;
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                if (p.equals(root)) {
                    continue;
                }
                try {
                    if (Files.isDirectory(p)) {
                        try (Stream<Path> children = Files.list(p)) {
                            if (children.findAny().isEmpty()) {
                                Files.deleteIfExists(p);
                            }
                        }
                    } else if (!keep.test(p) && Files.getLastModifiedTime(p).toInstant().isBefore(cutoff)) {
                        Files.deleteIfExists(p);
                        deleted++;
                    }
                } catch (IOException e) {
                    log.debug("Could not sweep the cached file {}: {}", p, e.toString());
                }
            }
        } catch (IOException e) {
            log.warn("Could not sweep the cache folder {}: {}", root, e.toString());
        }
        return deleted;
    }
}
