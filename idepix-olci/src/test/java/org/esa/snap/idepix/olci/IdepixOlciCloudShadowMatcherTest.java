package org.esa.snap.idepix.olci;

import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.core.gpf.internal.TileImpl;
import org.esa.snap.idepix.core.IdepixConstants;
import org.junit.Before;
import org.junit.Test;

import java.awt.Rectangle;
import java.awt.image.BandedSampleModel;
import java.awt.image.DataBuffer;
import java.awt.image.Raster;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.esa.snap.idepix.olci.IdepixOlciCloudShadowFronts.GEOMETRIC_CANDIDATE;
import static org.esa.snap.idepix.olci.IdepixOlciCloudShadowFronts.SPECTRAL_MATCH;

public class IdepixOlciCloudShadowMatcherTest {

    private static final int SIZE = 81;
    private static final int CENTER = SIZE / 2;
    private static final int LAND = 1 << IdepixConstants.IDEPIX_LAND;
    private Tile flags;
    private Tile nir;
    private Tile violet;
    private Tile red;
    private Tile redEdge;
    private IdepixOlciCloudShadowMatcher matcher;

    @Before
    public void setUp() {
        flags = createTile("flags", DataBuffer.TYPE_INT, ProductData.TYPE_INT32);
        nir = createTile("nir", DataBuffer.TYPE_FLOAT, ProductData.TYPE_FLOAT32);
        violet = createTile("violet", DataBuffer.TYPE_FLOAT, ProductData.TYPE_FLOAT32);
        red = createTile("red", DataBuffer.TYPE_FLOAT, ProductData.TYPE_FLOAT32);
        redEdge = createTile("red edge", DataBuffer.TYPE_FLOAT, ProductData.TYPE_FLOAT32);
        matcher = new IdepixOlciCloudShadowMatcher(flags, violet, nir, red, redEdge);
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE; x++) {
                flags.setSample(x, y, x < CENTER ? LAND : 0);
                nir.setSample(x, y, x < CENTER ? 0.3f : 0.01f);
                violet.setSample(x, y, 0.15f);
                red.setSample(x, y, 0.15f);
                redEdge.setSample(x, y, 0.20f);
            }
        }
    }

    @Test
    public void detectsDarkLandUsingNirAndRedEdgeReferences() {
        assertFalse(matcher.matches(CENTER - 1, CENTER));
        darkenLandSample(CENTER - 1, CENTER);
        assertTrue(matcher.matches(CENTER - 1, CENTER));
    }

    @Test
    public void detectsDarkWaterUsingVioletAtSceneEdge() {
        assertFalse(matcher.matches(SIZE - 1, 0));
        violet.setSample(SIZE - 1, 0, 0.07f);
        assertTrue(matcher.matches(SIZE - 1, 0));
    }

    @Test
    public void rejectsInvalidReflectanceAndCloudyOrMixedSurfacePixels() {
        violet.setSample(CENTER, CENTER, Float.NaN);
        assertFalse(matcher.matches(CENTER, CENTER));
        violet.setSample(CENTER, CENTER, 0.07f);
        flags.setSample(CENTER, CENTER, 1 << IdepixConstants.IDEPIX_CLOUD);
        assertFalse(matcher.matches(CENTER, CENTER));
        flags.setSample(CENTER, CENTER, 1 << IdepixConstants.IDEPIX_COASTLINE);
        assertFalse(matcher.matches(CENTER, CENTER));
    }

    @Test
    public void requiresEnoughClearReferencesOfTheSameSurfaceType() {
        for (int y = 0; y < SIZE; y++) {
            for (int x = CENTER; x < SIZE; x++) {
                flags.setSample(x, y, 1 << IdepixConstants.IDEPIX_CLOUD);
            }
        }
        flags.setSample(CENTER, CENTER, 0);
        violet.setSample(CENTER, CENTER, 0.07f);
        assertFalse(matcher.matches(CENTER, CENTER));
    }

    @Test
    public void detectsInteriorOfBroadLandShadowWhenLocalReferencesAreAlsoDark() {
        int x = CENTER - 1;
        darkenLandPatch(x);

        assertTrue(matcher.matches(x, CENTER));
    }

    @Test
    public void rejectsLocallyBrightPixelInsideBroadDarkArea() {
        int x = CENTER - 1;
        darkenLandPatch(x);
        nir.setSample(x, CENTER, 0.23f);

        assertFalse(matcher.matches(x, CENTER));
    }

    @Test
    public void rejectsWideContrastWhenMostReferencesAreAsDark() {
        int x = CENTER - 1;
        darkenLandPatch(x);
        for (int y = 0; y < CENTER + 16; y++) {
            for (int column = 0; column < CENTER; column++) {
                darkenLandSample(column, y);
            }
        }

        assertFalse(matcher.matches(x, CENTER));
    }

    @Test
    public void fillsOnlyContinuousGapsBetweenSimilarSpectralMatches() {
        int x = CENTER - 5;
        Rectangle bounds = new Rectangle(x - 2, CENTER, 5, 1);
        byte[][] state = {{SPECTRAL_MATCH, GEOMETRIC_CANDIDATE, GEOMETRIC_CANDIDATE,
                GEOMETRIC_CANDIDATE, SPECTRAL_MATCH}};

        assertTrue(IdepixOlciCloudShadowFronts.fillsSpectralGap(x, CENTER, bounds, state, matcher));
        nir.setSample(x + 1, CENTER, 0.4f);
        assertFalse(IdepixOlciCloudShadowFronts.fillsSpectralGap(x, CENTER, bounds, state, matcher));
        nir.setSample(x + 1, CENTER, 0.3f);
        state[0][3] = 0;
        assertFalse(IdepixOlciCloudShadowFronts.fillsSpectralGap(x, CENTER, bounds, state, matcher));
    }

    @Test
    public void combinesRedEdgeAndNirDarkeningAgainstSpectrallySimilarLand() {
        int x = CENTER - 1;
        nir.setSample(x, CENTER, 0.28f);
        assertFalse(matcher.matches(x, CENTER));

        redEdge.setSample(x, CENTER, 0.16f);
        red.setSample(x, CENTER, 0.12f);
        assertTrue(matcher.matches(x, CENTER));

        red.setSample(x, CENTER, 0.025f);
        assertFalse(matcher.matches(x, CENTER));
    }

    @Test
    public void detectsSmallVioletContrastOverWater() {
        assertFalse(matcher.matches(CENTER, CENTER));
        violet.setSample(CENTER, CENTER, 0.145f);
        assertTrue(matcher.matches(CENTER, CENTER));
    }

    private void darkenLandPatch(int x) {
        for (int y = CENTER - 10; y <= CENTER + 10; y++) {
            for (int column = x - 10; column <= x; column++) {
                darkenLandSample(column, y);
            }
        }
    }

    private void darkenLandSample(int x, int y) {
        nir.setSample(x, y, 0.2f);
        red.setSample(x, y, 0.105f);
        redEdge.setSample(x, y, 0.14f);
    }

    private static Tile createTile(String name, int bufferType, int productType) {
        Band band = new Band(name, productType, SIZE, SIZE);
        BandedSampleModel samples = new BandedSampleModel(bufferType, SIZE, SIZE, 1);
        return new TileImpl(band, Raster.createWritableRaster(samples, null), new Rectangle(SIZE, SIZE));
    }
}
