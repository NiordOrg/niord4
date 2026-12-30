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

import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryCollection;
import org.locationtech.jts.geom.MultiLineString;
import org.locationtech.jts.geom.MultiPoint;
import org.locationtech.jts.geom.MultiPolygon;
import org.locationtech.jts.geom.Polygon;
import org.niord.core.geojson.Feature;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * How large and how deeply nested the geometry of a message may be when it comes from outside: from a request body,
 * an imported file or another Niord server.
 * <p>
 * The geometry of a message is drawn on every map that shows the message, in the browser and in the map images of the
 * server, and its properties are read and written with every list that holds it. The limits keep that work small. They
 * are set with a wide margin over the largest shapes of the test data: a sea zone of 1,664 positions with 14 holes.
 * <p>
 * What the stored message already has is left alone, so a message saved before the limits stays editable. Geometry
 * Niord makes itself, such as the firing areas of a firing exercise, is not checked here.
 */
public final class MessageShapeLimits {

    /** The most positions the geometry of a message may have, all its parts together */
    public static final int MAX_POSITIONS = 10_000;

    /** The most holes the areas of a message may have, all its parts together */
    public static final int MAX_HOLES = 200;

    /** How many geometry collections may lie inside each other, the outermost one included */
    public static final int MAX_COLLECTION_DEPTH = 5;

    /** How many objects or lists may lie inside each other in the value of a feature property */
    public static final int MAX_PROPERTY_DEPTH = 10;

    /** The name the map library keeps a feature's shape under: a property of that name would replace the shape */
    public static final String SHAPE_PROPERTY = "geometry";

    /** Degrees: the editor converts positions to the map's projection and back, which moves them by less than this */
    private static final double UNCHANGED_TOLERANCE = 1e-6;

    private MessageShapeLimits() {
    }

    /**
     * Returns why the geometry of a message about to be saved is refused, or null when it is not.
     * <p>
     * A feature is compared with the feature of the same id in the stored message: a shape that is unchanged, and a
     * property that is unchanged, is not refused for itself. The positions and the holes are counted over the whole
     * message. A stored message that is over the limit already may be saved with what it has or with less, but not
     * with more, and its new and changed shapes must be within the limit by themselves.
     *
     * @param message the message about to be saved, as the request body or the imported file gives it
     * @param stored the stored message it updates, or null when it is a new message
     * @return why the geometry is refused, or null
     */
    public static String refusal(Message message, Message stored) {
        Map<String, Feature> storedFeatures = new HashMap<>();
        Size storedSize = new Size();
        for (Feature feature : features(stored)) {
            storedSize.add(feature.getGeometry());
            if (feature.getUid() != null) {
                storedFeatures.put(feature.getUid(), feature);
            }
        }

        Size size = new Size();
        Size changedSize = new Size();
        for (Feature feature : features(message)) {
            // Each stored feature vouches for one feature only
            Feature storedFeature = feature.getUid() == null ? null : storedFeatures.remove(feature.getUid());

            String refusal = propertyRefusal(feature, storedFeature);
            if (refusal != null) {
                return refusal;
            }

            Geometry geometry = feature.getGeometry();
            size.add(geometry);
            if (storedFeature == null || !sameShape(geometry, storedFeature.getGeometry())) {
                if (collectionsDeeperThan(geometry, MAX_COLLECTION_DEPTH)) {
                    return "The geometry of a message cannot have more than " + MAX_COLLECTION_DEPTH
                            + " geometry collections inside each other";
                }
                changedSize.add(geometry);
            }
        }

        if (over(MAX_POSITIONS, size.positions, changedSize.positions, storedSize.positions)) {
            return "The geometry of a message cannot have more than " + MAX_POSITIONS + " positions; this one has "
                    + size.positions;
        }
        if (over(MAX_HOLES, size.holes, changedSize.holes, storedSize.holes)) {
            return "The geometry of a message cannot have more than " + MAX_HOLES + " holes; this one has "
                    + size.holes;
        }
        return null;
    }

    /** Whether a message is over the limit by more than the stored message was, or by its new and changed shapes */
    private static boolean over(int limit, long total, long changed, long stored) {
        return total > limit && (total > stored || changed > limit);
    }

    /** Why a property of the feature is refused, or null; one the stored feature has with the same value is not */
    private static String propertyRefusal(Feature feature, Feature storedFeature) {
        if (feature.getProperties() == null) {
            return null;
        }
        Map<String, Object> storedProperties = storedFeature == null || storedFeature.getProperties() == null
                ? Map.of()
                : storedFeature.getProperties();
        for (Map.Entry<String, Object> property : feature.getProperties().entrySet()) {
            String name = property.getKey();
            Object value = property.getValue();
            boolean named = SHAPE_PROPERTY.equals(name);
            if (!named && !deeperThan(value, MAX_PROPERTY_DEPTH)) {
                continue;
            }
            if (storedProperties.containsKey(name) && Objects.equals(value, storedProperties.get(name))) {
                continue;
            }
            return named
                    ? "A feature of a message cannot have a property named \"" + SHAPE_PROPERTY + "\""
                    : "A property of a feature of a message cannot have more than " + MAX_PROPERTY_DEPTH
                            + " objects or lists inside each other";
        }
        return null;
    }

    /** The features of all parts of a message, or none */
    private static List<Feature> features(Message message) {
        List<Feature> features = new ArrayList<>();
        if (message != null && message.getParts() != null) {
            for (MessagePart part : message.getParts()) {
                if (part.getGeometry() != null && part.getGeometry().getFeatures() != null) {
                    part.getGeometry().getFeatures().stream().filter(Objects::nonNull).forEach(features::add);
                }
            }
        }
        return features;
    }

    /** Whether two shapes are the same, but for the rounding of the editor's projection */
    private static boolean sameShape(Geometry a, Geometry b) {
        return a == null || b == null ? a == b : a.equalsExact(b, UNCHANGED_TOLERANCE);
    }

    /** Whether more than the given number of geometry collections lie inside each other; stops when it is passed */
    private static boolean collectionsDeeperThan(Geometry geometry, int levels) {
        if (!isCollection(geometry)) {
            return false;
        }
        if (levels == 0) {
            return true;
        }
        for (int i = 0; i < geometry.getNumGeometries(); i++) {
            if (collectionsDeeperThan(geometry.getGeometryN(i), levels - 1)) {
                return true;
            }
        }
        return false;
    }

    /** Whether the geometry is a GeoJSON GeometryCollection; JTS makes the three Multi types collections as well */
    private static boolean isCollection(Geometry geometry) {
        return geometry instanceof GeometryCollection && !(geometry instanceof MultiPoint)
                && !(geometry instanceof MultiLineString) && !(geometry instanceof MultiPolygon);
    }

    /** Whether more than the given number of objects or lists lie inside each other; stops when it is passed */
    private static boolean deeperThan(Object value, int levels) {
        Collection<?> children = switch (value) {
            case Map<?, ?> map -> map.values();
            case Collection<?> list -> list;
            case null, default -> null;
        };
        if (children == null) {
            return false;
        }
        if (levels == 0) {
            return true;
        }
        for (Object child : children) {
            if (deeperThan(child, levels - 1)) {
                return true;
            }
        }
        return false;
    }

    /** The positions and the holes of the shapes added */
    private static final class Size {
        private long positions;
        private long holes;

        private void add(Geometry geometry) {
            if (geometry != null) {
                positions += geometry.getNumPoints();
                holes += holes(geometry);
            }
        }

        private static long holes(Geometry geometry) {
            if (geometry instanceof Polygon polygon) {
                return polygon.getNumInteriorRing();
            }
            long holes = 0;
            if (geometry instanceof GeometryCollection) {
                for (int i = 0; i < geometry.getNumGeometries(); i++) {
                    holes += holes(geometry.getGeometryN(i));
                }
            }
            return holes;
        }
    }
}
