package org.esa.snap.idepix.olci;

import org.junit.Test;

import java.awt.Rectangle;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class IdepixOlciCtpFilterOpTest {
    @Test
    public void removesAnIsolatedLowPressurePixel() {
        float[] input = {520, 520, 520, 520, 410, 520, 520, 520, 520};
        assertEquals(520, IdepixOlciCtpFilterOp.medianPressure(input, 3, 3, 1, 1, new float[9]), 0);
    }

    @Test
    public void excludesMissingValuesAndPreservesAnInvalidCentre() {
        float[] input = {480, 485, 0, Float.NaN, 480, 480, 490, 530, 900};
        assertEquals(485, IdepixOlciCtpFilterOp.medianPressure(input, 3, 3, 1, 1, new float[9]), 0);
        input[4] = Float.NaN;
        assertTrue(Float.isNaN(IdepixOlciCtpFilterOp.medianPressure(input, 3, 3, 1, 1, new float[9])));
    }

    @Test
    public void flagsOnlyValidPressuresStrictlyBelowTheThreshold() {
        assertTrue(IdepixOlciCtpFilterOp.isCirrus(489.99, 490));
        assertFalse(IdepixOlciCtpFilterOp.isCirrus(490, 490));
        assertFalse(IdepixOlciCtpFilterOp.isCirrus(490.01, 490));
        assertTrue(IdepixOlciCtpFilterOp.isCirrus(439.99, 440));
        assertFalse(IdepixOlciCtpFilterOp.isCirrus(440, 440));
        assertFalse(IdepixOlciCtpFilterOp.isCirrus(Float.NaN, 440));
        assertFalse(IdepixOlciCtpFilterOp.isCirrus(0, 440));
    }

    @Test
    public void screensDarkWaterWithAnInclusiveReflectanceFloor() {
        assertFalse(IdepixOlciPostProcessOp.passesCirrusWaterReflectance(0.0199f, 0.02f));
        assertTrue(IdepixOlciPostProcessOp.passesCirrusWaterReflectance(0.02f, 0.02f));
        assertTrue(IdepixOlciPostProcessOp.passesCirrusWaterReflectance(0.025f, 0.02f));
        assertFalse(IdepixOlciPostProcessOp.passesCirrusWaterReflectance(0.025f, 0.03f));
        assertFalse(IdepixOlciPostProcessOp.passesCirrusWaterReflectance(Float.NaN, 0.02f));
        assertFalse(IdepixOlciPostProcessOp.passesCirrusWaterReflectance(Float.POSITIVE_INFINITY, 0.02f));
    }

    @Test
    public void blendsCameraOffsetsInPressureUnits() {
        var correction = new IdepixOlciCameraSeams(false, IdepixOlciCameraSeams.Quantity.PRESSURE);
        Rectangle scene = new Rectangle(100, 100);
        Rectangle target = new Rectangle(32, 45, 16, 1);
        Map<Integer, Double> row = new HashMap<>();
        correction.correct(correction.sourceBounds(target, scene), target, new TwoCameras(),
                (x, y, pressure) -> row.put(x, pressure));
        assertEquals(490, row.get(39), 0);
        assertEquals(490, row.get(40), 0);
    }

    private static final class TwoCameras implements IdepixOlciCameraSeams.Samples {
        public int detector(int x, int y) {
            return x < 40 ? 739 : 740;
        }

        public boolean cloud(int x, int y) {
            return true;
        }

        public double reflectance(int x, int y) {
            return 0.3;
        }

        public double value(int x, int y) {
            return x < 40 ? 410 : 570;
        }
    }
}
