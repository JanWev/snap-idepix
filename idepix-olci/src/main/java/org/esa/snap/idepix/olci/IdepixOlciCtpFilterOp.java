package org.esa.snap.idepix.olci;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.SourceProduct;
import org.esa.snap.idepix.core.IdepixConstants;
import org.esa.snap.idepix.core.util.IdepixIO;

import java.awt.Rectangle;
import java.util.Arrays;

@OperatorMetadata(alias = "Idepix.Olci.CtpFilter", version = "1.0", internal = true,
        description = "Corrects OLCI CTP camera seams and removes speckle for the experimental cirrus flag.")
public class IdepixOlciCtpFilterOp extends Operator {
    static final String FILTERED_CTP_BAND = "ctp_cirrus";
    static final int LAND_CIRRUS_THRESHOLD_HPA = 490;

    @SourceProduct(alias = "ctpProduct")
    private Product ctpProduct;

    @SourceProduct(alias = "classificationProduct", optional = true)
    private Product classificationProduct;

    @SourceProduct(alias = "l1bProduct", optional = true)
    private Product l1bProduct;

    @SourceProduct(alias = "reflectanceProduct", optional = true)
    private Product reflectanceProduct;

    private Band pressure;
    private Band flags;
    private Band detector;
    private Band reflectance;
    private Rectangle scene;
    private IdepixOlciCameraSeams seams;

    @Override
    public void initialize() {
        Product classification = classificationProduct == null ? ctpProduct : classificationProduct;
        Product l1b = l1bProduct == null ? ctpProduct : l1bProduct;
        IdepixOlciUtils.requireAlignment(ctpProduct, classification, "classificationProduct");
        IdepixOlciUtils.requireAlignment(ctpProduct, l1b, "l1bProduct");
        pressure = IdepixOlciUtils.requireBand(ctpProduct, "ctp");
        flags = IdepixOlciUtils.requireBand(classification, IdepixConstants.CLASSIF_BAND_NAME);
        detector = IdepixOlciUtils.requireBand(l1b, "detector_index");
        reflectance = IdepixOlciUtils.getCameraSeamReflectance(ctpProduct, l1b, reflectanceProduct);
        seams = new IdepixOlciCameraSeams(IdepixOlciUtils.isReducedResolution(l1b),
                IdepixOlciCameraSeams.Quantity.PRESSURE);
        scene = new Rectangle(ctpProduct.getSceneRasterWidth(), ctpProduct.getSceneRasterHeight());

        Product output = IdepixIO.createCompatibleTargetProduct(ctpProduct,
                ctpProduct.getName() + "_CTP_FILTERED", ctpProduct.getProductType(), true);
        Band filtered = output.addBand(FILTERED_CTP_BAND, ProductData.TYPE_FLOAT32);
        filtered.setDescription("Camera seam corrected, 3 x 3 median filtered CTP for the experimental cirrus flag");
        filtered.setUnit("hPa");
        filtered.setNoDataValue(Float.NaN);
        filtered.setNoDataValueUsed(true);
        setTargetProduct(output);
    }

    @Override
    public void computeTile(Band band, Tile tile, ProgressMonitor pm) {
        Rectangle target = tile.getRectangle();
        Rectangle neighbourhood = new Rectangle(target);
        neighbourhood.grow(1, 1);
        neighbourhood = neighbourhood.intersection(scene);
        Rectangle input = seams.sourceBounds(neighbourhood, scene);
        PressureSamples samples = new PressureSamples(getSourceTile(pressure, input), getSourceTile(flags, input),
                getSourceTile(detector, input), getSourceTile(reflectance, input));

        int width = neighbourhood.width;
        int x0 = neighbourhood.x;
        int y0 = neighbourhood.y;
        float[] corrected = new float[width * neighbourhood.height];
        for (int iy = 0; iy < neighbourhood.height; iy++) {
            checkForCancellation();
            for (int ix = 0; ix < width; ix++) {
                corrected[iy * width + ix] = (float) samples.value(x0 + ix, y0 + iy);
            }
        }
        seams.correct(input, neighbourhood, samples, (x, y, value) ->
                corrected[(y - y0) * width + x - x0] = validPressure(value) ? (float) value : Float.NaN);

        float[] window = new float[9];
        for (int y = target.y; y < target.y + target.height; y++) {
            checkForCancellation();
            for (int x = target.x; x < target.x + target.width; x++) {
                tile.setSample(x, y, medianPressure(corrected, width, neighbourhood.height, x - x0, y - y0, window));
            }
        }
    }

    static float medianPressure(float[] data, int width, int height, int x, int y, float[] window) {
        if (!validPressure(data[y * width + x])) {
            return Float.NaN;
        }
        int count = 0;
        for (int iy = Math.max(0, y - 1); iy <= Math.min(height - 1, y + 1); iy++) {
            for (int ix = Math.max(0, x - 1); ix <= Math.min(width - 1, x + 1); ix++) {
                float pressure = data[iy * width + ix];
                if (validPressure(pressure)) {
                    window[count++] = pressure;
                }
            }
        }
        Arrays.sort(window, 0, count);
        return (window[(count - 1) / 2] + window[count / 2]) * 0.5f;
    }

    static boolean isCirrus(double pressure, double threshold) {
        return validPressure(pressure) && pressure < threshold;
    }

    private static boolean validPressure(double pressure) {
        return Double.isFinite(pressure) && pressure > 0;
    }

    private record PressureSamples(Tile pressure, Tile flags, Tile detectors, Tile continuum)
            implements IdepixOlciCameraSeams.Samples {
        public int detector(int x, int y) {
            return detectors.getSampleInt(x, y);
        }

        public boolean cloud(int x, int y) {
            return flags.getSampleBit(x, y, IdepixConstants.IDEPIX_CLOUD)
                    && !flags.getSampleBit(x, y, IdepixConstants.IDEPIX_INVALID);
        }

        public double reflectance(int x, int y) {
            return continuum.getSampleDouble(x, y);
        }

        public double value(int x, int y) {
            double sample = pressure.getSampleDouble(x, y);
            return !flags.getSampleBit(x, y, IdepixConstants.IDEPIX_INVALID) && validPressure(sample)
                    ? sample : Double.NaN;
        }
    }

    public static class Spi extends OperatorSpi {
        public Spi() {
            super(IdepixOlciCtpFilterOp.class);
        }
    }
}
