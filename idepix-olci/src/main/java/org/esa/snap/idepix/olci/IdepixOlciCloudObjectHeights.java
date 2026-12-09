package org.esa.snap.idepix.olci;

import org.esa.snap.core.gpf.Tile;
import org.esa.snap.idepix.core.IdepixConstants;

import java.awt.Rectangle;
import java.util.Arrays;

/** One representative height per four-connected component of valid cloud pixels. */
final class IdepixOlciCloudObjectHeights {
    interface HeightFit {
        float fit(int[] pixels, int count, float median);
    }

    private static final int VALID_CLOUD_FLAGS = (1 << IdepixConstants.IDEPIX_INVALID) | (1 << IdepixConstants.IDEPIX_CLOUD);
    private static final int CLOUD = 1 << IdepixConstants.IDEPIX_CLOUD;

    private final int width;
    private final float[] heights;

    IdepixOlciCloudObjectHeights(Tile flags, Tile cth, HeightFit fitter, Runnable checkCancellation) {
        Rectangle scene = flags.getRectangle();
        width = scene.width;
        int size = width * scene.height;
        heights = new float[size];
        Arrays.fill(heights, Float.NaN);
        boolean[] available = new boolean[size];
        for (int y = 0; y < scene.height; y++) {
            checkCancellation.run();
            for (int x = 0; x < width; x++) {
                available[y * width + x] = (flags.getSampleInt(x, y) & VALID_CLOUD_FLAGS) == CLOUD;
            }
        }

        int[] pixels = new int[size];
        float[] samples = new float[size];
        for (int start = 0; start < size; start++) {
            if (!available[start]) continue;
            checkCancellation.run();
            available[start] = false;
            pixels[0] = start;
            int count = 1;
            int valid = 0;
            for (int head = 0; head < count; head++) {
                if ((head & 4095) == 0) checkCancellation.run();
                int pixel = pixels[head];
                int x = pixel % width;
                int y = pixel / width;
                if (x > 0) count = enqueue(pixel - 1, pixels, count, available);
                if (x < width - 1) count = enqueue(pixel + 1, pixels, count, available);
                if (y > 0) count = enqueue(pixel - width, pixels, count, available);
                if (y < scene.height - 1) count = enqueue(pixel + width, pixels, count, available);
                float height = cth.getSampleFloat(x, y);
                if (Float.isFinite(height)) samples[valid++] = height;
            }
            if (valid == 0) continue;
            Arrays.sort(samples, 0, valid);
            float median = (samples[(valid - 1) / 2] + samples[valid / 2]) * 0.5f;
            float height = fitter == null ? median : fitter.fit(pixels, count, median);
            for (int i = 0; i < count; i++) {
                int pixel = pixels[i];
                if (Float.isFinite(cth.getSampleFloat(pixel % width, pixel / width))) heights[pixel] = height;
            }
        }
    }

    private static int enqueue(int pixel, int[] pixels, int count, boolean[] available) {
        if (available[pixel]) {
            available[pixel] = false;
            pixels[count++] = pixel;
        }
        return count;
    }

    float get(int x, int y) {
        return heights[y * width + x];
    }
}
