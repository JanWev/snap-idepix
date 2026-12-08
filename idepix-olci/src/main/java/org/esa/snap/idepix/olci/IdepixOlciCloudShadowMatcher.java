package org.esa.snap.idepix.olci;

import org.esa.snap.core.gpf.Tile;
import org.esa.snap.idepix.core.IdepixConstants;

import java.awt.Rectangle;
import java.util.Arrays;

/**
 * Tests a projected shadow against the local TOA reflectance of the same surface type.
 * The green band is used over water and the NIR band over land, as in the MSI land/water analysis.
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
    private static final int LAND_MASK = 1 << IdepixConstants.IDEPIX_LAND;
    private static final int EXCLUDED_MASK = (1 << IdepixConstants.IDEPIX_INVALID)
            | (1 << IdepixConstants.IDEPIX_CLOUD) | (1 << IdepixConstants.IDEPIX_SNOW_ICE)
            | (1 << IdepixConstants.IDEPIX_COASTLINE);

    private final Tile flags;
    private final Tile green;
    private final Tile nir;
    private final Rectangle referenceBounds;
    private final float[] referenceSamples = new float[(2 * REFERENCE_RADIUS / WIDE_SAMPLE_STEP + 1)
            * (2 * REFERENCE_RADIUS / WIDE_SAMPLE_STEP + 1)];

    IdepixOlciCloudShadowMatcher(Tile flags, Tile green, Tile nir) {
        this.flags = flags;
        this.green = green;
        this.nir = nir;
        referenceBounds = green.getRectangle();
    }

    boolean matches(int x, int y) {
        if (!isEligible(x, y)) {
            return false;
        }
        int surface = flags.getSampleInt(x, y) & LAND_MASK;
        Tile reflectance = surface == LAND_MASK ? nir : green;
        float candidate = reflectance.getSampleFloat(x, y);

        int count = collectReferenceSamples(x, y, surface, reflectance, LOCAL_INNER_RADIUS, LOCAL_RADIUS, 1);
        if (count >= MIN_REFERENCE_SAMPLES) {
            float median = referenceMedian(count);
            if (candidate <= MAX_LOCAL_REFLECTANCE_RATIO * median) {
                return true;
            }
            if (candidate > MAX_LOCAL_BRIGHTENING * median) {
                return false;
            }
        }

        // A broad shadow can cover the entire local ring. A wider median can include sunlit
        // ground outside it, and tolerates some shaded reference samples.
        count = collectReferenceSamples(x, y, surface, reflectance,
                WIDE_INNER_RADIUS, REFERENCE_RADIUS, WIDE_SAMPLE_STEP);
        return count >= MIN_REFERENCE_SAMPLES && candidate <= MAX_WIDE_REFLECTANCE_RATIO * referenceMedian(count);
    }

    boolean isEligible(int x, int y) {
        int sampleFlags = flags.getSampleInt(x, y);
        Tile reflectance = (sampleFlags & LAND_MASK) != 0 ? nir : green;
        return (sampleFlags & EXCLUDED_MASK) == 0 && isUsableReflectance(reflectance.getSampleFloat(x, y));
    }

    boolean isSimilarSurface(int x, int y, int nx, int ny) {
        int surface = flags.getSampleInt(x, y) & LAND_MASK;
        if ((flags.getSampleInt(nx, ny) & (EXCLUDED_MASK | LAND_MASK)) != surface) {
            return false;
        }
        Tile reflectance = surface == LAND_MASK ? nir : green;
        float sample = reflectance.getSampleFloat(x, y);
        float neighbour = reflectance.getSampleFloat(nx, ny);
        return Math.max(sample, neighbour) <= MAX_GAP_REFLECTANCE_RATIO * Math.min(sample, neighbour);
    }

    private float referenceMedian(int count) {
        Arrays.sort(referenceSamples, 0, count);
        return (referenceSamples[(count - 1) / 2] + referenceSamples[count / 2]) * 0.5f;
    }

    private int collectReferenceSamples(int x, int y, int surface, Tile reflectance,
                                        int innerRadius, int radius, int step) {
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
                    if (isUsableReflectance(sample)) {
                        referenceSamples[count++] = sample;
                    }
                }
            }
        }

        return count;
    }

    private static boolean isUsableReflectance(float value) {
        return Float.isFinite(value) && value > 0;
    }
}
