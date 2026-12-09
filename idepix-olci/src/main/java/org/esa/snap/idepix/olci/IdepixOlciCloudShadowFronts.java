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
import org.esa.snap.idepix.core.util.IdepixUtils;

import java.awt.Rectangle;
import java.util.List;

/**
 * Specific cloud shadow algorithm for OLCI based on fronts, using cloud top height computation based on
 * OLCI per-pixel atmospheric temperature profile TPG taken from L1b product.
 * <p>
 * Other functionalities are the same as in {@link org.esa.snap.idepix.core.CloudShadowFronts}.
 *
 * @author olafd
 */
class IdepixOlciCloudShadowFronts {

    static final int GAP_RADIUS = 4;
    static final byte GEOMETRIC_CANDIDATE = 1;
    static final byte SPECTRAL_MATCH = 2;
    private static final int[][] GAP_AXES = {{1, 0}, {0, 1}, {1, 1}, {1, -1}};

    private final GeoCoding geoCoding;

    private final Tile szaTile;
    private final Tile saaTile;
    private final Tile ozaTile;
    private final Tile oaaTile;
    private final Tile ctpTile;
    private final Tile slpTile;
    private final Tile cthTile;
    private final IdepixOlciCloudObjectHeights objectHeights;
    private final Tile[] temperatureProfileTPGTiles;
    private final Tile altTile;

    IdepixOlciCloudShadowFronts(GeoCoding geoCoding,
                                Tile szaTile, Tile saaTile,
                                Tile ozaTile, Tile oaaTile,
                                Tile ctpTile, Tile slpTile, Tile cthTile,
                                Tile[] temperatureProfileTPGTiles,
                                Tile altTile, IdepixOlciCloudObjectHeights objectHeights) {
        this.geoCoding = geoCoding;
        this.szaTile = szaTile;
        this.saaTile = saaTile;
        this.ozaTile = ozaTile;
        this.oaaTile = oaaTile;
        this.ctpTile = ctpTile;
        this.slpTile = slpTile;
        this.cthTile = cthTile;
        this.temperatureProfileTPGTiles = temperatureProfileTPGTiles;
        this.altTile = altTile;
        this.objectHeights = objectHeights;
    }

    void computeCloudShadow(Tile sourceFlagTile, Tile targetTile) {
        final Rectangle targetRectangle = targetTile.getRectangle();
        final int h = targetRectangle.height;
        final int w = targetRectangle.width;
        final int x0 = targetRectangle.x;
        final int y0 = targetRectangle.y;
        boolean[][] isCloudShadow = new boolean[w][h];
        for (int y = y0; y < y0 + h; y++) {
            for (int x = x0; x < x0 + w; x++) {
                if (isCloudFree(sourceFlagTile, x, y) && isNotInvalid(sourceFlagTile, x, y)
                        && getCloudShadow(sourceFlagTile, targetTile, x, y, 0, true)) {
                    setCloudShadow(targetTile, x, y);
                    isCloudShadow[x - x0][y - y0] = true;
                }
            }
        }
        // first 'post-correction': fill gaps surrounded by other cloud or cloud shadow pixels
        for (int y = targetRectangle.y; y < targetRectangle.y + targetRectangle.height; y++) {
            for (int x = targetRectangle.x; x < targetRectangle.x + targetRectangle.width; x++) {
                if (isCloudFree(sourceFlagTile, x, y)) {
                    final boolean pixelSurroundedByClouds = isSurroundedByCloud(sourceFlagTile, x, y);
                    final boolean pixelSurroundedByCloudShadow =
                            isPixelSurroundedByCloudShadow(targetRectangle, x, y, isCloudShadow);

                    if (pixelSurroundedByClouds || pixelSurroundedByCloudShadow) {
                        setCloudShadow(targetTile, x, y);
                    }
                }
            }
        }
        // second post-correction, called 'belt' (why??): flag a pixel as cloud shadow if neighbour pixel is shadow
        for (int y = y0; y < y0 + h; y++) {
            for (int x = x0; x < x0 + w; x++) {
                if (isCloudFree(sourceFlagTile, x, y)) {
                    performCloudShadowBeltCorrection(targetTile, x, y, isCloudShadow);
                }
            }
        }
    }

    void computeSpectralCloudShadow(Tile sourceFlags, Tile target, IdepixOlciCloudShadowMatcher matcher,
                                    int searchRadius, int growthSteps, int growthSearchRadius, byte[][] forwardCandidates) {
        Rectangle candidates = altTile.getRectangle();
        byte[][] state = forwardCandidates == null ? new byte[candidates.height][candidates.width] : forwardCandidates;
        for (int iy = 0; iy < candidates.height; iy++) {
            int y = candidates.y + iy;
            for (int ix = 0; ix < candidates.width; ix++) {
                int x = candidates.x + ix;
                boolean candidate = matcher.isEligible(x, y) && (forwardCandidates == null
                        ? getCloudShadow(sourceFlags, target, x, y, searchRadius, true) : state[iy][ix] != 0);
                if (candidate) {
                    state[iy][ix] = matcher.matches(x, y) ? SPECTRAL_MATCH : GEOMETRIC_CANDIDATE;
                } else {
                    state[iy][ix] = 0;
                }
            }
        }
        boolean[][] shadows = null;
        int[][] growth = null;
        if (growthSteps > 0) {
            shadows = new boolean[candidates.height][candidates.width];
            for (int iy = 0; iy < candidates.height; iy++) {
                for (int ix = 0; ix < candidates.width; ix++) {
                    shadows[iy][ix] = isSpectralShadow(candidates, state, matcher, ix, iy);
                }
            }
            growth = IdepixOlciCloudShadowGrowth.grow(candidates, shadows, sourceFlags, growthSteps,
                    (x, y) -> matcher.matchesDarkPatch(x, y)
                            && getCloudShadow(sourceFlags, target, x, y, growthSearchRadius, false));
        }
        Rectangle output = target.getRectangle();
        for (int y = output.y; y < output.y + output.height; y++) {
            for (int x = output.x; x < output.x + output.width; x++) {
                int ix = x - candidates.x;
                int iy = y - candidates.y;
                boolean shadow = shadows != null ? shadows[iy][ix] : isSpectralShadow(candidates, state, matcher, ix, iy);
                if (shadow || (growth != null && growth[iy][ix] > 1)) {
                    setCloudShadow(target, x, y);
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

    ///////////////////// end of public ///////////////////////////////////////////////////////

    private static boolean isPixelSurrounded(int x, int y, Tile sourceFlagTile) {
        // check if pixel is surrounded by other pixels flagged as 'pixelFlag'
        int surroundingPixelCount = 0;
        Rectangle rectangle = sourceFlagTile.getRectangle();
        for (int i = x - 1; i <= x + 1; i++) {
            for (int j = y - 1; j <= y + 1; j++) {
                if (rectangle.contains(i, j) && sourceFlagTile.getSampleBit(i, j, IdepixConstants.IDEPIX_CLOUD)) {
                    surroundingPixelCount++;
                }
            }
        }
        return (surroundingPixelCount * 1.0 / 9 >= 0.7);  // at least 6 pixel in a 3x3 box
    }

    private boolean isCloudForShadow(Tile sourceFlagTile, Tile targetTile, int x, int y) {
        if (!targetTile.getRectangle().contains(x, y)) {
            return sourceFlagTile.getSampleBit(x, y, IdepixConstants.IDEPIX_CLOUD);
        } else {
            return targetTile.getSampleBit(x, y, IdepixConstants.IDEPIX_CLOUD);
        }
    }

    private boolean isCloudFree(Tile sourceFlagTile, int x, int y) {
        return !sourceFlagTile.getSampleBit(x, y, IdepixConstants.IDEPIX_CLOUD);
    }

    private boolean isNotInvalid(Tile sourceFlagTile, int x, int y){
        return !sourceFlagTile.getSampleBit(x, y, IdepixConstants.IDEPIX_INVALID);
    }

    private boolean isSurroundedByCloud(Tile sourceFlagTile, int x, int y) {
        return isPixelSurrounded(x, y, sourceFlagTile);
    }

    private void setCloudShadow(Tile targetTile, int x, int y) {
        targetTile.setSample(x, y, IdepixConstants.IDEPIX_CLOUD_SHADOW, true);
    }

    private boolean isPixelSurroundedByCloudShadow(Rectangle targetRectangle, int x, int y, boolean[][] isCloudShadow) {
        // check if pixel is surrounded by other cloud shadow pixels
        int surroundingPixelCount = 0;
        for (int i = x - 1; i <= x + 1; i++) {
            for (int j = y - 1; j <= y + 1; j++) {
                if (targetRectangle.contains(i, j)) {
                    if (isCloudShadow[i - targetRectangle.x][j - targetRectangle.y]) {
                        surroundingPixelCount++;
                    }
                }
            }
        }
        return surroundingPixelCount * 1.0 / 9 >= 0.7; // at least 6 pixel in a 3x3 box
    }

    private void performCloudShadowBeltCorrection(Tile targetTile, int x, int y, boolean[][] isCloudShadow) {
        // flag a pixel as cloud shadow if neighbour pixel is shadow
        final Rectangle targetRectangle = targetTile.getRectangle();
        for (int i = x - 1; i <= x + 1; i++) {
            for (int j = y - 1; j <= y + 1; j++) {
                if (targetRectangle.contains(i, j) && isCloudShadow[i - targetRectangle.x][j - targetRectangle.y]) {
                    setCloudShadow(targetTile, x, y);
                    break;
                }
            }
        }
    }

    private boolean getCloudShadow(Tile sourceFlagTile, Tile targetTile, int x, int y,
                                   int searchRadius, boolean requireHeightMatch) {

        final Rectangle sourceRectangle = sourceFlagTile.getRectangle();
        final double sza = szaTile.getSampleDouble(x, y);
        final double saa = saaTile.getSampleDouble(x, y);
        final double oza = ozaTile.getSampleDouble(x, y);
        final double oaa = oaaTile.getSampleDouble(x, y);
        double alt = 0;
        if (altTile != null) {
            alt = altTile.getSampleDouble(x, y);
            if (alt < 0) {
                alt = 0; // do NOT use bathimetry
            }
        }

        PixelPos pixelPos = new PixelPos(x + 0.5f, y + 0.5f);

        double heightPerMetre;
        double azimuth;
        if (searchRadius > 0) {
            if (!(sza >= 0 && sza < 90 && oza >= 0 && oza < 90) || !Double.isFinite(alt)) {
                return false;
            }
            IdepixOlciCloudShadowGeometry geometry = IdepixOlciCloudShadowGeometry.fromAngles(sza, saa, oza, oaa);
            double distancePerMetre = geometry.distancePerMetre();
            if (!(distancePerMetre > 1e-6 && Double.isFinite(distancePerMetre))) {
                return false;
            }
            heightPerMetre = 1.0 / distancePerMetre;
            azimuth = geometry.azimuth();
        } else {
            heightPerMetre = Math.tan(Math.toRadians(90.0 - sza));
            azimuth = Math.toRadians(IdepixOlciUtils.computeApparentSaa(sza, saa, oza, oaa));
        }
        final double cloudHeightMax = 12_000;
        final double cloudDistanceMax = cloudHeightMax / heightPerMetre;
        final double azimuthAngleInRadiance = azimuth + Math.PI;
        final GeoPos geoPos = geoCoding.getGeoPos(pixelPos, null);
        GeoPos endGeoPoint = CloudShadowFronts.lineWithAngle(geoPos, cloudDistanceMax, azimuthAngleInRadiance);
        PixelPos endPixPoint = geoCoding.getPixelPos(endGeoPoint, null);
        int endPointX;
        int endPointY;
        if (!endPixPoint.isValid()) {
            double cloudDistanceMin = 300.0 / heightPerMetre;
            double i = 1.0;
            double cloudDistancePath = cloudDistanceMax;
            while (!endPixPoint.isValid() && cloudDistancePath > 2.0 * cloudDistanceMin) {
                cloudDistancePath = cloudDistanceMax - i * cloudDistanceMin;
                endGeoPoint = CloudShadowFronts.lineWithAngle(geoPos, cloudDistancePath, azimuthAngleInRadiance);
                endPixPoint = geoCoding.getPixelPos(endGeoPoint, null);
                i += 1.0;
            }

            if (!endPixPoint.isValid()) {
                return false;
            }
        }

        endPointX = searchRadius > 0 ? (int) Math.floor(endPixPoint.x) : (int) Math.round(endPixPoint.x);
        endPointY = searchRadius > 0 ? (int) Math.floor(endPixPoint.y) : (int) Math.round(endPixPoint.y);

        List<PixelPos> pathPixels = Bresenham.getPathPixels(x, y, endPointX, endPointY, sourceRectangle);

        double[] temperature = new double[temperatureProfileTPGTiles.length];

        GeoPos geoPosCurrent = new GeoPos();
        for (PixelPos pathPixel : pathPixels) {

            final int xCurrent = (int) pathPixel.getX();
            final int yCurrent = (int) pathPixel.getY();
            if (searchRadius > 0 && Math.max(Math.abs(xCurrent - x), Math.abs(yCurrent - y)) > searchRadius) {
                break;
            }

            if (sourceRectangle.contains(xCurrent, yCurrent)) {
                if (isCloudForShadow(sourceFlagTile, targetTile, xCurrent, yCurrent)) {
                    if (!requireHeightMatch) {
                        return true;
                    }
                    pixelPos.setLocation(xCurrent + 0.5f, yCurrent + 0.5f);
                    geoCoding.getGeoPos(pixelPos, geoPosCurrent);
                    final double cloudSearchHeight = IdepixUtils.computeDistanceOnEarth(geoPos, geoPosCurrent)
                            * heightPerMetre + alt;
                    final float cloudHeight = getCloudHeight(xCurrent, yCurrent, temperature);
                    if (searchRadius > 0) {
                        if (IdepixOlciCloudShadowGeometry.matchesHeight(cloudSearchHeight, cloudHeight, alt)) {
                            return true;
                        }
                    } else if (cloudSearchHeight <= cloudHeight + 300) {
                        // cloud thickness should also be at least 300m (OD, 2012/08/02)
                        float cloudBase = cloudHeight - 300.0f;
                        // cloud base should be at least at 300m
                        cloudBase = (float) Math.max(300.0, cloudBase);
                        if (cloudSearchHeight >= cloudBase - 300) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private float getCloudHeight(int x, int y, double[] temperature) {
        if (objectHeights != null) {
            return objectHeights.get(x, y);
        }
        if (cthTile != null) {
            return cthTile.getSampleFloat(x, y);
        }
        final float ctp = ctpTile.getSampleFloat(x, y);
        final float slp = slpTile.getSampleFloat(x, y);
        for (int i = 0; i < temperature.length; i++) {
            temperature[i] = temperatureProfileTPGTiles[i].getSampleDouble(x, y);
        }
        return (float) IdepixOlciUtils.getRefinedHeightFromCtp(ctp, slp, temperature);
    }

}
