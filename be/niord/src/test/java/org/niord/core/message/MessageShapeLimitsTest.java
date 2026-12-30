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
package org.niord.core.message;

import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LinearRing;
import org.locationtech.jts.geom.Polygon;
import org.niord.core.geojson.Feature;
import org.niord.core.geojson.FeatureCollection;
import org.niord.model.geojson.FeatureCollectionVo;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@link MessageShapeLimits}: the geometry of a message from outside has at most so many positions and holes, is
 * nested at most so deep and has no property named like the shape; what the stored message already has is left alone.
 */
class MessageShapeLimitsTest {

    private static final GeometryFactory JTS = new GeometryFactory();

    private static final String TOO_MANY_POSITIONS =
            "The geometry of a message cannot have more than 10000 positions; this one has ";
    private static final String TOO_MANY_HOLES =
            "The geometry of a message cannot have more than 200 holes; this one has ";
    private static final String TOO_MANY_COLLECTIONS =
            "The geometry of a message cannot have more than 5 geometry collections inside each other";
    private static final String SHAPE_PROPERTY =
            "A feature of a message cannot have a property named \"geometry\"";
    private static final String PROPERTY_TOO_DEEP =
            "A property of a feature of a message cannot have more than 10 objects or lists inside each other";

    // ------------------------------------------------------------------------------------------- //
    // Each limit
    // ------------------------------------------------------------------------------------------- //

    @Test
    void positionsPassAtTheLimitAndAreRefusedAboveIt() {
        assertNull(MessageShapeLimits.refusal(message(feature("a", line(10_000))), null));
        assertEquals(TOO_MANY_POSITIONS + 10_001,
                MessageShapeLimits.refusal(message(feature("a", line(10_001))), null));
    }

    @Test
    void holesPassAtTheLimitAndAreRefusedAboveIt() {
        assertNull(MessageShapeLimits.refusal(message(feature("a", area(200))), null));
        assertEquals(TOO_MANY_HOLES + 201, MessageShapeLimits.refusal(message(feature("a", area(201))), null));
    }

    @Test
    void holesAreCountedInMultiPolygonsAndCollections() {
        Geometry multi = JTS.createMultiPolygon(new Polygon[] { area(100), area(60) });
        Geometry collection = JTS.createGeometryCollection(new Geometry[] { multi, area(41) });

        assertEquals(TOO_MANY_HOLES + 201, MessageShapeLimits.refusal(message(feature("a", collection)), null));
    }

    @Test
    void nestedCollectionsPassAtTheLimitAndAreRefusedAboveIt() {
        assertNull(MessageShapeLimits.refusal(message(feature("a", collections(5))), null));
        assertEquals(TOO_MANY_COLLECTIONS, MessageShapeLimits.refusal(message(feature("a", collections(6))), null));
    }

    @Test
    void theMultiTypesAreNotCountedAsCollections() {
        Geometry geometry = JTS.createMultiPolygon(new Polygon[] { area(0) });
        for (int i = 0; i < 5; i++) {
            geometry = JTS.createGeometryCollection(new Geometry[] { geometry });
        }
        assertNull(MessageShapeLimits.refusal(message(feature("a", geometry)), null));
    }

    @Test
    void aNestedPropertyPassesAtTheLimitAndIsRefusedAboveIt() {
        for (boolean lists : new boolean[] { true, false }) {
            assertNull(MessageShapeLimits.refusal(message(feature("a", line(2), "x", nested(10, lists))), null));
            assertEquals(PROPERTY_TOO_DEEP,
                    MessageShapeLimits.refusal(message(feature("a", line(2), "x", nested(11, lists))), null));
        }
    }

    @Test
    void aPropertyNamedLikeTheShapeIsRefusedAtTheTopLevelOnly() {
        assertEquals(SHAPE_PROPERTY, MessageShapeLimits.refusal(message(feature("a", line(2), "geometry", "x")), null));
        assertNull(MessageShapeLimits.refusal(
                message(feature("a", line(2), "source", Map.of("geometry", "x"))), null));
        assertNull(MessageShapeLimits.refusal(message(feature("a", line(2), "Geometry", "x")), null));
    }

    @Test
    void positionsAndHolesAddUpOverThePartsOfTheMessage() {
        assertEquals(TOO_MANY_POSITIONS + 10_002,
                MessageShapeLimits.refusal(message(feature("a", line(5_001)), feature("b", line(5_001))), null));
        assertEquals(TOO_MANY_HOLES + 202,
                MessageShapeLimits.refusal(message(feature("a", area(101)), feature("b", area(101))), null));
    }

    // ------------------------------------------------------------------------------------------- //
    // What the stored message already has
    // ------------------------------------------------------------------------------------------- //

    @Test
    void anUnchangedStoredShapeOverALimitPasses() {
        for (Geometry shape : List.of(line(10_001), area(201), collections(6))) {
            Message stored = message(feature("a", shape));

            assertNull(MessageShapeLimits.refusal(message(feature("a", shape.copy())), stored));
            assertNull(MessageShapeLimits.refusal(message(feature("a", moved(shape, 1e-9))), stored),
                    "the rounding of the editor is no change");
            assertNull(MessageShapeLimits.refusal(
                    message(feature("a", shape.copy(), "startCoordIndex", 1)), stored),
                    "another property is fine");
        }
    }

    @Test
    void aChangedStoredShapeOverALimitIsRefused() {
        Map<Geometry, String> refusals = Map.of(
                line(10_001), TOO_MANY_POSITIONS + 10_001,
                area(201), TOO_MANY_HOLES + 201,
                collections(6), TOO_MANY_COLLECTIONS);
        refusals.forEach((shape, refusal) -> {
            Message stored = message(feature("a", shape));

            assertEquals(refusal, MessageShapeLimits.refusal(message(feature("a", moved(shape, 0.01))), stored));
            assertEquals(refusal, MessageShapeLimits.refusal(message(feature("b", shape.copy())), stored),
                    "the same shape under another id is a new one");
        });
    }

    @Test
    void anUnchangedStoredPropertyPassesAndAChangedOneIsRefused() {
        Message named = message(feature("a", line(2), "geometry", "x"));
        assertNull(MessageShapeLimits.refusal(message(feature("a", line(3), "geometry", "x")), named));
        assertEquals(SHAPE_PROPERTY,
                MessageShapeLimits.refusal(message(feature("a", line(2), "geometry", "y")), named));

        Message deep = message(feature("a", line(2), "x", nested(11, false)));
        assertNull(MessageShapeLimits.refusal(message(feature("a", line(3), "x", nested(11, false))), deep));
        assertEquals(PROPERTY_TOO_DEEP,
                MessageShapeLimits.refusal(message(feature("a", line(2), "x", nested(12, false))), deep));
    }

    @Test
    void aStoredShapeVouchesForOneFeatureOnly() {
        Message stored = message(feature("a", line(10_001)));

        assertEquals(TOO_MANY_POSITIONS + 20_002, MessageShapeLimits.refusal(
                message(feature("a", line(10_001)), feature("a", line(10_001))), stored));
    }

    /** A message saved before the limits keeps what it has, or gets smaller */
    @Test
    void aStoredMessageOverTheLimitCannotGrow() {
        Message positions = message(feature("a", line(10_001)), feature("b", line(5)));
        assertEquals(TOO_MANY_POSITIONS + 10_007, MessageShapeLimits.refusal(
                message(feature("a", line(10_001)), feature("b", line(6))), positions), "a larger shape");
        assertEquals(TOO_MANY_POSITIONS + 10_008, MessageShapeLimits.refusal(
                message(feature("a", line(10_001)), feature("b", line(5)), feature("c", line(2))), positions),
                "one more shape");
        assertNull(MessageShapeLimits.refusal(
                message(feature("a", line(10_001)), feature("c", line(5))), positions), "as many in another shape");
        assertNull(MessageShapeLimits.refusal(
                message(feature("a", line(10_001)), feature("b", line(4))), positions), "a smaller shape");

        Message holes = message(feature("a", area(201)), feature("b", area(2)));
        assertEquals(TOO_MANY_HOLES + 204, MessageShapeLimits.refusal(
                message(feature("a", area(201)), feature("b", area(3))), holes));
        assertNull(MessageShapeLimits.refusal(
                message(feature("a", area(201)), feature("b", area(1)), feature("c", line(9))), holes),
                "over one limit, a message may still grow within the other");
    }

    /** Unchanged shapes count as long as the stored message is within the limit, so no row of saves passes it */
    @Test
    void aMessageWithinTheLimitCannotGrowOverItOneShapeAtATime() {
        Message stored = message(feature("a", line(6_000)));

        assertEquals(TOO_MANY_POSITIONS + 12_000,
                MessageShapeLimits.refusal(message(feature("a", line(6_000)), feature("b", line(6_000))), stored));
        assertNull(MessageShapeLimits.refusal(
                message(feature("a", line(6_000)), feature("b", line(4_000))), stored));
    }

    // ------------------------------------------------------------------------------------------- //
    // Nothing to check, and the largest shapes of the test data
    // ------------------------------------------------------------------------------------------- //

    @Test
    void missingAndEmptyGeometryPasses() {
        assertNull(MessageShapeLimits.refusal(new Message(), null));
        assertNull(MessageShapeLimits.refusal(new Message(), new Message()));
        assertNull(MessageShapeLimits.refusal(message((Feature) null), null));

        Message withoutGeometry = new Message();
        withoutGeometry.addPart(new MessagePart());
        assertNull(MessageShapeLimits.refusal(withoutGeometry, withoutGeometry));

        Feature noShape = feature(null, null);
        noShape.setProperties(null);
        assertNull(MessageShapeLimits.refusal(message(noShape), null));
        assertNull(MessageShapeLimits.refusal(message(feature("a", null)), message(feature("a", null))));
        assertNull(MessageShapeLimits.refusal(message(feature("a", null)), message(feature("a", line(2)))));
        assertNull(MessageShapeLimits.refusal(message(feature("a", line(2))), message(feature("a", null))));
        assertNull(MessageShapeLimits.refusal(message(feature("a", JTS.createGeometryCollection())), null));
        assertNull(MessageShapeLimits.refusal(message(feature("a", line(2), "x", null)), null));
    }

    @Test
    void theLargestShapesOfTheTestDataPass() throws IOException {
        for (String file : new String[] { "/dk.json", "/featurename.json" }) {
            try (InputStream in = getClass().getResourceAsStream(file)) {
                FeatureCollectionVo vo = JsonMapper.builder().build().readValue(in, FeatureCollectionVo.class);
                MessagePart part = new MessagePart();
                part.setGeometry(FeatureCollection.fromGeoJson(vo));
                Message message = new Message();
                message.addPart(part);

                assertNull(MessageShapeLimits.refusal(message, null), file);
            }
        }
    }

    // ------------------------------------------------------------------------------------------- //
    // Helpers
    // ------------------------------------------------------------------------------------------- //

    /** A message with one part for each feature; a null feature makes a part with an empty collection */
    private static Message message(Feature... features) {
        Message message = new Message();
        for (Feature feature : features) {
            FeatureCollection fc = new FeatureCollection();
            if (feature != null) {
                fc.addFeature(feature);
            }
            MessagePart part = new MessagePart();
            part.setGeometry(fc);
            message.addPart(part);
        }
        return message;
    }

    private static Feature feature(String uid, Geometry geometry) {
        Feature feature = new Feature();
        feature.setUid(uid);
        feature.setGeometry(geometry);
        return feature;
    }

    private static Feature feature(String uid, Geometry geometry, String property, Object value) {
        Feature feature = feature(uid, geometry);
        feature.getProperties().put(property, value);
        return feature;
    }

    /** A line with the given number of positions */
    private static Geometry line(int positions) {
        return JTS.createLineString(IntStream.range(0, positions)
                .mapToObj(i -> new Coordinate(10 + i * 1e-4, 55 + i % 2 * 1e-4))
                .toArray(Coordinate[]::new));
    }

    /** An area with the given number of holes side by side */
    private static Polygon area(int holes) {
        LinearRing[] rings = IntStream.range(0, holes)
                .mapToObj(i -> ring(10 + (i + 0.25) * 0.01, 55.25, 0.005, 0.5))
                .toArray(LinearRing[]::new);
        return JTS.createPolygon(ring(10, 55, 5, 1), rings);
    }

    private static LinearRing ring(double lon, double lat, double width, double height) {
        return JTS.createLinearRing(new Coordinate[] {
                new Coordinate(lon, lat), new Coordinate(lon + width, lat),
                new Coordinate(lon + width, lat + height), new Coordinate(lon, lat) });
    }

    /** A point in the given number of geometry collections inside each other */
    private static Geometry collections(int depth) {
        Geometry geometry = JTS.createPoint(new Coordinate(10, 55));
        for (int i = 0; i < depth; i++) {
            geometry = JTS.createGeometryCollection(new Geometry[] { geometry });
        }
        return geometry;
    }

    /** The shape with its first position moved east */
    private static Geometry moved(Geometry geometry, double degrees) {
        Geometry copy = geometry.copy();
        Coordinate first = copy.getCoordinates()[0];
        double lon = first.x;
        // A ring's closing position is moved with its first one
        Arrays.stream(copy.getCoordinates()).filter(c -> c.x == lon && c.y == first.y)
                .toList().forEach(c -> c.x = lon + degrees);
        copy.geometryChanged();
        return copy;
    }

    /** A value of the given number of objects or lists inside each other */
    private static Object nested(int depth, boolean lists) {
        Object value = "x";
        for (int i = 0; i < depth; i++) {
            value = lists ? List.of(value) : new HashMap<>(Map.of("a", value));
        }
        return value;
    }
}
