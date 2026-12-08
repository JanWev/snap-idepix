package org.esa.snap.idepix.olci;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class IdepixOlciCloudShadowGeometryTest {

    @Test
    public void nadirUsesSolarDisplacement() {
        IdepixOlciCloudShadowGeometry geometry = IdepixOlciCloudShadowGeometry.fromAngles(45, 90, 0, 0);
        assertEquals(Math.PI / 2, geometry.azimuth(), 1e-10);
        assertEquals(1, geometry.distancePerMetre(), 1e-10);
    }

    @Test
    public void viewingParallaxShortensOrLengthensTheDisplacement() {
        double parallax = Math.tan(Math.toRadians(30));
        assertEquals(1 - parallax,
                IdepixOlciCloudShadowGeometry.fromAngles(45, 90, 30, 90).distancePerMetre(), 1e-10);
        assertEquals(1 + parallax,
                IdepixOlciCloudShadowGeometry.fromAngles(45, 90, 30, -90).distancePerMetre(), 1e-10);
    }

    @Test
    public void crossTrackParallaxUsesSignedAzimuth() {
        IdepixOlciCloudShadowGeometry geometry = IdepixOlciCloudShadowGeometry.fromAngles(45, 0, 45, 90);
        assertEquals(-Math.PI / 4, geometry.azimuth(), 1e-10);
        assertEquals(Math.sqrt(2), geometry.distancePerMetre(), 1e-10);
    }

    @Test
    public void searchesBelowTheTopWithinABoundedHeightInterval() {
        assertTrue(IdepixOlciCloudShadowGeometry.matchesHeight(2900, 4000, 200));
        assertFalse(IdepixOlciCloudShadowGeometry.matchesHeight(2800, 4000, 200));
        assertTrue(IdepixOlciCloudShadowGeometry.matchesHeight(8500, 10000, 200));
        assertFalse(IdepixOlciCloudShadowGeometry.matchesHeight(8499, 10000, 200));
        assertFalse(IdepixOlciCloudShadowGeometry.matchesHeight(4301, 4000, 200));
        assertFalse(IdepixOlciCloudShadowGeometry.matchesHeight(100, 800, 200));
        assertFalse(IdepixOlciCloudShadowGeometry.matchesHeight(100, Double.NaN, 0));
    }
}
