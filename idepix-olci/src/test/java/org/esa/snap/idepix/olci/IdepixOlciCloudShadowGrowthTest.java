package org.esa.snap.idepix.olci;

import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.core.gpf.internal.TileImpl;
import org.esa.snap.idepix.core.IdepixConstants;
import org.junit.Test;

import java.awt.Point;
import java.awt.Rectangle;
import java.awt.image.BandedSampleModel;
import java.awt.image.DataBuffer;
import java.awt.image.Raster;

import static org.junit.Assert.assertEquals;

public class IdepixOlciCloudShadowGrowthTest {
    private static final Rectangle BOUNDS = new Rectangle(11, 23, 8, 3);

    @Test
    public void growsOnlyFromSupportedSeedsAndStopsAtDistanceLimit() {
        boolean[][] shadow = seeds();
        int[][] distances = IdepixOlciCloudShadowGrowth.grow(BOUNDS, shadow, flags(), 2, (x, y) -> true);

        assertEquals(1, distances[1][1]);
        assertEquals(2, distances[2][1]);
        assertEquals(3, distances[2][2]);
        assertEquals(0, distances[2][3]);
        assertEquals(0, distances[1][7]);
    }

    @Test
    public void cannotCrossASurfaceBoundaryOrARejectedPixel() {
        Tile flags = flags();
        for (int y = BOUNDS.y; y < BOUNDS.y + BOUNDS.height; y++) {
            flags.setSample(BOUNDS.x + 3, y, IdepixConstants.IDEPIX_LAND, true);
        }
        int[][] distances = IdepixOlciCloudShadowGrowth.grow(BOUNDS, seeds(), flags, 4,
                (x, y) -> y != BOUNDS.y + 2);

        assertEquals(2, distances[0][1]);
        assertEquals(-1, distances[2][1]);
        assertEquals(0, distances[0][3]);
        assertEquals(0, distances[0][4]);
    }

    private static boolean[][] seeds() {
        boolean[][] shadow = new boolean[BOUNDS.height][BOUNDS.width];
        shadow[1][0] = true;
        shadow[1][1] = true;
        shadow[1][2] = true;
        shadow[1][7] = true;
        return shadow;
    }

    private static Tile flags() {
        Band band = new Band("flags", ProductData.TYPE_INT32, BOUNDS.x + BOUNDS.width, BOUNDS.y + BOUNDS.height);
        BandedSampleModel samples = new BandedSampleModel(DataBuffer.TYPE_INT, BOUNDS.width, BOUNDS.height, 1);
        return new TileImpl(band, Raster.createWritableRaster(samples, new Point(BOUNDS.x, BOUNDS.y)), BOUNDS);
    }
}
