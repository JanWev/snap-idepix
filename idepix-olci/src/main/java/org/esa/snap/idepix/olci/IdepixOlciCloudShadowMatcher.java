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

    static final int REFERENCE_RADIUS = 5;
    private static final int INNER_RADIUS = 2;
    private static final int MIN_REFERENCE_SAMPLES = 8;
    private static final float MAX_REFLECTANCE_RATIO = 0.85f;
    private static final int LAND_MASK = 1 << IdepixConstants.IDEPIX_LAND;
    private static final int EXCLUDED_MASK = (1 << IdepixConstants.IDEPIX_INVALID)
            | (1 << IdepixConstants.IDEPIX_CLOUD) | (1 << IdepixConstants.IDEPIX_SNOW_ICE)
            | (1 << IdepixConstants.IDEPIX_COASTLINE);

    private final Tile flags;
    private final Tile green;
    private final Tile nir;
    private final Rectangle referenceBounds;
    private final float[] referenceSamples = new float[(2 * REFERENCE_RADIUS + 1) * (2 * REFERENCE_RADIUS + 1)];

    IdepixOlciCloudShadowMatcher(Tile flags, Tile green, Tile nir) {
        this.flags = flags;
        this.green = green;
        this.nir = nir;
        referenceBounds = green.getRectangle();
    }

    boolean matches(int x, int y) {
        int candidateFlags = flags.getSampleInt(x, y);
        if ((candidateFlags & EXCLUDED_MASK) != 0) {
            return false;
        }
        int surface = candidateFlags & LAND_MASK;
        Tile reflectance = surface == LAND_MASK ? nir : green;
        float candidate = reflectance.getSampleFloat(x, y);
        if (!isUsableReflectance(candidate)) {
            return false;
        }

        int count = 0;
        int minX = Math.max(x - REFERENCE_RADIUS, referenceBounds.x);
        int maxX = Math.min(x + REFERENCE_RADIUS, referenceBounds.x + referenceBounds.width - 1);
        int minY = Math.max(y - REFERENCE_RADIUS, referenceBounds.y);
        int maxY = Math.min(y + REFERENCE_RADIUS, referenceBounds.y + referenceBounds.height - 1);
        for (int refY = minY; refY <= maxY; refY++) {
            for (int refX = minX; refX <= maxX; refX++) {
                if (Math.abs(refX - x) <= INNER_RADIUS && Math.abs(refY - y) <= INNER_RADIUS) {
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

        if (count < MIN_REFERENCE_SAMPLES) {
            return false;
        }
        Arrays.sort(referenceSamples, 0, count);
        float median = (referenceSamples[(count - 1) / 2] + referenceSamples[count / 2]) * 0.5f;
        return candidate <= MAX_REFLECTANCE_RATIO * median;
    }

    private static boolean isUsableReflectance(float value) {
        return Float.isFinite(value) && value > 0;
    }
}
