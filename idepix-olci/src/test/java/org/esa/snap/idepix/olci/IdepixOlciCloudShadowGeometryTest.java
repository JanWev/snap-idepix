package org.esa.snap.idepix.olci;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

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

}
