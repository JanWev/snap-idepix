package org.esa.snap.idepix.olci;

/**
 * Local displacement from a ground shadow towards the apparent position of its casting cloud.
 */
record IdepixOlciCloudShadowGeometry(double azimuth, double distancePerMetre) {

    static IdepixOlciCloudShadowGeometry fromAngles(double sza, double saa, double oza, double oaa) {
        double sun = Math.tan(Math.toRadians(sza));
        double view = Math.tan(Math.toRadians(oza));
        double solarAzimuth = Math.toRadians(saa);
        double viewAzimuth = Math.toRadians(oaa);
        double east = sun * Math.sin(solarAzimuth) - view * Math.sin(viewAzimuth);
        double north = sun * Math.cos(solarAzimuth) - view * Math.cos(viewAzimuth);
        return new IdepixOlciCloudShadowGeometry(Math.atan2(east, north), Math.hypot(east, north));
    }

    static boolean matchesHeight(double searchHeight, double cloudTop, double groundHeight) {
        if (!Double.isFinite(cloudTop) || cloudTop <= groundHeight) {
            return false;
        }
        double belowTop = Math.max(600, Math.min(1500, 0.30 * (cloudTop - groundHeight)));
        return searchHeight >= Math.max(groundHeight, cloudTop - belowTop) && searchHeight <= cloudTop + 300;
    }
}
