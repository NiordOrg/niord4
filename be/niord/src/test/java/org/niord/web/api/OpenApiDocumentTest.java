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
package org.niord.web.api;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.niord.core.publication.series.vo.PublicPublicationVo;
import org.niord.model.geojson.CrsVo;
import org.niord.model.geojson.FeatureCollectionVo;
import org.niord.model.geojson.FeatureVo;
import org.niord.model.geojson.GeoJsonVo;
import org.niord.model.geojson.GeometryCollectionVo;
import org.niord.model.geojson.GeometryVo;
import org.niord.model.geojson.LineStringVo;
import org.niord.model.geojson.MultiLineStringVo;
import org.niord.model.geojson.MultiPointVo;
import org.niord.model.geojson.MultiPolygonVo;
import org.niord.model.geojson.PointVo;
import org.niord.model.geojson.PolygonVo;
import org.niord.model.message.AreaDescVo;
import org.niord.model.message.AreaVo;
import org.niord.model.message.AttachmentDescVo;
import org.niord.model.message.AttachmentVo;
import org.niord.model.message.CategoryDescVo;
import org.niord.model.message.CategoryVo;
import org.niord.model.message.ChartVo;
import org.niord.model.message.DateIntervalVo;
import org.niord.model.message.MainType;
import org.niord.model.message.MessageDescVo;
import org.niord.model.message.MessagePartDescVo;
import org.niord.model.message.MessagePartType;
import org.niord.model.message.MessagePartVo;
import org.niord.model.message.MessageSeriesVo;
import org.niord.model.message.MessageVo;
import org.niord.model.message.ReferenceDescVo;
import org.niord.model.message.ReferenceType;
import org.niord.model.message.ReferenceVo;
import org.niord.model.message.Status;
import org.niord.model.message.Type;
import org.niord.model.publication.PublicationCategoryDescVo;
import org.niord.model.publication.PublicationCategoryVo;
import org.niord.model.publication.PublicationDescVo;
import org.niord.model.publication.PublicationType;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.ResolvableType;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.MergedAnnotation;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ValueConstants;
import tools.jackson.databind.BeanProperty;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsonFormatVisitors.JsonFormatVisitorWrapper;
import tools.jackson.databind.jsonFormatVisitors.JsonObjectFormatVisitor;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Holds the checked-in OpenAPI document of the public API, {@code public-api/openapi.json}, to the code it
 * describes. Nothing generates the document, so this test is what keeps it true: it fails when a handler of
 * {@link ApiRestService}, one of its parameters, or a field of a model class the public API answers with changes
 * without the document, and when the document names something the code does not have.
 *
 * <p>What it compares:
 * <ul>
 *   <li>the paths and methods of the document with the handlers of {@link ApiRestService};</li>
 *   <li>each operation's parameters (name, place, whether required, default, type, allowed values) with the
 *       handler's {@code @RequestParam} and {@code @PathVariable} declarations;</li>
 *   <li>each model schema's properties with what Jackson writes for its class, through the mapper the public
 *       API itself uses ({@link ApiRestService#objectMapperForDateFormat}): their names, and for each its shape,
 *       which is the type and format of a plain value, the schema of a model class or an enum, and how deeply
 *       lists and arrays are nested around it; and each enum schema's values with the Java enum's constants;</li>
 *   <li>the document with the structure of OpenAPI 3.0.3, as far as that can go wrong here: the top-level keys,
 *       every {@code $ref}, the path parameters, the tags and the operation ids.</li>
 * </ul>
 *
 * <p>What it cannot see: the descriptions, the statuses and bodies of the error answers, and the allowed file
 * names of {@code /xsd/{schemaFile}}, which are an {@code if} in the handler. It cannot see the body of a 200
 * answer either, which class it is and whether it is a list, since every handler returns text or
 * {@code ResponseEntity<?>}; nor which of a class's properties the public API fills (the notes saying that a
 * property is never sent are written by hand); nor whether a property listed as required always has a value; nor
 * what the values of a map are. {@code ApiRestServiceITTest} pins those answers; a change to them is carried
 * into the document by hand.
 */
public class OpenApiDocumentTest {

    private static final String DOCUMENT = ApiDocumentationRestService.FOLDER + "openapi.json";

    private static final String FIX = " Change be/niord/src/main/resources/public-api/openapi.json together with the"
            + " code (and the public API guide, guides/public-api/02-PublicAPI.adoc, when a client can see the"
            + " difference).";

    /** The model classes the public API answers with, by the name of their schema in the document */
    private static final Map<String, Class<?>> MODEL_CLASSES = new TreeMap<>(Map.ofEntries(
            Map.entry("Message", MessageVo.class),
            Map.entry("MessageDesc", MessageDescVo.class),
            Map.entry("MessagePart", MessagePartVo.class),
            Map.entry("MessagePartDesc", MessagePartDescVo.class),
            Map.entry("DateInterval", DateIntervalVo.class),
            Map.entry("MessageSeries", MessageSeriesVo.class),
            Map.entry("Area", AreaVo.class),
            Map.entry("AreaDesc", AreaDescVo.class),
            Map.entry("Category", CategoryVo.class),
            Map.entry("CategoryDesc", CategoryDescVo.class),
            Map.entry("Chart", ChartVo.class),
            Map.entry("Reference", ReferenceVo.class),
            Map.entry("ReferenceDesc", ReferenceDescVo.class),
            Map.entry("Attachment", AttachmentVo.class),
            Map.entry("AttachmentDesc", AttachmentDescVo.class),
            Map.entry("Crs", CrsVo.class),
            Map.entry("FeatureCollection", FeatureCollectionVo.class),
            Map.entry("Feature", FeatureVo.class),
            Map.entry("Point", PointVo.class),
            Map.entry("MultiPoint", MultiPointVo.class),
            Map.entry("LineString", LineStringVo.class),
            Map.entry("MultiLineString", MultiLineStringVo.class),
            Map.entry("Polygon", PolygonVo.class),
            Map.entry("MultiPolygon", MultiPolygonVo.class),
            Map.entry("GeometryCollection", GeometryCollectionVo.class),
            Map.entry("Publication", PublicPublicationVo.class),
            Map.entry("PublicationDesc", PublicationDescVo.class),
            Map.entry("PublicationCategory", PublicationCategoryVo.class),
            Map.entry("PublicationCategoryDesc", PublicationCategoryDescVo.class)));

    /** The enums of those classes, by the name of their schema in the document */
    private static final Map<String, Class<? extends Enum<?>>> MODEL_ENUMS = new TreeMap<>(Map.of(
            "MainType", MainType.class,
            "Type", Type.class,
            "Status", Status.class,
            "MessagePartType", MessagePartType.class,
            "ReferenceType", ReferenceType.class,
            "AttachmentDisplayType", AttachmentVo.AttachmentDisplayType.class,
            "PublicationType", PublicationType.class));

    /** The schema of the abstract {@link GeometryVo}: a choice between the schemas of its subclasses */
    private static final String GEOMETRY = "Geometry";

    /** The schemas of the error answers, which no class of the model stands behind */
    private static final Set<String> ERROR_SCHEMAS = Set.of("ProblemDetail", "PublicationError", "NotFoundText");

    private static final Set<String> HTTP_METHODS =
            Set.of("get", "put", "post", "delete", "options", "head", "patch", "trace");

    private static final ObjectMapper JSON = JsonMapper.builderWithJackson2Defaults().build();

    private static JsonNode document;

    @BeforeAll
    static void readTheDocument() throws Exception {
        try (InputStream in = OpenApiDocumentTest.class.getResourceAsStream(DOCUMENT)) {
            assertNotNull(in, DOCUMENT + " must be on the class path");
            document = JSON.readTree(in);
        }
    }

    // --- (a) paths and methods -------------------------------------------------------------------------------- //

    @Test
    public void theDocumentHasExactlyTheHandlersOfThePublicApi() {
        Map<String, Method> handlers = handlers();
        // A scan that finds nothing passes over nothing
        assertTrue(handlers.size() >= 7, "sanity: the handlers of ApiRestService must be found, found " + handlers.keySet());

        assertEquals(new TreeSet<>(handlers.keySet()), new TreeSet<>(operations().keySet()),
                "The paths and methods of the document must be those of ApiRestService: add the operation of a new"
                        + " handler to the document, and take out the operation of one that is gone." + FIX);

        RequestMapping prefix = AnnotatedElementUtils.findMergedAnnotation(ApiRestService.class, RequestMapping.class);
        assertNotNull(prefix);
        assertEquals(List.of(prefix.path()[0]), document.path("servers").valueStream().map(s -> s.path("url").asString()).toList(),
                "The document's one server URL must be the path ApiRestService is mapped under, without a host, so"
                        + " that a call goes to the host the document came from." + FIX);

        handlers.forEach((key, method) -> assertEquals(method.getName(), operations().get(key).path("operationId").asString(),
                "The operationId of " + key + " must be the name of its handler method." + FIX));
    }

    // --- (b) parameters ----------------------------------------------------------------------------------------- //

    @Test
    public void theParametersOfEachOperationAreThoseOfItsHandler() {
        int compared = 0;
        for (Map.Entry<String, Method> handler : handlers().entrySet()) {
            String key = handler.getKey();
            List<Param> declared = declaredParameters(handler.getValue());
            JsonNode operation = operations().get(key);
            assertNotNull(operation, key + " is a handler of ApiRestService and is missing from the document." + FIX);
            List<Param> documented = documentedParameters(operation);
            assertEquals(describe(declared), describe(documented),
                    "The parameters of " + key + " in the document must be those the handler declares, in the same"
                            + " order: name, place (query or path), whether required (a parameter with a default"
                            + " value is not), the default value, the type, whether it can be repeated, and for an"
                            + " enum its values." + FIX);
            compared += declared.size();
        }
        assertTrue(compared >= 20, "sanity: the handlers' parameters must be found, found " + compared);
    }

    /** One parameter, as the code declares it or as the document describes it */
    private record Param(String name, String in, boolean required, String defaultValue, String type, boolean repeatable,
                         List<String> values) {
    }

    private static String describe(List<Param> params) {
        StringBuilder text = new StringBuilder();
        params.forEach(p -> text.append(p).append('\n'));
        return text.toString();
    }

    private static List<Param> declaredParameters(Method method) {
        List<Param> params = new ArrayList<>();
        for (Parameter parameter : method.getParameters()) {
            MergedAnnotations annotations = MergedAnnotations.from(parameter);
            MergedAnnotation<RequestParam> query = annotations.get(RequestParam.class);
            MergedAnnotation<PathVariable> path = annotations.get(PathVariable.class);
            assertTrue(query.isPresent() || path.isPresent(), "A parameter of " + method.getName() + " is neither a"
                    + " @RequestParam nor a @PathVariable; teach this test how the document describes it");

            ResolvableType type = ResolvableType.forMethodParameter(method, params.size());
            boolean repeatable = Collection.class.isAssignableFrom(type.toClass());
            Class<?> element = repeatable ? type.asCollection().getGeneric(0).toClass() : type.toClass();
            List<String> values = element.isEnum()
                    ? Arrays.stream(element.getEnumConstants()).map(c -> ((Enum<?>) c).name()).toList()
                    : null;

            if (path.isPresent()) {
                params.add(new Param(path.getString("name"), "path", true, null, openApiType(element), repeatable, values));
            } else {
                String defaultValue = query.getString("defaultValue");
                boolean hasDefault = !ValueConstants.DEFAULT_NONE.equals(defaultValue);
                params.add(new Param(query.getString("name"), "query", query.getBoolean("required") && !hasDefault,
                        hasDefault ? defaultValue : null, openApiType(element), repeatable, values));
            }
        }
        return params;
    }

    private static String openApiType(Class<?> type) {
        if (type == String.class || type.isEnum()) {
            return "string";
        } else if (type == boolean.class || type == Boolean.class) {
            return "boolean";
        } else if (type == long.class || type == Long.class) {
            return "integer/int64";
        } else if (type == int.class || type == Integer.class) {
            return "integer/int32";
        }
        throw new AssertionError("A parameter of the public API has the type " + type.getName()
                + "; teach this test how the document describes it");
    }

    private static List<Param> documentedParameters(JsonNode operation) {
        List<Param> params = new ArrayList<>();
        for (JsonNode listed : operation.path("parameters")) {
            JsonNode parameter = resolve(listed);
            JsonNode schema = resolve(parameter.path("schema"));
            boolean repeatable = "array".equals(schema.path("type").asString());
            JsonNode element = repeatable ? resolve(schema.path("items")) : schema;
            String type = element.path("type").asString()
                    + (element.has("format") ? "/" + element.path("format").asString() : "");
            String name = parameter.path("name").asString();
            List<String> values = element.has("enum")
                    ? element.path("enum").valueStream().map(JsonNode::asString).toList()
                    : null;
            // The allowed names of a path variable that is a plain String in the code are the handler's own check
            if (values != null && "path".equals(parameter.path("in").asString())) {
                values = null;
            }
            if (repeatable) {
                assertEquals("form/true", parameter.path("style").asString() + "/" + parameter.path("explode").asBoolean(),
                        "The repeatable parameter " + name + " is given once for each value: style form, explode true");
            }
            params.add(new Param(name, parameter.path("in").asString(), parameter.path("required").asBoolean(false),
                    schema.has("default") ? schema.path("default").asString() : null, type, repeatable, values));
        }
        return params;
    }

    // --- (c) the model ------------------------------------------------------------------------------------------ //

    @Test
    public void everySchemaIsAModelClassAnEnumOrAnErrorBody() {
        Set<String> known = new TreeSet<>(MODEL_CLASSES.keySet());
        known.addAll(MODEL_ENUMS.keySet());
        known.addAll(ERROR_SCHEMAS);
        known.add(GEOMETRY);
        assertEquals(known, new TreeSet<>(schemas().propertyNames()),
                "Every schema of the document is listed in this test with the class or enum behind it (MODEL_CLASSES,"
                        + " MODEL_ENUMS) or as an error body (ERROR_SCHEMAS), and every one listed is in the document.");

        MODEL_CLASSES.forEach((name, type) -> {
            Schema annotation = type.getDeclaredAnnotation(Schema.class);
            if (annotation != null) {
                assertEquals(annotation.name(), name, "The schema of " + type.getName() + " carries the name of its @Schema");
            }
        });
    }

    @Test
    public void everyModelSchemaHasThePropertiesJacksonWrites() {
        int compared = 0;
        for (Map.Entry<String, Class<?>> model : MODEL_CLASSES.entrySet()) {
            String name = model.getKey();
            Class<?> type = model.getValue();
            JsonNode schema = schemas().path(name);

            Map<String, JavaType> written = jacksonProperties(type);
            Set<String> expected = new TreeSet<>(written.keySet());
            JsonTypeInfo typeInfo = AnnotatedElementUtils.findMergedAnnotation(type, JsonTypeInfo.class);
            if (typeInfo != null) {
                // Not a bean property: Jackson writes the name of the subtype under it
                expected.add(typeInfo.property());
                assertEquals(List.of(subtypeNames().get(type)),
                        schema.path("properties").path(typeInfo.property()).path("enum").valueStream().map(JsonNode::asString).toList(),
                        "The '" + typeInfo.property() + "' of the schema " + name + " has one value, the name"
                                + " @JsonSubTypes gives " + type.getSimpleName() + "." + FIX);
            }

            assertEquals(expected, new TreeSet<>(schema.path("properties").propertyNames()),
                    "The properties of the schema " + name + " must be the ones Jackson writes for "
                            + type.getName() + ": a field added to the class is added to the schema, with a"
                            + " description, and one removed is taken out. A field the public API never fills stays,"
                            + " with a note saying so." + FIX);

            for (JsonNode required : schema.path("required")) {
                assertTrue(expected.contains(required.asString()),
                        "The schema " + name + " requires '" + required.asString() + "', which is not a property of it");
            }

            written.forEach((property, javaType) -> assertEquals(
                    expectedShape(javaType, name + "." + property),
                    documentedShape(schema.path("properties").path(property)),
                    "The shape of " + name + "." + property + " in the document must be that of the Java property ("
                            + javaType.toCanonical() + "): [..] is a list or an array of what is inside, ->Name a"
                            + " reference to the schema Name, anything else the type and format. A date is a"
                            + " date-time string, the form of dateFormat=ISO_8601, with a description saying that"
                            + " the default is a number of milliseconds." + FIX));
            compared += written.size();
        }
        assertTrue(compared >= 120, "sanity: the properties of the model classes must be found, found " + compared);
    }

    /**
     * The shape the document must give a property of this Java type: {@code [..]} around the element of a list
     * or an array, {@code ->Name} for a class or enum of the model, otherwise the OpenAPI type and format.
     */
    private static String expectedShape(JavaType type, String where) {
        Class<?> raw = type.getRawClass();
        if (type.isMapLikeType()) {
            return "object";
        } else if (type.isArrayType() || type.isCollectionLikeType()) {
            return "[" + expectedShape(type.getContentType(), where) + "]";
        } else if (Date.class.isAssignableFrom(raw)) {
            return "string/date-time";
        } else if (raw == GeometryVo.class) {
            return "->" + GEOMETRY;
        } else if (raw.getName().startsWith("org.niord.")) {
            return "->" + schemaNameOf(raw, where);
        } else if (raw == String.class || raw == Object.class) {
            // The only Object of the model is the id of a GeoJSON feature or feature collection, which Niord fills with text
            return "string";
        } else if (raw == boolean.class || raw == Boolean.class) {
            return "boolean";
        } else if (raw == int.class || raw == Integer.class) {
            return "integer/int32";
        } else if (raw == long.class || raw == Long.class) {
            return "integer/int64";
        } else if (raw == double.class || raw == Double.class) {
            return "number/double";
        } else if (raw == float.class || raw == Float.class) {
            return "number/float";
        }
        throw new AssertionError(where + " has the type " + type.toCanonical()
                + "; teach this test how the document describes it");
    }

    /** The shape the document gives a property, written as {@link #expectedShape} writes it */
    private static String documentedShape(JsonNode documented) {
        if (documented.has("$ref")) {
            return "->" + documented.path("$ref").asString().substring("#/components/schemas/".length());
        } else if ("array".equals(documented.path("type").asString())) {
            return "[" + documentedShape(documented.path("items")) + "]";
        }
        return documented.path("type").asString("(no type)")
                + (documented.has("format") ? "/" + documented.path("format").asString() : "");
    }

    @Test
    public void everyEnumSchemaHasTheConstantsOfItsEnum() {
        MODEL_ENUMS.forEach((name, type) -> assertEquals(
                Arrays.stream(type.getEnumConstants()).map(Enum::name).toList(),
                schemas().path(name).path("enum").valueStream().map(JsonNode::asString).toList(),
                "The values of the schema " + name + " must be the constants of " + type.getName()
                        + ", in their order." + FIX));
    }

    @Test
    public void theGeometrySchemaIsAChoiceBetweenTheGeometrySubtypes() {
        Map<String, String> expected = new LinkedHashMap<>();
        subtypeNames().forEach((type, name) -> {
            if (GeometryVo.class.isAssignableFrom(type)) {
                expected.put(name, "#/components/schemas/" + schemaNameOf(type, GEOMETRY));
            }
        });
        assertEquals(7, expected.size(), "sanity: the geometry subtypes of GeoJsonVo must be found, found " + expected);

        JsonNode geometry = schemas().path(GEOMETRY);
        assertEquals(new ArrayList<>(expected.values()),
                geometry.path("oneOf").valueStream().map(s -> s.path("$ref").asString()).toList(),
                "The schema Geometry is one of the subclasses of GeometryVo that @JsonSubTypes names." + FIX);
        Map<String, String> mapping = new LinkedHashMap<>();
        geometry.path("discriminator").path("mapping").properties().forEach(e -> mapping.put(e.getKey(), e.getValue().asString()));
        assertEquals(expected, mapping, "The discriminator of Geometry maps each @JsonSubTypes name to its schema." + FIX);
        assertEquals(AnnotatedElementUtils.findMergedAnnotation(GeoJsonVo.class, JsonTypeInfo.class).property(),
                geometry.path("discriminator").path("propertyName").asString());
    }

    /** The properties Jackson writes for the class, with their types, through the public API's own mapper */
    private static Map<String, JavaType> jacksonProperties(Class<?> type) {
        Map<String, JavaType> found = new LinkedHashMap<>();
        ObjectMapper mapper = ApiRestService.objectMapperForDateFormat(ApiRestService.JsonDateFormat.ISO_8601);
        mapper.acceptJsonFormatVisitor(type, new JsonFormatVisitorWrapper.Base() {
            @Override
            public JsonObjectFormatVisitor expectObjectFormat(JavaType javaType) {
                return new JsonObjectFormatVisitor.Base(getContext()) {
                    @Override
                    public void property(BeanProperty property) {
                        found.put(property.getName(), property.getType());
                    }

                    @Override
                    public void optionalProperty(BeanProperty property) {
                        found.put(property.getName(), property.getType());
                    }
                };
            }
        });
        assertFalse(found.isEmpty(), "sanity: Jackson must find the properties of " + type.getName());
        return found;
    }

    private static String schemaNameOf(Class<?> type, String where) {
        for (Map.Entry<String, Class<?>> model : MODEL_CLASSES.entrySet()) {
            if (model.getValue() == type) {
                return model.getKey();
            }
        }
        for (Map.Entry<String, Class<? extends Enum<?>>> model : MODEL_ENUMS.entrySet()) {
            if (model.getValue() == type) {
                return model.getKey();
            }
        }
        throw new AssertionError(where + " holds a " + type.getName() + ", which has no schema in the document: add one"
                + " under components.schemas, and the class to MODEL_CLASSES or MODEL_ENUMS of this test." + FIX);
    }

    /** The names {@code @JsonSubTypes} of {@link GeoJsonVo} gives its subclasses, in its order */
    private static Map<Class<?>, String> subtypeNames() {
        Map<Class<?>, String> names = new LinkedHashMap<>();
        for (JsonSubTypes.Type subtype : GeoJsonVo.class.getAnnotation(JsonSubTypes.class).value()) {
            names.put(subtype.value(), subtype.name());
        }
        return names;
    }

    // --- (d) the structure -------------------------------------------------------------------------------------- //

    @Test
    public void theDocumentIsAnOpenApi303Document() {
        assertEquals("3.0.3", document.path("openapi").asString());
        assertEquals(Set.of("openapi", "info", "servers", "tags", "paths", "components"),
                new LinkedHashSet<>(document.propertyNames()), "the top-level keys of the document");
        assertTrue(document.path("info").path("title").isString() && document.path("info").path("version").isString(),
                "info must give a title and a version");
        assertEquals(Set.of("parameters", "responses", "schemas"), new LinkedHashSet<>(document.path("components").propertyNames()),
                "the kinds of components the document holds");
    }

    /** The terms of use: their section of the public API guide, at the address the guides are published at */
    private static final String TERMS_OF_USE = "https://docs.niord.org/public-api/api.html#terms-of-use";

    /** The source of the chapter of the public API guide that holds the terms of use */
    private static final Path GUIDE_CHAPTER = Path.of("../../guides/public-api/02-PublicAPI.adoc");

    /**
     * The document does not repeat the terms of use, which name the authority that runs a system: it links their
     * section of the public API guide, in the field Swagger UI shows as a link and in the description. The section
     * must be there under the id the link names.
     */
    @Test
    public void theDocumentLinksTheTermsOfUseOfThePublicApiGuide() throws IOException {
        JsonNode info = document.path("info");
        assertEquals(TERMS_OF_USE, info.path("termsOfService").asString(),
                "info.termsOfService must link the terms of use of the public API guide." + FIX);
        assertTrue(info.path("description").asString().contains("(" + TERMS_OF_USE + ")"),
                "the description must link the terms of use too: a reader of the page meets it first." + FIX);
        List<String> chapter = Files.readAllLines(GUIDE_CHAPTER);
        int id = chapter.indexOf("[#terms-of-use]");
        assertTrue(id >= 0 && "=== Terms of use".equals(chapter.get(id + 1)),
                "the public API guide must keep its section Terms of use under the id terms-of-use, which the"
                        + " document links (" + GUIDE_CHAPTER + ")");
    }

    @Test
    public void everyReferenceResolvesAndEveryComponentIsUsed() {
        List<String> refs = new ArrayList<>();
        collectRefs(document, "", refs);
        assertTrue(refs.size() > 50, "sanity: the references of the document must be found, found " + refs.size());

        Set<String> components = new TreeSet<>();
        document.path("components").properties().forEach(kind -> kind.getValue().propertyNames()
                .forEach(name -> components.add("#/components/" + kind.getKey() + "/" + name)));
        assertEquals(components, new TreeSet<>(refs),
                "Every component of the document is referred to from somewhere, and every reference names one.");
    }

    /** Collects every {@code $ref} and discriminator mapping below the node, checking each as it goes */
    private static void collectRefs(JsonNode node, String at, List<String> refs) {
        if (node.isObject()) {
            if (node.has("$ref")) {
                assertEquals(1, node.size(), "In OpenAPI 3.0.3 a $ref stands alone; its neighbours are ignored: " + at);
                refs.add(checkedRef(node.path("$ref"), at));
                return;
            }
            if (at.endsWith("/discriminator")) {
                node.path("mapping").values().forEach(target -> refs.add(checkedRef(target, at)));
                return;
            }
            // An example is data, not a part of the description
            node.properties().stream()
                    .filter(field -> !field.getKey().equals("example"))
                    .forEach(field -> collectRefs(field.getValue(), at + "/" + field.getKey(), refs));
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                collectRefs(node.path(i), at + "/" + i, refs);
            }
        }
    }

    private static String checkedRef(JsonNode ref, String at) {
        String target = ref.asString();
        assertTrue(target.startsWith("#/components/"), "A reference stays inside the document: " + target + " at " + at);
        assertFalse(document.at(target.substring(1)).isMissingNode(), "Nothing is at " + target + ", referred to at " + at);
        return target;
    }

    @Test
    public void everyOperationIsCompleteInItself() {
        Set<String> tags = new TreeSet<>();
        document.path("tags").forEach(tag -> tags.add(tag.path("name").asString()));
        Set<String> operationIds = new TreeSet<>();
        Set<String> usedTags = new TreeSet<>();

        operations().forEach((key, operation) -> {
            assertTrue(operationIds.add(operation.path("operationId").asString()), "operationId used twice: " + key);
            operation.path("tags").forEach(tag -> usedTags.add(tag.asString()));

            assertTrue(operation.path("responses").has("200"), key + " must describe its 200 answer");
            operation.path("responses").properties().forEach(response -> {
                assertTrue(response.getKey().matches("[1-5]\\d\\d"), key + ": a response is listed by its status");
                assertTrue(resolve(response.getValue()).path("description").isString(),
                        key + " " + response.getKey() + " must have a description");
            });

            Set<String> inPath = new TreeSet<>();
            Matcher variable = Pattern.compile("\\{([^}]+)}").matcher(key);
            while (variable.find()) {
                inPath.add(variable.group(1));
            }
            Set<String> pathParameters = new TreeSet<>();
            for (JsonNode listed : operation.path("parameters")) {
                JsonNode parameter = resolve(listed);
                if ("path".equals(parameter.path("in").asString())) {
                    pathParameters.add(parameter.path("name").asString());
                    assertTrue(parameter.path("required").asBoolean(false), key + ": a path parameter is required");
                }
                assertTrue(parameter.path("description").isString(), key + ": every parameter has a description");
            }
            assertEquals(inPath, pathParameters, key + ": the path parameters are the variables of the path");
        });

        assertEquals(tags, usedTags, "Every tag an operation carries is declared under tags, and every tag declared is used.");
    }

    // --- reading the code and the document ---------------------------------------------------------------------- //

    /** The handlers of {@link ApiRestService}, by "method path" as the document writes them, e.g. "get /messages" */
    private static Map<String, Method> handlers() {
        Map<String, Method> handlers = new TreeMap<>();
        MethodIntrospector.selectMethods(ApiRestService.class, (MethodIntrospector.MetadataLookup<RequestMapping>) method ->
                        AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class))
                .forEach((method, mapping) -> {
                    for (String path : mapping.path()) {
                        for (RequestMethod verb : mapping.method()) {
                            handlers.put(verb.name().toLowerCase() + " " + path, method);
                        }
                    }
                });
        return handlers;
    }

    /** The operations of the document, by "method path" */
    private static Map<String, JsonNode> operations() {
        Map<String, JsonNode> operations = new TreeMap<>();
        document.path("paths").properties().forEach(path -> path.getValue().properties().forEach(member -> {
            assertTrue(HTTP_METHODS.contains(member.getKey()),
                    "A path of the document holds operations only (" + path.getKey() + " has '" + member.getKey() + "')");
            operations.put(member.getKey() + " " + path.getKey(), member.getValue());
        }));
        return operations;
    }

    private static JsonNode schemas() {
        return document.path("components").path("schemas");
    }

    /** Follows a {@code $ref} to what it names; any other node is returned as it is */
    private static JsonNode resolve(JsonNode node) {
        return node.has("$ref") ? document.at(node.path("$ref").asString().substring(1)) : node;
    }
}
