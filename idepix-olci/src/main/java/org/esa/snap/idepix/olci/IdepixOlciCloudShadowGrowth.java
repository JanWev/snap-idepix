package org.esa.snap.idepix.olci;

import org.esa.snap.core.gpf.Tile;
import org.esa.snap.idepix.core.IdepixConstants;

import java.awt.Rectangle;

/** Bounded four-connected growth from supported cloud shadow pixels. */
final class IdepixOlciCloudShadowGrowth {

    private static final int[][] NEIGHBOURS = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};

    private IdepixOlciCloudShadowGrowth() {
    }

    static int[][] grow(Rectangle bounds, boolean[][] shadow, Tile flags, int maxSteps, Candidate isDarkPatch) {
        int[][] distance = new int[bounds.height][bounds.width];
        int[] queue = new int[bounds.width * bounds.height];
        int head = 0;
        int tail = 0;
        for (int y = 0; y < bounds.height; y++) {
            for (int x = 0; x < bounds.width; x++) {
                if (shadow[y][x] && hasSupport(shadow, flags, bounds, x, y)) {
                    distance[y][x] = 1;
                    queue[tail++] = y * bounds.width + x;
                }
            }
        }

        while (head < tail) {
            int pixel = queue[head++];
            int x = pixel % bounds.width;
            int y = pixel / bounds.width;
            int nextDistance = distance[y][x] + 1;
            if (nextDistance > maxSteps + 1) {
                break;
            }
            for (int[] step : NEIGHBOURS) {
                int nx = x + step[0];
                int ny = y + step[1];
                if (!bounds.contains(bounds.x + nx, bounds.y + ny) || distance[ny][nx] != 0
                        || shadow[ny][nx] || !sameSurface(flags, bounds, x, y, nx, ny)) {
                    continue;
                }
                if (isDarkPatch.test(bounds.x + nx, bounds.y + ny)) {
                    distance[ny][nx] = nextDistance;
                    queue[tail++] = ny * bounds.width + nx;
                } else {
                    distance[ny][nx] = -1;
                }
            }
        }
        return distance;
    }

    private static boolean hasSupport(boolean[][] shadow, Tile flags, Rectangle bounds, int x, int y) {
        int neighbours = 0;
        for (int[] step : NEIGHBOURS) {
            int nx = x + step[0];
            int ny = y + step[1];
            if (bounds.contains(bounds.x + nx, bounds.y + ny) && shadow[ny][nx]
                    && sameSurface(flags, bounds, x, y, nx, ny)) {
                neighbours++;
            }
        }
        return neighbours >= 2;
    }

    private static boolean sameSurface(Tile flags, Rectangle bounds, int x, int y, int nx, int ny) {
        return flags.getSampleBit(bounds.x + x, bounds.y + y, IdepixConstants.IDEPIX_LAND)
                == flags.getSampleBit(bounds.x + nx, bounds.y + ny, IdepixConstants.IDEPIX_LAND);
    }

    @FunctionalInterface
    interface Candidate {
        boolean test(int x, int y);
    }
}
