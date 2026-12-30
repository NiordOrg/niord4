/** The name OpenLayers keeps a feature's shape under, among the feature's other properties. */
const SHAPE_PROPERTY = 'geometry';

/**
 * A GeoJSON feature as OpenLayers can read it: without a property named `geometry`. OpenLayers copies
 * a feature's properties over the feature it has just given its shape, so a property of that name
 * takes the shape's place and the feature cannot be drawn. The backend refuses such a property in new
 * geometry; a message stored before that, or served by an older server, is still drawn with its own
 * shape. The feature given is not changed.
 */
export function withoutShapeProperty<T>(feature: T): T {
  const properties = (feature as { properties?: Record<string, unknown> | null } | null)
    ?.properties;
  if (!properties || !Object.hasOwn(properties, SHAPE_PROPERTY)) return feature;
  const kept = { ...properties };
  delete kept[SHAPE_PROPERTY];
  return { ...feature, properties: kept };
}
