/*
 * Copyright (C) 2010 Brockmann Consult GmbH (info@brockmann-consult.de)
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation; either version 3 of the License, or (at your option)
 * any later version.
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for
 * more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program; if not, see http://www.gnu.org/licenses/
 */

package org.esa.snap.idepix.olci;

import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.idepix.core.CloudShadowFronts;
import org.esa.snap.idepix.core.IdepixConstants;
import org.esa.snap.idepix.core.util.Bresenham;

import java.awt.Rectangle;

/** Filters projected cloud shadows, fills spectral gaps and grows the accepted dark patches. */
final class IdepixOlciCloudShadowFronts {
    static final int GAP_RADIUS = 4;
    static final byte GEOMETRIC_CANDIDATE = 1;
    static final byte SPECTRAL_MATCH = 2;
    private static final int[][] GAP_AXES = {{1, 0}, {0, 1}, {1, 1}, {1, -1}};

    private final GeoCoding geoCoding;
    private final Tile szaTile;
    private final Tile saaTile;
    private final Tile ozaTile;
    private final Tile oaaTile;
    private final Tile altTile;

    IdepixOlciCloudShadowFronts(GeoCoding geoCoding, Tile szaTile, Tile saaTile,
                                Tile ozaTile, Tile oaaTile, Tile altTile) {
        this.geoCoding = geoCoding;
        this.szaTile = szaTile;
        this.saaTile = saaTile;
        this.ozaTile = ozaTile;
        this.oaaTile = oaaTile;
        this.altTile = altTile;
    }

    void computeSpectralCloudShadow(Tile sourceFlags, Tile target, IdepixOlciCloudShadowMatcher matcher,
                                    int growthSteps, int growthSearchRadius, byte[][] state) {
        Rectangle candidates = altTile.getRectangle();
        for (int iy = 0; iy < candidates.height; iy++) {
            int y = candidates.y + iy;
            for (int ix = 0; ix < candidates.width; ix++) {
                int x = candidates.x + ix;
                if (state[iy][ix] != 0 && matcher.isEligible(x, y)) {
                    state[iy][ix] = matcher.matches(x, y) ? SPECTRAL_MATCH : GEOMETRIC_CANDIDATE;
                } else {
                    state[iy][ix] = 0;
                }
            }
        }
        boolean[][] shadows = new boolean[candidates.height][candidates.width];
        for (int iy = 0; iy < candidates.height; iy++) {
            for (int ix = 0; ix < candidates.width; ix++) {
                shadows[iy][ix] = isSpectralShadow(candidates, state, matcher, ix, iy);
            }
        }
        int[][] growth = IdepixOlciCloudShadowGrowth.grow(candidates, shadows, sourceFlags, growthSteps,
                (x, y) -> matcher.matchesDarkPatch(x, y)
                        && hasCloudAlongGrowthPath(sourceFlags, target, x, y, growthSearchRadius));
        Rectangle output = target.getRectangle();
        for (int y = output.y; y < output.y + output.height; y++) {
            for (int x = output.x; x < output.x + output.width; x++) {
                int ix = x - candidates.x;
                int iy = y - candidates.y;
                if (shadows[iy][ix] || growth[iy][ix] > 1) {
                    target.setSample(x, y, IdepixConstants.IDEPIX_CLOUD_SHADOW, true);
                }
            }
        }
    }

    private static boolean isSpectralShadow(Rectangle bounds, byte[][] state, IdepixOlciCloudShadowMatcher matcher,
                                            int ix, int iy) {
        return state[iy][ix] == SPECTRAL_MATCH || (state[iy][ix] == GEOMETRIC_CANDIDATE
                && fillsSpectralGap(bounds.x + ix, bounds.y + iy, bounds, state, matcher));
    }

    static boolean fillsSpectralGap(int x, int y, Rectangle bounds, byte[][] state,
                                    IdepixOlciCloudShadowMatcher matcher) {
        for (int[] axis : GAP_AXES) {
            if (hasMatchingAnchor(x, y, axis[0], axis[1], bounds, state, matcher)
                    && hasMatchingAnchor(x, y, -axis[0], -axis[1], bounds, state, matcher)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasMatchingAnchor(int x, int y, int dx, int dy, Rectangle bounds, byte[][] state,
                                              IdepixOlciCloudShadowMatcher matcher) {
        for (int distance = 1; distance <= GAP_RADIUS; distance++) {
            int nx = x + distance * dx;
            int ny = y + distance * dy;
            if (!bounds.contains(nx, ny) || state[ny - bounds.y][nx - bounds.x] == 0
                    || !matcher.isSimilarSurface(x, y, nx, ny)) {
                return false;
            }
            if (state[ny - bounds.y][nx - bounds.x] == SPECTRAL_MATCH) {
                return true;
            }
        }
        return false;
    }

    private boolean hasCloudAlongGrowthPath(Tile sourceFlags, Tile target, int x, int y, int searchRadius) {
        Rectangle sourceRectangle = sourceFlags.getRectangle();
        double sza = szaTile.getSampleDouble(x, y);
        double saa = saaTile.getSampleDouble(x, y);
        double oza = ozaTile.getSampleDouble(x, y);
        double oaa = oaaTile.getSampleDouble(x, y);
        double altitude = Math.max(0, altTile.getSampleDouble(x, y));
        if (!(sza >= 0 && sza < 90 && oza >= 0 && oza < 90) || !Double.isFinite(altitude)) {
            return false;
        }
        var geometry = IdepixOlciCloudShadowGeometry.fromAngles(sza, saa, oza, oaa);
        double distancePerMetre = geometry.distancePerMetre();
        if (!(distancePerMetre > 1e-6 && Double.isFinite(distancePerMetre))) {
            return false;
        }
        double heightPerMetre = 1.0 / distancePerMetre;
        double maxDistance = 12_000 / heightPerMetre;
        double azimuth = geometry.azimuth() + Math.PI;
        GeoPos start = geoCoding.getGeoPos(new PixelPos(x + 0.5f, y + 0.5f), null);
        PixelPos end = geoCoding.getPixelPos(CloudShadowFronts.lineWithAngle(start, maxDistance, azimuth), null);
        double step = 300.0 / heightPerMetre;
        double distance = maxDistance;
        int i = 1;
        while (!end.isValid() && distance > 2.0 * step) {
            distance = maxDistance - i++ * step;
            end = geoCoding.getPixelPos(CloudShadowFronts.lineWithAngle(start, distance, azimuth), null);
        }
        if (!end.isValid()) return false;

        int endX = (int) Math.floor(end.x);
        int endY = (int) Math.floor(end.y);
        for (PixelPos pathPixel : Bresenham.getPathPixels(x, y, endX, endY, sourceRectangle)) {
            int px = (int) pathPixel.getX();
            int py = (int) pathPixel.getY();
            if (Math.max(Math.abs(px - x), Math.abs(py - y)) > searchRadius) break;
            Tile flags = target.getRectangle().contains(px, py) ? target : sourceFlags;
            if (sourceRectangle.contains(px, py) && flags.getSampleBit(px, py, IdepixConstants.IDEPIX_CLOUD)) {
                return true;
            }
        }
        return false;
    }
}
