package org.esa.snap.idepix.olci;

import org.esa.snap.core.gpf.Tile;
import org.esa.snap.idepix.core.IdepixConstants;

import java.awt.Rectangle;
import java.util.Arrays;

/**
 * Tests a projected shadow against the local TOA reflectance of the same surface type.
 * The OLCI band option uses Oa01 over water and matches red-edge spectra over land.
 */
final class IdepixOlciCloudShadowMatcher {

    static final int REFERENCE_RADIUS = 32;
    private static final int LOCAL_RADIUS = 5;
    private static final int LOCAL_INNER_RADIUS = 2;
    private static final int WIDE_INNER_RADIUS = 12;
    private static final int WIDE_SAMPLE_STEP = 4;
    private static final int MIN_REFERENCE_SAMPLES = 8;
    private static final float MAX_LOCAL_REFLECTANCE_RATIO = 0.85f;
    private static final float MAX_WIDE_REFLECTANCE_RATIO = 0.90f;
    private static final float MAX_LOCAL_BRIGHTENING = 1.05f;
    private static final float MAX_GAP_REFLECTANCE_RATIO = 1.10f;
    private static final float MAX_VIOLET_REFLECTANCE_RATIO = 0.98f;
    private static final float MAX_VIOLET_BRIGHTENING = 1.02f;
    private static final float MAX_VIOLET_GAP_RATIO = 1.04f;
    private static final float MAX_RED_EDGE_INDEX_DIFFERENCE = 0.06f;
    private static final float MAX_LAND_BAND_RATIO = 0.97f;
    private static final float MAX_LAND_LOCAL_MEAN_RATIO = 0.88f;
    private static final float MAX_LAND_WIDE_MEAN_RATIO = 0.92f;
    private static final int PATCH_INNER_RADIUS = 4;
    private static final int PATCH_RADIUS = 20;
    private static final float MAX_PATCH_VIOLET_RATIO = 0.985f;
    private static final float MAX_PATCH_LAND_BAND_RATIO = 0.99f;
    private static final float MAX_PATCH_LAND_MEAN_RATIO = 0.95f;
    private static final int MAX_SAMPLE_COUNT = (2 * REFERENCE_RADIUS / WIDE_SAMPLE_STEP + 1)
            * (2 * REFERENCE_RADIUS / WIDE_SAMPLE_STEP + 1);
    private static final int LAND_MASK = 1 << IdepixConstants.IDEPIX_LAND;
    private static final int EXCLUDED_MASK = (1 << IdepixConstants.IDEPIX_INVALID)
            | (1 << IdepixConstants.IDEPIX_CLOUD) | (1 << IdepixConstants.IDEPIX_SNOW_ICE)
            | (1 << IdepixConstants.IDEPIX_COASTLINE);

    private final Tile flags;
    private final Tile water;
    private final Tile nir;
    private final Tile red;
    private final Tile redEdge;
    private final Rectangle referenceBounds;
    private final float[] referenceSamples = new float[MAX_SAMPLE_COUNT];
    private final float[] redEdgeSamples;

    IdepixOlciCloudShadowMatcher(Tile flags, Tile water, Tile nir, Tile red, Tile redEdge) {
        this.flags = flags;
        this.water = water;
        this.nir = nir;
        this.red = red;
        this.redEdge = redEdge;
        referenceBounds = water.getRectangle();
        redEdgeSamples = redEdge == null ? null : new float[MAX_SAMPLE_COUNT];
    }

    boolean matches(int x, int y) {
        if (!isEligible(x, y)) {
            return false;
        }
        int surface = flags.getSampleInt(x, y) & LAND_MASK;
        Tile reflectance = surface == LAND_MASK ? nir : water;
        float candidate = reflectance.getSampleFloat(x, y);
        boolean multispectralLand = redEdge != null && surface == LAND_MASK;
        boolean violetWater = redEdge != null && surface == 0;
        float index = multispectralLand ? redEdgeIndex(x, y) : Float.NaN;

        int count = collectReferenceSamples(x, y, surface, reflectance, index, LOCAL_INNER_RADIUS, LOCAL_RADIUS, 1);
        if (count >= MIN_REFERENCE_SAMPLES) {
            float median = referenceMedian(referenceSamples, count);
            if (matchesContrast(x, y, candidate, median, count, multispectralLand, violetWater, false)) {
                return true;
            }
            float brightening = violetWater ? MAX_VIOLET_BRIGHTENING : MAX_LOCAL_BRIGHTENING;
            if (candidate > brightening * median) {
                return false;
            }
        }

        // A broad shadow can cover the entire local ring. A wider median can include sunlit
        // ground outside it, and tolerates some shaded reference samples.
        count = collectReferenceSamples(x, y, surface, reflectance, index,
                WIDE_INNER_RADIUS, REFERENCE_RADIUS, WIDE_SAMPLE_STEP);
        return count >= MIN_REFERENCE_SAMPLES
                && matchesContrast(x, y, candidate, referenceMedian(referenceSamples, count),
                count, multispectralLand, violetWater, true);
    }

    private boolean matchesContrast(int x, int y, float candidate, float median, int count,
                                    boolean multispectralLand, boolean violetWater, boolean wide) {
        if (multispectralLand) {
            float nirRatio = candidate / median;
            float redEdgeRatio = redEdge.getSampleFloat(x, y) / referenceMedian(redEdgeSamples, count);
            float meanLimit = wide ? MAX_LAND_WIDE_MEAN_RATIO : MAX_LAND_LOCAL_MEAN_RATIO;
            return Math.max(nirRatio, redEdgeRatio) <= MAX_LAND_BAND_RATIO
                    && (nirRatio + redEdgeRatio) * 0.5f <= meanLimit;
        }
        float limit = violetWater ? MAX_VIOLET_REFLECTANCE_RATIO
                : wide ? MAX_WIDE_REFLECTANCE_RATIO : MAX_LOCAL_REFLECTANCE_RATIO;
        return candidate <= limit * median;
    }

    boolean isEligible(int x, int y) {
        int sampleFlags = flags.getSampleInt(x, y);
        boolean land = (sampleFlags & LAND_MASK) != 0;
        Tile reflectance = land ? nir : water;
        return (sampleFlags & EXCLUDED_MASK) == 0 && isUsableReflectance(reflectance.getSampleFloat(x, y))
                && (redEdge == null || !land || Float.isFinite(redEdgeIndex(x, y)));
    }

    boolean matchesDarkPatch(int x, int y) {
        if (!isEligible(x, y)) {
            return false;
        }
        int surface = flags.getSampleInt(x, y) & LAND_MASK;
        boolean land = surface == LAND_MASK;
        Tile reflectance = land ? nir : water;
        float index = land ? redEdgeIndex(x, y) : Float.NaN;
        int count = collectReferenceSamples(x, y, surface, reflectance, index,
                PATCH_INNER_RADIUS, PATCH_RADIUS, WIDE_SAMPLE_STEP);
        if (count < MIN_REFERENCE_SAMPLES) {
            return false;
        }
        if (!land) {
            return water.getSampleFloat(x, y) <= MAX_PATCH_VIOLET_RATIO * referenceMedian(referenceSamples, count);
        }
        float nirRatio = nir.getSampleFloat(x, y) / referencePercentile(referenceSamples, count, 0.60);
        float edgeRatio = redEdge.getSampleFloat(x, y) / referencePercentile(redEdgeSamples, count, 0.60);
        return Math.max(nirRatio, edgeRatio) <= MAX_PATCH_LAND_BAND_RATIO
                && (nirRatio + edgeRatio) * 0.5f <= MAX_PATCH_LAND_MEAN_RATIO;
    }

    boolean isSimilarSurface(int x, int y, int nx, int ny) {
        int surface = flags.getSampleInt(x, y) & LAND_MASK;
        if ((flags.getSampleInt(nx, ny) & (EXCLUDED_MASK | LAND_MASK)) != surface) {
            return false;
        }
        boolean land = surface == LAND_MASK;
        Tile reflectance = land ? nir : water;
        float limit = redEdge != null && !land ? MAX_VIOLET_GAP_RATIO : MAX_GAP_REFLECTANCE_RATIO;
        return similarBrightness(reflectance, x, y, nx, ny, limit)
                && (redEdge == null || !land || (similarRedEdgeIndex(redEdgeIndex(x, y), nx, ny)
                && similarBrightness(redEdge, x, y, nx, ny, MAX_GAP_REFLECTANCE_RATIO)));
    }

    private static boolean similarBrightness(Tile reflectance, int x, int y, int nx, int ny, float limit) {
        float sample = reflectance.getSampleFloat(x, y);
        float neighbour = reflectance.getSampleFloat(nx, ny);
        return Math.max(sample, neighbour) <= limit * Math.min(sample, neighbour);
    }

    private static float referenceMedian(float[] samples, int count) {
        Arrays.sort(samples, 0, count);
        return (samples[(count - 1) / 2] + samples[count / 2]) * 0.5f;
    }

    private static float referencePercentile(float[] samples, int count, double fraction) {
        Arrays.sort(samples, 0, count);
        return samples[(int) ((count - 1) * fraction)];
    }

    private int collectReferenceSamples(int x, int y, int surface, Tile reflectance, float index,
                                        int innerRadius, int radius, int step) {
        boolean compareRedEdge = Float.isFinite(index);
        int count = 0;
        for (int dy = -radius; dy <= radius; dy += step) {
            for (int dx = -radius; dx <= radius; dx += step) {
                int refX = x + dx;
                int refY = y + dy;
                if ((Math.abs(dx) <= innerRadius && Math.abs(dy) <= innerRadius)
                        || !referenceBounds.contains(refX, refY)) {
                    continue;
                }
                if ((flags.getSampleInt(refX, refY) & (EXCLUDED_MASK | LAND_MASK)) == surface) {
                    float sample = reflectance.getSampleFloat(refX, refY);
                    if (isUsableReflectance(sample) && (!compareRedEdge || similarRedEdgeIndex(index, refX, refY))) {
                        if (compareRedEdge) {
                            redEdgeSamples[count] = redEdge.getSampleFloat(refX, refY);
                        }
                        referenceSamples[count++] = sample;
                    }
                }
            }
        }

        return count;
    }

    private boolean similarRedEdgeIndex(float index, int x, int y) {
        return Math.abs(index - redEdgeIndex(x, y)) <= MAX_RED_EDGE_INDEX_DIFFERENCE;
    }

    private float redEdgeIndex(int x, int y) {
        float r = red.getSampleFloat(x, y);
        float e = redEdge.getSampleFloat(x, y);
        return isUsableReflectance(r) && isUsableReflectance(e) ? (e - r) / (e + r) : Float.NaN;
    }

    private static boolean isUsableReflectance(float value) {
        return Float.isFinite(value) && value > 0;
    }
}
