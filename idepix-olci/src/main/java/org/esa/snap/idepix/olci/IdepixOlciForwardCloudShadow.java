package org.esa.snap.idepix.olci;

import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.idepix.core.CloudShadowFronts;
import org.esa.snap.idepix.core.util.Bresenham;

import java.awt.Rectangle;

final class IdepixOlciForwardCloudShadow {
    private static final int MAX_FIT_SAMPLES = 128;
    private static final int MIN_FIT_SAMPLES = 16;
    private static final int[] HEIGHT_OFFSETS = {0, -500, 500, -1000, 1000, -1500, 1500};

    private record Caster(int x, int y, GeoPos position, IdepixOlciCloudShadowGeometry geometry, double ground) {
    }

    private final GeoCoding geoCoding;
    private final TiePointGrid sza;
    private final TiePointGrid saa;
    private final TiePointGrid oza;
    private final TiePointGrid oaa;
    private final Tile terrain;
    private final Rectangle bounds;
    private final int radius;

    IdepixOlciForwardCloudShadow(GeoCoding geoCoding, TiePointGrid sza, TiePointGrid saa, TiePointGrid oza,
                                TiePointGrid oaa, Tile terrain, int radius) {
        this.geoCoding = geoCoding;
        this.sza = sza;
        this.saa = saa;
        this.oza = oza;
        this.oaa = oaa;
        this.terrain = terrain;
        this.bounds = terrain.getRectangle();
        this.radius = radius;
    }

    byte[][] candidates(Rectangle target, IdepixOlciCloudObjectHeights heights, Runnable checkCancellation) {
        byte[][] state = new byte[target.height][target.width];
        Bresenham path = new Bresenham();
        for (int y = bounds.y; y < bounds.y + bounds.height; y++) {
            checkCancellation.run();
            for (int x = bounds.x; x < bounds.x + bounds.width; x++) {
                float top = heights.get(x, y);
                if (!Float.isFinite(top)) continue;
                Caster caster = caster(x, y);
                if (caster == null || top <= caster.ground()) continue;
                double lower = Math.max(caster.ground(), top - depthBelowTop(top - caster.ground()));
                PixelPos near = project(caster, lower);
                PixelPos far = project(caster, top + 300);
                if (near == null && far == null) continue;
                if (near == null) near = far;
                if (far == null) far = near;
                path.plot((int) Math.floor(near.x), (int) Math.floor(near.y),
                        (int) Math.floor(far.x), (int) Math.floor(far.y));
                do {
                    if (target.contains(path.getX(), path.getY())) {
                        state[path.getY() - target.y][path.getX() - target.x] = IdepixOlciCloudShadowFronts.GEOMETRIC_CANDIDATE;
                    }
                } while (path.next());
            }
        }
        return state;
    }

    /** Fits the cloud's height against dark pixels near the middle of its projected height interval. */
    IdepixOlciCloudObjectHeights.HeightFit fitter(Tile cth, IdepixOlciCloudShadowMatcher matcher) {
        byte[] dark = new byte[bounds.width * bounds.height];
        return (pixels, count, median) -> {
            if (count < MIN_FIT_SAMPLES) return median;
            int[] hits = new int[HEIGHT_OFFSETS.length];
            int samples = Math.min(count, MAX_FIT_SAMPLES);
            int valid = 0;
            for (int i = 0; i < samples; i++) {
                int pixel = pixels[(int) ((long) i * count / samples)];
                int x = pixel % bounds.width;
                int y = pixel / bounds.width;
                if (!Float.isFinite(cth.getSampleFloat(x, y))) continue;
                Caster caster = caster(x, y);
                if (caster == null) continue;
                valid++;
                for (int j = 0; j < HEIGHT_OFFSETS.length; j++) {
                    double top = median + HEIGHT_OFFSETS[j];
                    if (top <= caster.ground()) continue;
                    PixelPos ground = project(caster, top + 150 - 0.5 * depthBelowTop(top - caster.ground()));
                    if (ground == null) continue;
                    int gx = (int) Math.floor(ground.x);
                    int gy = (int) Math.floor(ground.y);
                    int index = gy * bounds.width + gx;
                    if (dark[index] == 0) dark[index] = (byte) (matcher.matchesDarkPatch(gx, gy) ? 2 : 1);
                    if (dark[index] == 2) hits[j]++;
                }
            }
            int best = 0;
            for (int j = 1; j < hits.length; j++) {
                if (hits[j] > hits[best]) best = j;
            }
            return valid >= MIN_FIT_SAMPLES && hits[best] >= 4 && hits[best] - hits[0] >= 3
                    ? median + HEIGHT_OFFSETS[best] : median;
        };
    }

    private Caster caster(int x, int y) {
        double sunZenith = sza.getPixelDouble(x, y);
        double viewZenith = oza.getPixelDouble(x, y);
        double altitude = Math.max(0, terrain.getSampleDouble(x, y));
        if (!(sunZenith >= 0 && sunZenith < 90 && viewZenith >= 0 && viewZenith < 90)
                || !Double.isFinite(altitude)) return null;
        var geometry = IdepixOlciCloudShadowGeometry.fromAngles(sunZenith, saa.getPixelDouble(x, y),
                viewZenith, oaa.getPixelDouble(x, y));
        if (!Double.isFinite(geometry.distancePerMetre()) || geometry.distancePerMetre() <= 1e-6) return null;
        GeoPos position = geoCoding.getGeoPos(new PixelPos(x + 0.5, y + 0.5), null);
        return position.isValid() ? new Caster(x, y, position, geometry, altitude) : null;
    }

    private PixelPos project(Caster caster, double height) {
        double ground = caster.ground();
        PixelPos point = null;
        for (int i = 0; i < 3; i++) {
            double relativeHeight = Math.min(12000, Math.max(0, height - ground));
            double distance = relativeHeight * caster.geometry().distancePerMetre();
            GeoPos end = CloudShadowFronts.lineWithAngle(caster.position(), distance, caster.geometry().azimuth());
            point = geoCoding.getPixelPos(end, point);
            if (!point.isValid()) return null;
            int x = (int) Math.floor(point.x);
            int y = (int) Math.floor(point.y);
            if (!bounds.contains(x, y) || Math.max(Math.abs(x - caster.x()), Math.abs(y - caster.y())) > radius) return null;
            double elevation = Math.max(0, terrain.getSampleDouble(x, y));
            if (!Double.isFinite(elevation)) return null;
            if (Math.abs(elevation - ground) < 1) break;
            ground = elevation;
        }
        return point;
    }

    private static double depthBelowTop(double relativeTop) {
        return Math.max(600, Math.min(1500, 0.30 * relativeTop));
    }
}
