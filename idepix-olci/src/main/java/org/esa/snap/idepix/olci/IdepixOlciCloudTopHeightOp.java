package org.esa.snap.idepix.olci;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.RasterDataNode;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.esa.snap.core.gpf.annotations.SourceProduct;
import org.esa.snap.idepix.core.IdepixConstants;
import org.esa.snap.idepix.core.util.IdepixIO;

import java.awt.Rectangle;

@OperatorMetadata(alias = "Idepix.Olci.Cth",
        category = "Optical/Preprocessing/Masking/IdePix (Clouds, Land, Water, ...)",
        version = "1.0", description = "Derives OLCI cloud-top height with optional camera seam correction.")
public class IdepixOlciCloudTopHeightOp extends Operator {
    static final String CTH_BAND_NAME = "cth";

    @SourceProduct(alias = "ctpProduct", description = "OLCI product with a ctp band in hPa.")
    private Product ctpProduct;

    @SourceProduct(alias = "classificationProduct", optional = true,
            description = "Aligned IdePix classification product, if the CTP product has no classification band.")
    private Product classificationProduct;

    @SourceProduct(alias = "l1bProduct", optional = true,
            description = "Aligned OLCI Level-1B product for detector indices and atmospheric data.")
    private Product l1bProduct;

    @SourceProduct(alias = "reflectanceProduct", optional = true,
            description = "Aligned product supplying Oa12 reflectance. May also be supplied by the CTP product.")
    private Product reflectanceProduct;

    @Parameter(defaultValue = "true", label = "Correct CTH camera seams")
    private boolean correctCthSeams;

    private Band pressure;
    private Band flags;
    private Band detector;
    private Band reflectance;
    private TiePointGrid seaLevelPressure;
    private TiePointGrid[] profile;
    private Rectangle scene;
    private IdepixOlciCthSeams seams;

    @Override
    public void initialize() {
        Product classification = classificationProduct == null ? ctpProduct : classificationProduct;
        Product l1b = l1bProduct == null ? ctpProduct : l1bProduct;
        requireAlignment(classification, "classificationProduct");
        requireAlignment(l1b, "l1bProduct");
        pressure = band(ctpProduct, "ctp");
        flags = band(classification, IdepixConstants.CLASSIF_BAND_NAME);
        seaLevelPressure = grid(l1b, "sea_level_pressure");
        profile = new TiePointGrid[IdepixOlciConstants.referencePressureLevels.length];
        for (int i = 0; i < profile.length; i++) {
            profile[i] = grid(l1b, "atmospheric_temperature_profile_pressure_level_" + (i + 1));
        }
        scene = new Rectangle(ctpProduct.getSceneRasterWidth(), ctpProduct.getSceneRasterHeight());
        if (correctCthSeams) {
            detector = band(l1b, "detector_index");
            Product reflectances = reflectanceProduct == null ? ctpProduct : reflectanceProduct;
            if (reflectanceProduct == null && !reflectances.containsBand("Oa12_reflectance")
                    && l1b.containsBand("Oa12_radiance")) {
                reflectances = IdepixOlciUtils.computeRadiance2ReflectanceProduct(l1b);
            }
            requireAlignment(reflectances, "reflectanceProduct");
            reflectance = band(reflectances, "Oa12_reflectance");
            seams = new IdepixOlciCthSeams(IdepixOlciUtils.isReducedResolution(l1b));
        }
        Product output = IdepixIO.createCompatibleTargetProduct(ctpProduct,
                ctpProduct.getName() + "_CTH", ctpProduct.getProductType(), true);
        Band height = output.addBand(CTH_BAND_NAME, ProductData.TYPE_FLOAT32);
        height.setUnit("m");
        height.setDescription(correctCthSeams ? "Cloud top height with local camera seam correction"
                : "Cloud top height derived from cloud top pressure");
        height.setNoDataValue(Float.NaN);
        height.setNoDataValueUsed(true);
        setTargetProduct(output);
    }

    @Override
    public void computeTile(Band targetBand, Tile heightTile, ProgressMonitor pm) {
        Rectangle target = heightTile.getRectangle();
        Rectangle input = seams == null ? target : seams.sourceBounds(target, scene);
        HeightSamples samples = new HeightSamples(getSourceTile(pressure, input), getSourceTile(flags, input),
                detector == null ? null : getSourceTile(detector, input),
                reflectance == null ? null : getSourceTile(reflectance, input));
        for (int y = target.y; y < target.y + target.height; y++) {
            checkForCancellation();
            for (int x = target.x; x < target.x + target.width; x++) {
                heightTile.setSample(x, y, samples.cloud(x, y) ? samples.height(x, y) : Float.NaN);
            }
        }
        if (seams != null) {
            seams.correct(input, target, samples, heightTile::setSample);
        }
    }

    private final class HeightSamples implements IdepixOlciCthSeams.Samples {
        private final Tile pressureTile;
        private final Tile flagsTile;
        private final Tile detectorTile;
        private final Tile reflectanceTile;
        private final double[] temperatures = new double[profile.length];

        private HeightSamples(Tile pressureTile, Tile flagsTile, Tile detectorTile, Tile reflectanceTile) {
            this.pressureTile = pressureTile;
            this.flagsTile = flagsTile;
            this.detectorTile = detectorTile;
            this.reflectanceTile = reflectanceTile;
        }

        public int detector(int x, int y) {
            return detectorTile.getSampleInt(x, y);
        }

        public boolean cloud(int x, int y) {
            return flagsTile.getSampleBit(x, y, IdepixConstants.IDEPIX_CLOUD)
                    && !flagsTile.getSampleBit(x, y, IdepixConstants.IDEPIX_INVALID);
        }

        public double reflectance(int x, int y) {
            return reflectanceTile.getSampleDouble(x, y);
        }

        public double height(int x, int y) {
            double ctp = pressureTile.getSampleDouble(x, y);
            double slp = seaLevelPressure.getPixelDouble(x, y);
            if (!(Double.isFinite(ctp) && ctp > 0 && Double.isFinite(slp) && slp > 0)) {
                return Double.NaN;
            }
            for (int i = 0; i < profile.length; i++) {
                temperatures[i] = profile[i].getPixelDouble(x, y);
            }
            return IdepixOlciUtils.getRefinedHeightFromCtp(ctp, slp, temperatures);
        }
    }

    private void requireAlignment(Product source, String name) {
        if (source != ctpProduct && !ctpProduct.isCompatibleProduct(source, 1e-4f)) {
            throw new OperatorException(name + " must be on the same raster grid as the CTP product.");
        }
    }

    private static Band band(Product source, String name) {
        return require(source.getBand(name), source, name);
    }

    private static TiePointGrid grid(Product source, String name) {
        return require(source.getTiePointGrid(name), source, name);
    }

    private static <T extends RasterDataNode> T require(T raster, Product source, String name) {
        if (raster == null) {
            throw new OperatorException("OLCI CTH requires " + name + " in " + source.getName() + ".");
        }
        return raster;
    }

    public static class Spi extends OperatorSpi {
        public Spi() {
            super(IdepixOlciCloudTopHeightOp.class);
        }
    }
}
