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

package org.niord.core.script;

import org.hibernate.Hibernate;
import org.locationtech.jts.geom.Geometry;
import org.openjdk.nashorn.api.scripting.AbstractJSObject;
import org.openjdk.nashorn.api.scripting.ScriptObjectMirror;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * What a filter script gets in place of an object of the application, such as a message: it reads the object, and
 * nothing it does changes it.
 * <p>
 * A script reads the view as it would read the object itself: a property ({@code msg.type}, {@code msg.messageSeries
 * .seriesId}), its getter ({@code msg.getUid()}), and the methods that only read, named in {@link #READING_METHODS}
 * ({@code msg.promulgation('navtex').useTransmitter('Baltico')}). It works on the class of the object at hand, so a
 * country's own promulgation type is read the same way. What a read gives is safe to hand out as well: a value that
 * cannot change as it is, a date or a geometry as a copy, a collection as an unmodifiable one of views, and another
 * object of the application as a view.
 * <p>
 * Everything else is an error and never an empty answer: an assignment, a method that is not a reading one, and a name
 * the object does not have. A filter with a misspelt name must fail where somebody sees it, not quietly match or not
 * match.
 * <p>
 * The values are read when the script asks for them, so the script runs in the transaction the object was loaded in.
 * This class has no accessor for the object behind it, and must not get one: a script can call the public methods of
 * what it is handed.
 */
public final class ReadOnlyView {

    /**
     * The methods a script may call besides the getters: each only reads. A method that is added here must not change
     * the object it is called on, nor anything that object leads to.
     */
    static final Set<String> READING_METHODS = Set.of(
            // Message and its parts
            "promulgation", "partsByType", "computeAreaTitle", "computeLanguages", "computeNumberYearId",
            "descDefined", "partDefined", "toFullChartNumber",
            // Message series and domains
            "validType", "validTypes", "containsMessageSeries", "supportsMainType",
            // Areas and categories
            "lineageAsList", "parentLineageAsList",
            // Promulgations
            "promulgationDataDefined", "useTransmitter",
            "toString");

    /** The packages whose objects are handed out only as one of the values {@link Views#of(Object)} names */
    private static final List<String> PLATFORM_PACKAGES = List.of("java.", "javax.", "jdk.", "sun.", "com.sun.");

    /** The members a script can read of each class, by name: the reading methods of that name, and the getters */
    private static final ClassValue<Members> MEMBERS = new ClassValue<>() {
        @Override
        protected Members computeValue(Class<?> type) {
            return Members.of(type);
        }
    };

    private ReadOnlyView() {
    }

    /**
     * Returns what a script may be given in place of the value
     * @param value the value, or null
     * @return the read-only view of an object, a copy of a value that can change, or the value itself
     */
    public static Object of(Object value) {
        return new Views().of(value);
    }

    /** The views made for one script argument: one view for one object, so a script can compare two with == */
    private static final class Views {

        private final Map<Object, View> views = new IdentityHashMap<>();

        Object of(Object value) {
            Object object = Hibernate.unproxy(value);
            return switch (object) {
                case null -> null;
                case String s -> s;
                case Boolean b -> b;
                case Character c -> c;
                case Enum<?> e -> e;
                case BigDecimal n -> n;
                case BigInteger n -> n;
                case Number n when n.getClass().getName().startsWith("java.lang.") -> n;
                case TemporalAccessor t -> t;
                case UUID id -> id;
                case Locale l -> l;
                case Date d -> d.clone();
                case Geometry g -> g.copy();
                case Map<?, ?> m -> ofMap(m);
                case Set<?> s -> s.stream().map(this::of)
                        .collect(Collectors.collectingAndThen(
                                Collectors.toCollection(LinkedHashSet::new), Collections::unmodifiableSet));
                case Collection<?> c -> c.stream().map(this::of)
                        .collect(Collectors.collectingAndThen(
                                Collectors.toCollection(ArrayList::new), Collections::unmodifiableList));
                case Object[] a -> ofArray(a);
                case byte[] a -> a.clone();
                case double[] a -> a.clone();
                case int[] a -> a.clone();
                default -> {
                    // An object of the application or of a country. One of the platform (a class, a stream) is no data
                    if (PLATFORM_PACKAGES.stream().anyMatch(object.getClass().getName()::startsWith)) {
                        throw new IllegalArgumentException("A script cannot read a " + object.getClass().getName());
                    }
                    yield views.computeIfAbsent(object, o -> new View(o, this));
                }
            };
        }

        private Map<Object, Object> ofMap(Map<?, ?> map) {
            Map<Object, Object> copy = new LinkedHashMap<>();
            map.forEach((key, v) -> copy.put(of(key), of(v)));
            return Collections.unmodifiableMap(copy);
        }

        private Object[] ofArray(Object[] array) {
            Object[] copy = new Object[array.length];
            for (int i = 0; i < array.length; i++) {
                copy[i] = of(array[i]);
            }
            return copy;
        }
    }

    /** The view of one object, as the script engine reads it */
    private static final class View extends AbstractJSObject {

        private final Object object;
        private final Views views;

        View(Object object, Views views) {
            this.object = object;
            this.views = views;
        }

        /** A property's value, or a method to call; the property when the class has both */
        @Override
        public Object getMember(String name) {
            Members members = MEMBERS.get(object.getClass());
            Method getter = members.getters.get(name);
            if (getter != null) {
                return views.of(invoke(getter, object));
            }
            List<Method> methods = members.methods.get(name);
            if (methods != null) {
                return new ReadingMethod(name, methods, object, views);
            }
            throw new IllegalArgumentException(getClassName() + " has no '" + name + "' a script can read");
        }

        @Override
        public boolean hasMember(String name) {
            Members members = MEMBERS.get(object.getClass());
            return members.getters.containsKey(name) || members.methods.containsKey(name);
        }

        @Override
        public Object getSlot(int index) {
            return getMember(String.valueOf(index));
        }

        @Override
        public Set<String> keySet() {
            return Collections.unmodifiableSet(MEMBERS.get(object.getClass()).getters.keySet());
        }

        @Override
        public Collection<Object> values() {
            return keySet().stream().map(this::getMember).toList();
        }

        @Override
        public void setMember(String name, Object value) {
            throw readOnly();
        }

        @Override
        public void setSlot(int index, Object value) {
            throw readOnly();
        }

        @Override
        public void removeMember(String name) {
            throw readOnly();
        }

        @Override
        public String getClassName() {
            return object.getClass().getSimpleName();
        }

        /** The object as a text, when a script joins it with one or compares it with one */
        @Override
        public Object getDefaultValue(Class<?> hint) {
            return object.toString();
        }

        @Override
        public String toString() {
            return object.toString();
        }

        private UnsupportedOperationException readOnly() {
            return new UnsupportedOperationException("A script reads the " + getClassName() + " and cannot change it");
        }
    }

    /** A reading method of an object, with its overloads; it is called on that object, whatever the script binds */
    private static final class ReadingMethod extends AbstractJSObject {

        private final String name;
        private final List<Method> overloads;
        private final Object object;
        private final Views views;

        ReadingMethod(String name, List<Method> overloads, Object object, Views views) {
            this.name = name;
            this.overloads = overloads;
            this.object = object;
            this.views = views;
        }

        @Override
        public boolean isFunction() {
            return true;
        }

        @Override
        public Object call(Object self, Object... args) {
            for (Method method : overloads) {
                Object[] converted = arguments(method, args);
                if (converted != null) {
                    return views.of(invoke(method, object, converted));
                }
            }
            throw new IllegalArgumentException(object.getClass().getSimpleName() + "." + name
                    + "() cannot be called with the arguments given");
        }

        /** The arguments as the method takes them, or null when it does not take these */
        private static Object[] arguments(Method method, Object[] args) {
            Class<?>[] types = method.getParameterTypes();
            if (types.length != args.length) {
                return null;
            }
            Object[] converted = new Object[args.length];
            for (int i = 0; i < args.length; i++) {
                Object arg = args[i] instanceof View view ? view.object : args[i];
                if (arg == null || ScriptObjectMirror.isUndefined(arg)) {
                    if (types[i].isPrimitive()) {
                        return null;
                    }
                } else if (types[i] == String.class && (arg instanceof CharSequence || arg instanceof Number
                        || arg instanceof Boolean)) {
                    converted[i] = arg.toString();
                } else if (types[i].isInstance(arg)) {
                    converted[i] = arg;
                } else {
                    return null;
                }
            }
            return converted;
        }
    }

    /** The readable members of a class */
    private record Members(Map<String, Method> getters, Map<String, List<Method>> methods) {

        static Members of(Class<?> type) {
            Map<String, Method> getters = new TreeMap<>();
            Map<String, List<Method>> methods = new TreeMap<>();
            for (Method method : type.getMethods()) {
                if (!reads(method)) {
                    continue;
                }
                methods.computeIfAbsent(method.getName(), n -> new ArrayList<>()).add(method);
                String property = property(method);
                if (property != null) {
                    getters.put(property, method);
                }
            }
            return new Members(getters, methods);
        }

        private static boolean reads(Method method) {
            return !Modifier.isStatic(method.getModifiers())
                    && !method.isBridge()
                    && method.getReturnType() != void.class
                    && !"getClass".equals(method.getName())
                    && (accessorName(method.getName()) != null || READING_METHODS.contains(method.getName()));
        }

        /** The name after "get" or "is" of a getter's name, or null for another name */
        private static String accessorName(String name) {
            String rest = name.startsWith("get") ? name.substring(3) : name.startsWith("is") ? name.substring(2) : "";
            return !rest.isEmpty() && Character.isUpperCase(rest.charAt(0)) ? rest : null;
        }

        private static String property(Method method) {
            String rest = accessorName(method.getName());
            return rest == null || method.getParameterCount() > 0 ? null : java.beans.Introspector.decapitalize(rest);
        }
    }

    /** Calls the method; a failure of the method itself is thrown as it is, as when a script calls the object */
    private static Object invoke(Method method, Object object, Object... args) {
        try {
            method.trySetAccessible();
            return method.invoke(object, args);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException failure) {
                throw failure;
            }
            throw new IllegalStateException(method.getName() + " failed: " + e.getCause(), e.getCause());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(method.getName() + " cannot be read", e);
        }
    }
}
