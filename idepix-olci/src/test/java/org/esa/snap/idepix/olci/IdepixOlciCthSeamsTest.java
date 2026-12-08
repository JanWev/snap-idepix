package org.esa.snap.idepix.olci;

import org.junit.Test;

import java.awt.Rectangle;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class IdepixOlciCthSeamsTest {
    private static final Rectangle SCENE = new Rectangle(100, 100);
    private static final int BOUNDARY = 40;
    private static final int ROW = 40;

    @Test
    public void correctsBothSidesAndTapersWithinTheFullResolutionStrip() {
        Map<Integer, Double> row = correctedRow(false, new Rectangle(0, ROW, 100, 1),
                new SyntheticSamples(true, true));

        assertEquals(4200, row.get(BOUNDARY - 1), 0.01);
        assertEquals(4200, row.get(BOUNDARY), 0.01);
        assertEquals(4600, row.get(BOUNDARY - 9), 0.01);
        assertFalse(row.containsKey(BOUNDARY - 17));
        assertFalse(row.containsKey(BOUNDARY + 16));
    }

    @Test
    public void usesTheSameSupportAndResultAcrossTileBoundaries() {
        SyntheticSamples samples = new SyntheticSamples(true, true);
        Map<Integer, Double> expected = correctedRow(false, new Rectangle(32, ROW, 24, 1), samples);
        Map<Integer, Double> split = correctedRow(false, new Rectangle(32, ROW, 8, 1), samples);
        split.putAll(correctedRow(false, new Rectangle(40, ROW, 16, 1), samples));
        assertEquals(expected, split);
    }

    @Test
    public void usesASmallerStripAtReducedResolution() {
        Map<Integer, Double> row = correctedRow(true, new Rectangle(0, ROW, 100, 1),
                new SyntheticSamples(true, true));
        assertEquals(8, row.size());
    }

    @Test
    public void skipsUnsupportedOrSpectrallyDifferentCloudCrossings() {
        Rectangle tile = new Rectangle(0, ROW, 100, 1);
        assertTrue(correctedRow(false, tile, new SyntheticSamples(false, true)).isEmpty());
        assertTrue(correctedRow(false, tile, new SyntheticSamples(true, false)).isEmpty());
    }

    private static Map<Integer, Double> correctedRow(boolean reducedResolution, Rectangle target,
                                                       SyntheticSamples samples) {
        IdepixOlciCameraSeams seams = new IdepixOlciCameraSeams(reducedResolution, IdepixOlciCameraSeams.Quantity.HEIGHT);
        Map<Integer, Double> output = new HashMap<>();
        seams.correct(seams.sourceBounds(target, SCENE), target, samples, (x, y, h) -> output.put(x, h));
        return output;
    }

    private record SyntheticSamples(boolean crossesBoundary, boolean similarSpectra)
            implements IdepixOlciCameraSeams.Samples {
        public int detector(int x, int y) {
            return x < BOUNDARY ? 1479 : 1480;
        }

        public boolean cloud(int x, int y) {
            return crossesBoundary || x < BOUNDARY;
        }

        public double reflectance(int x, int y) {
            return similarSpectra || x < BOUNDARY ? 0.3 : 0.4;
        }

        public double value(int x, int y) {
            return x < BOUNDARY ? 5000 : 3400;
        }
    }
}
