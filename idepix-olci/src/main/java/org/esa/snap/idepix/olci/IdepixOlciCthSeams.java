package org.esa.snap.idepix.olci;

import java.awt.Rectangle;
import java.util.Arrays;

/** Estimates and tapers local height offsets across adjacent OLCI cameras. */
final class IdepixOlciCthSeams {
    private static final int DETECTORS_PER_CAMERA = 740;
    private static final int CAMERA_COUNT = 5;
    private static final double MAX_REFLECTANCE_STEP = 0.05;
    private static final double MIN_HEIGHT_STEP = 250;
    private static final double MAX_HEIGHT_STEP = 2200;
    private static final double MAX_MEDIAN_DEVIATION = 500;

    private final int strip;
    private final int rowRadius;
    private final int boundaryDrift;
    private final int cloudSupport;
    private final int minimumPairs;

    IdepixOlciCthSeams(boolean reducedResolution) {
        strip = reducedResolution ? 4 : 16;
        rowRadius = reducedResolution ? 16 : 64;
        boundaryDrift = reducedResolution ? 2 : 6;
        cloudSupport = reducedResolution ? 1 : 2;
        minimumPairs = reducedResolution ? 4 : 8;
    }

    Rectangle sourceBounds(Rectangle target, Rectangle scene) {
        Rectangle bounds = new Rectangle(target);
        bounds.grow(strip + boundaryDrift + cloudSupport + 1, rowRadius);
        return scene.intersection(bounds);
    }

    void correct(Rectangle input, Rectangle target, Samples samples, Output output) {
        Seam[][] seams = new Seam[input.height][CAMERA_COUNT - 1];
        for (int y = input.y; y < input.y + input.height; y++) {
            int left = camera(samples.detector(input.x, y));
            for (int x = input.x + 1; x < input.x + input.width; x++) {
                int right = camera(samples.detector(x, y));
                if (left >= 0 && right == left + 1 && supported(input, samples, x, y, left, right)) {
                    double west = samples.height(x - 1, y);
                    double east = samples.height(x, y);
                    if (Double.isFinite(west) && Double.isFinite(east)) {
                        seams[y - input.y][left] = new Seam(x, east - west);
                    }
                }
                left = right;
            }
        }

        double[] values = new double[2 * rowRadius + 1];
        for (int y = target.y; y < target.y + target.height; y++) {
            int row = y - input.y;
            for (int boundary = 0; boundary < CAMERA_COUNT - 1; boundary++) {
                Seam seam = seams[row][boundary];
                if (seam == null || seam.x + strip <= target.x || seam.x - strip >= target.x + target.width) {
                    continue;
                }
                int count = 0;
                // Fit with neighbouring rows only. Alternating rows keep the sample set
                // independent of the output tile or subset origin.
                for (int other = Math.max(0, row - rowRadius); other <= Math.min(seams.length - 1, row + rowRadius); other++) {
                    Seam support = seams[other][boundary];
                    if (((other - row) & 1) != 0 && support != null
                            && Math.abs(support.x - seam.x) <= boundaryDrift) {
                        values[count++] = support.step;
                    }
                }
                double correction = estimate(values, count, minimumPairs);
                if (correction != 0) {
                    apply(input, target, samples, output, seam.x - 1, y, -1, boundary, correction);
                    apply(input, target, samples, output, seam.x, y, 1, boundary + 1, -correction);
                }
            }
        }
    }

    private boolean supported(Rectangle bounds, Samples samples, int x, int y, int left, int right) {
        if (!bounds.contains(x - 1 - cloudSupport, y) || !bounds.contains(x + cloudSupport, y)) {
            return false;
        }
        double a = samples.reflectance(x - 1, y);
        double b = samples.reflectance(x, y);
        if (!(a > 0 && b > 0 && Math.abs(a - b) <= MAX_REFLECTANCE_STEP)) {
            return false;
        }
        for (int dx = 0; dx <= cloudSupport; dx++) {
            if (!samples.cloud(x - 1 - dx, y) || !samples.cloud(x + dx, y)
                    || camera(samples.detector(x - 1 - dx, y)) != left
                    || camera(samples.detector(x + dx, y)) != right) {
                return false;
            }
        }
        return true;
    }

    private void apply(Rectangle input, Rectangle target, Samples samples, Output output,
                       int start, int y, int direction, int camera, double step) {
        for (int offset = 0; offset < strip; offset++) {
            int x = start + direction * offset;
            if (!input.contains(x, y) || camera(samples.detector(x, y)) != camera || !samples.cloud(x, y)) {
                break;
            }
            if (target.contains(x, y)) {
                double raw = samples.height(x, y);
                if (Double.isFinite(raw)) {
                    double weight = (1 + Math.cos(Math.PI * offset / strip)) / 2;
                    output.set(x, y, raw + 0.5 * step * weight);
                }
            }
        }
    }

    private static double estimate(double[] values, int count, int minimumPairs) {
        if (count < minimumPairs) {
            return 0;
        }
        Arrays.sort(values, 0, count);
        double median = values[count / 2];
        if (Math.abs(median) < MIN_HEIGHT_STEP) {
            return 0;
        }
        for (int i = 0; i < count; i++) {
            values[i] = Math.abs(values[i] - median);
        }
        Arrays.sort(values, 0, count);
        return values[count / 2] > MAX_MEDIAN_DEVIATION
                ? 0 : Math.clamp(median, -MAX_HEIGHT_STEP, MAX_HEIGHT_STEP);
    }

    private static int camera(int detector) {
        return detector >= 0 && detector < CAMERA_COUNT * DETECTORS_PER_CAMERA
                ? detector / DETECTORS_PER_CAMERA : -1;
    }

    interface Samples {
        int detector(int x, int y);
        boolean cloud(int x, int y);
        double reflectance(int x, int y);
        double height(int x, int y);
    }

    interface Output {
        void set(int x, int y, double height);
    }

    private record Seam(int x, double step) {
    }
}
