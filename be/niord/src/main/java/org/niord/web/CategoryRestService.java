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
package org.niord.web;

import org.niord.core.NiordApp;

import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import org.niord.core.aton.vo.AtonNodeVo;
import org.niord.core.batch.AbstractBatchableRestService;
import org.niord.core.category.Category;
import org.niord.core.category.CategorySearchParams;
import org.niord.core.category.CategoryService;
import org.niord.core.category.CategoryType;
import org.niord.core.category.vo.SystemCategoryVo;
import org.niord.core.domain.vo.DomainVo;
import org.niord.core.message.MessageSearchParams;
import org.niord.core.user.Roles;
import org.niord.core.user.UserService;
import org.niord.model.DataFilter;
import org.niord.model.IJsonSerializable;
import org.niord.model.message.CategoryDescVo;
import org.slf4j.Logger;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.MappingIterator;
import tools.jackson.databind.json.JsonMapper;

import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import org.springframework.transaction.annotation.Transactional;
import org.niord.core.web.ExportFile;
import org.niord.core.web.NiordWebException;
import org.apache.commons.lang3.StringUtils;

/**
 * REST interface for accessing categories.
 */
@RestController
@RequestMapping("/rest/categories")
@Transactional
@PermitAll
public class CategoryRestService extends AbstractBatchableRestService {

    /** The most AtoNs a categories search accepts; each is run through the AtoN filter of every candidate */
    static final int MAX_SEARCH_ATONS = 100;

    private final NiordApp app;

    static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(CategoryRestService.class);

    private final CategoryService categoryService;

    private final UserService userService;

    CategoryRestService(NiordApp app, CategoryService categoryService, UserService userService) {
        this.app = app;
        this.categoryService = categoryService;
        this.userService = userService;
    }

    /**
     * Searches for categories matching the given name in the given language
     *
     * @param lang  the language
     * @param name  the search name
     * @param domain  if defined, restricts the search to the categories of the given domain
     * @param limit the maximum number of results, at most {@link MessageSearchParams#MAX_PAGE_SIZE}
     * @return the search result
     */
    @GetMapping(value = "/search", produces = "application/json;charset=UTF-8")
    public List<SystemCategoryVo> searchCategories(
            @RequestParam(name = "lang", required = false) String lang,
            @RequestParam(name = "name", required = false) String name,
            @RequestParam(name = "type", required = false) CategoryType type,
            @RequestParam(name = "ancestorId", required = false) Integer ancestorId,
            @RequestParam(name = "domain", defaultValue = "false") String domain,
            @RequestParam(name = "inactive", defaultValue = "false") boolean inactive,
            @RequestParam(name = "limit", defaultValue = "100") int limit) {

        return search(lang, name, type, ancestorId, domain, inactive, limit, null);
    }

    /**
     * Searches for categories matching the given name in the given language.
     *
     * This version of the search function extends the functionality with support
     * for filtering by AtoNs. Every AtoN is run through the AtoN filter of every candidate category, so
     * the search is for editors only and takes at most {@link #MAX_SEARCH_ATONS} AtoNs.
     *
     * @param lang  the language
     * @param name  the search name
     * @param domain  if defined, restricts the search to the categories of the given domain
     * @param limit the maximum number of results, at most {@link MessageSearchParams#MAX_PAGE_SIZE}
     * @return the search result
     */
    @PutMapping(value = "/search",
            consumes = "application/json;charset=UTF-8",
            produces = "application/json;charset=UTF-8")
    @RolesAllowed(Roles.EDITOR)
    public List<SystemCategoryVo> searchCategories(
            @RequestParam(name = "lang", required = false) String lang,
            @RequestParam(name = "name", required = false) String name,
            @RequestParam(name = "type", required = false) CategoryType type,
            @RequestParam(name = "ancestorId", required = false) Integer ancestorId,
            @RequestParam(name = "domain", required = false) String domain,
            @RequestParam(name = "inactive", defaultValue = "false") boolean inactive,
            @RequestParam(name = "limit", defaultValue = "100") int limit,
            @RequestBody List<AtonNodeVo> atons) {

        if (atons != null && atons.size() > MAX_SEARCH_ATONS) {
            throw new NiordWebException("At most " + MAX_SEARCH_ATONS + " AtoNs per search", 400);
        }
        return search(lang, name, type, ancestorId, domain, inactive, limit, atons);
    }

    /** The search behind both handlers; the anonymous GET passes no AtoNs */
    private List<SystemCategoryVo> search(String lang, String name, CategoryType type, Integer ancestorId,
                                          String domain, boolean inactive, int limit, List<AtonNodeVo> atons) {

        DataFilter filter = DataFilter.get().defaultLanguage(app.getDefaultLanguage())
                .fields(DataFilter.PARENT)
                .lang(lang);

        CategorySearchParams params = new CategorySearchParams();
        if (type == CategoryType.TEMPLATE) {
            // A list of templates is read from top to bottom, so it is alphabetical
            params.sortBy(CategorySearchParams.NAME_SORT_ORDER);
        }

        params.language(lang)
                .type(type)
                .name(name)
                .ancestorId(ancestorId)
                .domain(domain)
                .inactive(inactive)
                .atons(atons)
                .maxSize(Math.min(limit, MessageSearchParams.MAX_PAGE_SIZE));

        log.debug("Searching for categories {}", params);

        return categoryService.searchCategories(params).stream()
                .map(c -> c.toVo(SystemCategoryVo.class, filter))
                .collect(Collectors.toList());
    }

    /** Returns the categories with the given IDs, at most {@link MessageSearchParams#MAX_PAGE_SIZE} */
    @GetMapping(value = "/search/{categoryIds}", produces = "application/json;charset=UTF-8")
    public List<SystemCategoryVo> searchCategoryIds(@PathVariable("categoryIds") String categoryIds,
                                      @RequestParam(name = "lang", defaultValue = "en") String lang,
                                      @RequestParam(name = "limit", defaultValue = "1000") int limit) {

        log.debug(String.format("Searching for categories ids=%s, lang=%s, limit=%d", categoryIds, lang, limit));

        List<Integer> ids = Arrays.stream(categoryIds.split(","))
                .map(Integer::valueOf)
                .collect(Collectors.toList());

        DataFilter filter = DataFilter.get().defaultLanguage(app.getDefaultLanguage())
                .lang(lang)
                .fields(DataFilter.PARENT);

        return categoryService.getCategoryDetails(ids).stream()
                .map(c -> c.toVo(SystemCategoryVo.class, filter))
                .limit(Math.min(limit, MessageSearchParams.MAX_PAGE_SIZE))
                .collect(Collectors.toList());
    }

    /**
     * Returns the categories via a list of hierarchical root categories: every one of them, or those of a domain.
     *
     * @param lang  the language
     * @param domain  if defined, the tree offers what the search finds for the domain. A parent the search does not find
     *                stays when a category below it is offered, with {@code offered} false
     * @return the root categories with their children
     */
    @GetMapping(value = "/category-roots", produces = "application/json;charset=UTF-8")
    public List<SystemCategoryVo> getCategoryRoots(
            @RequestParam(name = "lang", required = false) String lang,
            @RequestParam(name = "domain", required = false) String domain) {

        DataFilter filter = DataFilter.get().defaultLanguage(app.getDefaultLanguage())
                .lang(lang)
                .fields(DataFilter.CHILDREN);

        List<SystemCategoryVo> roots = categoryService.getCategoryTree().stream()
                .map(c -> c.toVo(SystemCategoryVo.class, filter))
                .collect(Collectors.toList());
        return StringUtils.isBlank(domain)
                ? roots
                : SystemCategoryVo.offeredTree(roots, categoryService.getOfferedCategoryIds(domain));
    }

    /** Returns all categories via a list of hierarchical root categories */
    @GetMapping(value = "/all", produces = "application/json;charset=UTF-8")
    @RolesAllowed(Roles.USER)
    public List<SystemCategoryVo> getAll() {

        DataFilter filter = DataFilter.get().defaultLanguage(app.getDefaultLanguage())
                .fields(DataFilter.CHILDREN);

        return categoryService.getCategoryTree().stream()
                .map(c -> c.toVo(SystemCategoryVo.class, filter))
                .collect(Collectors.toList());
    }

    /**
     * Returns all categories via a list of hierarchical root categories. Prunes the data for export purposes.
     * <p>
     * The export is opened as a link, which carries no token but a ticket asked for with the role, so the role is
     * checked here and not by an annotation.
     */
    @GetMapping(value = "/export", produces = "application/json;charset=UTF-8")
    @PermitAll // User role enforced programmatically
    @ExportFile("categories.json")
    public List<SystemCategoryVo> exportCategories() {

        // The role of the signed-in user, or of the ticket a link carries
        if (!userService.isCallerInRole(Roles.USER)) {
            throw new NiordWebException(403);
        }

        return getAll().stream()
                .map(this::exportVersion)
                .collect(Collectors.toList());
    }

    /** Removes various data from the category to make it usable for export **/
    private SystemCategoryVo exportVersion(SystemCategoryVo category) {
        category.setId(null);
        if (category.getDomains() != null) {
            category.setDomains(category.getDomains().stream()
                .map(d -> new DomainVo(d.getDomainId(), d.isActive()))
                .collect(Collectors.toList()));
        }
        // Update child categories recursively
        if (category.getChildren() != null) {
            category.getChildren().forEach(this::exportVersion);
        }
        return category;
    }

    /** Returns the category with the given ID */
    @GetMapping(value = "/category/{categoryId}", produces = "application/json;charset=UTF-8")
    @RolesAllowed(Roles.USER)
    public SystemCategoryVo getCategory(
            @PathVariable("categoryId") Integer categoryId,
            @RequestParam(name = "parent", defaultValue = "false") boolean includeParents
    ) throws Exception {
        log.debug("Getting category " + categoryId);
        Category category = categoryService.getCategoryDetails(categoryId);

        // Return the category without child categories; optionally include the parent (CR1),
        // mirroring AreaRestService.getArea. PARENT only (not CHILDREN) to avoid the CAT1 cycle.
        DataFilter filter = DataFilter.get().defaultLanguage(app.getDefaultLanguage());
        if (includeParents) {
            filter = filter.fields(DataFilter.PARENT);
        }

        return category == null ? null : category.toVo(SystemCategoryVo.class, filter);
    }

    /** Creates a new category */
    @PostMapping(value = {"/category", "/category/"},
            consumes = "application/json;charset=UTF-8",
            produces = "application/json;charset=UTF-8")
    @RolesAllowed(Roles.SYSADMIN)
    public SystemCategoryVo createCategory(@RequestBody SystemCategoryVo categoryVo) throws Exception {
        // A create body must not carry an id: Category(categoryVo) copies it, and saveEntity() then MERGES
        // onto that existing row rather than persisting a new one, so the "create" would silently overwrite an
        // unrelated category. The service-level guard used by e.g. SourceService.createSource cannot be applied
        // here, because CategoryService.createCategory is shared with importCategory(), which legitimately
        // receives categories carrying a foreign system's id.
        if (categoryVo.getId() != null) {
            throw new NiordWebException(400);
        }
        // Here, not in CategoryService.createCategory, which the imports share and whose behaviour stays as it is
        if (categoryVo.getDescs() == null
                || categoryVo.getDescs().stream().noneMatch(d -> d != null && StringUtils.isNotBlank(d.getName()))) {
            throw new NiordWebException("A category needs a name in at least one language", 400);
        }
        Category category = new Category(categoryVo);
        log.info("Creating category " + category);
        Integer parentId = (categoryVo.getParent() == null) ? null : categoryVo.getParent().getId();
        return categoryService.createCategory(category, parentId).toVo(SystemCategoryVo.class, DataFilter.get().defaultLanguage(app.getDefaultLanguage()));
    }

    /** Updates an category */
    @PutMapping(value = "/category/{categoryId}",
            consumes = "application/json;charset=UTF-8",
            produces = "application/json;charset=UTF-8")
    @RolesAllowed(Roles.SYSADMIN)
    public SystemCategoryVo updateCategory(@PathVariable("categoryId") Integer categoryId, @RequestBody SystemCategoryVo categoryVo) throws Exception {
        if (!Objects.equals(categoryId, categoryVo.getId())) {
            throw new NiordWebException(400);
        }
        // A body without a sibling order keeps the stored one: the editor sends none, and new Category(vo) would turn
        // the missing value into 0, moving the category first among its siblings. Here, not in
        // CategoryService.updateCategoryData, which the imports share and whose behaviour stays as it is
        if (categoryVo.getSiblingSortOrder() == null) {
            Category stored = categoryService.getCategoryDetails(categoryId);
            if (stored != null) {
                categoryVo.setSiblingSortOrder(stored.getSiblingSortOrder());
            }
        }
        Category category = new Category(categoryVo);
        log.info("Updating category " + category);
        return categoryService.updateCategoryData(category).toVo(SystemCategoryVo.class, DataFilter.get().defaultLanguage(app.getDefaultLanguage()));
    }

    /** Deletes the given category */
    @DeleteMapping("/category/{categoryId}")
    @RolesAllowed(Roles.SYSADMIN)
    public boolean deleteCategory(@PathVariable("categoryId") Integer categoryId) throws Exception {
        log.info("Deleting category " + categoryId);
        return categoryService.deleteCategory(categoryId);
    }

    /** Move an category to a new parent category **/
    @PutMapping(value = "/move-category", consumes = "application/json;charset=UTF-8")
    @RolesAllowed(Roles.SYSADMIN)
    public boolean moveCategory(@RequestBody MoveCategoryVo moveCategoryVo) throws Exception {
        log.info("Moving category " + moveCategoryVo.getCategoryId() + " to " + moveCategoryVo.getParentId());
        return categoryService.moveCategory(moveCategoryVo.getCategoryId(), moveCategoryVo.getParentId());
    }

    /** Changes sort order of an category in the category tree by moving it up or down among siblings */
    @PutMapping(value = "/change-sort-order", consumes = "application/json;charset=UTF-8")
    @RolesAllowed(Roles.SYSADMIN)
    public boolean changeSortOrder(@RequestBody ChangeSortOrderVo changeSortOrderVo) throws Exception {
        log.info("Changing sort-order of category " + changeSortOrderVo.getCategoryId()
                + " moving " + (changeSortOrderVo.isMoveUp() ? "up" : "down"));
        return categoryService.changeSortOrder(changeSortOrderVo.getCategoryId(), changeSortOrderVo.isMoveUp());
    }

    /** Re-computes the sort order of the category tree */
    @PutMapping("/recompute-tree-sort-order")
    @RolesAllowed(Roles.SYSADMIN)
    public boolean recomputeTreeSortOrder() {
        categoryService.recomputeTreeSortOrder();
        return true;
    }

    /**
     * Imports an uploaded Categories json file
     *
     * @param request the multi-part form data request
     * @return a status
     */
    @PostMapping(value = "/upload-categories", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = "text/plain")
    @RolesAllowed(Roles.SYSADMIN)
    public String importCategories(MultipartHttpServletRequest request) throws Exception {
        return executeBatchJobFromUploadedFile(request, "category-import");
    }

    /**
     * {@inheritDoc}
     *
     * @throws NiordWebException 400 when the file holds a template with sub-categories, or would make a stored
     *                           category that has sub-categories a template
     */
    @Override
    protected void checkBatchJob(String batchJobName, String fileName, InputStream inputStream,
                                 Map<String, Object> params) {
        // One root at a time
        try (MappingIterator<SystemCategoryVo> roots = JsonMapper.builderWithJackson2Defaults().build()
                .readerFor(SystemCategoryVo.class).readValues(inputStream)) {
            while (roots.hasNextValue()) {
                refuseTemplateWithSubCategories(fileName, roots.nextValue(), null);
            }
        } catch (DatabindException e) {
            // A value of the wrong kind is the job's to report
            log.debug("The file {} holds a value the category import cannot read", fileName, e);
        }
    }

    /** Refuses a file when the entry or one below it is a template with sub-categories, in the file or once imported */
    private void refuseTemplateWithSubCategories(String fileName, SystemCategoryVo entry, SystemCategoryVo parent) {
        if (entry == null) {
            return;
        }
        List<SystemCategoryVo> children = entry.getChildren() == null ? List.of() : entry.getChildren();
        entry.setParent(parent);
        if (entry.getType() == CategoryType.TEMPLATE) {
            if (!children.isEmpty()) {
                throw new NiordWebException("The file " + fileName + " holds the template " + nameOf(entry)
                        + " with sub-categories, and a template cannot have any, so nothing is imported", 400);
            }
            if (categoryService.importMakesParentTemplate(new Category(entry, DataFilter.get().fields("parent")))) {
                throw new NiordWebException("The file " + fileName + " makes the category " + nameOf(entry)
                        + " a template. That category has sub-categories in this Niord, and a template cannot have any, so"
                        + " nothing is imported", 400);
            }
        }
        children.forEach(child -> refuseTemplateWithSubCategories(fileName, child, entry));
    }

    /** The English name of a file's category in quotes, else its first */
    private static String nameOf(SystemCategoryVo entry) {
        List<CategoryDescVo> descs = entry.getDescs() == null ? List.of() : entry.getDescs();
        return "'" + descs.stream().filter(d -> "en".equals(d.getLang())).findFirst()
                .or(() -> descs.stream().findFirst())
                .map(CategoryDescVo::getName)
                .orElse("no name") + "'";
    }

    /**
     * ******************
     * Helper classes
     * *******************
     */

    /** Encapsulates the parameters used for moving an category to a new parent category */
    @SuppressWarnings("unused")
    public static class MoveCategoryVo implements IJsonSerializable {
        Integer categoryId, parentId;

        public Integer getCategoryId() {
            return categoryId;
        }

        public void setCategoryId(Integer categoryId) {
            this.categoryId = categoryId;
        }

        public Integer getParentId() {
            return parentId;
        }

        public void setParentId(Integer parentId) {
            this.parentId = parentId;
        }
    }

    /** Encapsulates the parameters used for moving a category up or down among sibling categories */
    @SuppressWarnings("unused")
    public static class ChangeSortOrderVo implements IJsonSerializable {
        Integer categoryId;
        boolean moveUp;

        public Integer getCategoryId() {
            return categoryId;
        }

        public void setCategoryId(Integer categoryId) {
            this.categoryId = categoryId;
        }

        public boolean isMoveUp() {
            return moveUp;
        }

        public void setMoveUp(boolean moveUp) {
            this.moveUp = moveUp;
        }
    }
}
