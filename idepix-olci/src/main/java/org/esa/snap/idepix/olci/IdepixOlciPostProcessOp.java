package org.esa.snap.idepix.olci;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.gpf.*;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.esa.snap.core.gpf.annotations.SourceProduct;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.core.util.RectangleExtender;
import org.esa.snap.idepix.core.IdepixConstants;
import org.esa.snap.idepix.core.operators.CloudBuffer;
import org.esa.snap.idepix.core.util.IdepixIO;
import org.esa.snap.idepix.core.util.IdepixUtils;

import java.awt.*;
import java.util.HashMap;
import java.util.Map;

/**
 * Operator used to consolidate IdePix classification flag for OLCI:
 * - cloud buffer
 *
 * @author olafd
 */
@OperatorMetadata(alias = "Idepix.Olci.Postprocess",
        version = "3.0",
        internal = true,
        authors = "Olaf Danne",
        copyright = "(c) 2016 by Brockmann Consult",
        description = "Refines the OLCI pixel classification over both land and water.")
public class IdepixOlciPostProcessOp extends Operator {

    @Parameter(defaultValue = "true",
            label = " Compute a cloud buffer",
            description = " Compute a cloud buffer")
    private boolean computeCloudBuffer;

    @Parameter(defaultValue = "2", interval = "[0,100]",
            description = "The width of a cloud 'safety buffer' around a pixel which was classified as cloudy.",
            label = "Width of cloud buffer (# of pixels)")
    private int cloudBufferWidth;

    @Parameter(defaultValue = "true", label = " Compute mountain shadow")
    private boolean computeMountainShadow;

    @Parameter(label = " Extent of mountain shadow", defaultValue = "0.9", interval = "[0,1]",
            description = "Extent of mountain shadow detection")
    private double mntShadowExtent;

    @Parameter(defaultValue = "false",
            label = " Compute cloud shadow",
            description = " Compute cloud shadow with latest 'fronts' algorithm. Requires CTP product.")
    private boolean computeCloudShadow;

    @Parameter(defaultValue = "A", valueSet = {"A", "B", "C", "D"})
    private String cloudShadowScenario;

    @Parameter(defaultValue = "false")
    private boolean useSpectralCloudShadowMatching;

    @Parameter(defaultValue = "false")
    private boolean useOlciSpecificShadowBands;

    @Parameter(defaultValue = "false")
    private boolean growCloudShadowPatches;

    @Parameter(defaultValue = "440")
    private double cirrusWaterThreshold;

    @Parameter(defaultValue = "0.02", interval = "(0,1]")
    private float cirrusWaterMinReflectance;

    @SourceProduct(alias = "l1b")
    private Product l1bProduct;

    @SourceProduct(alias = "olciCloud")
    private Product olciCloudProduct;

    @SourceProduct(alias = "ctp", optional = true,
    description = "Must contain a band with the name 'ctp'.")
    private Product ctpProduct;

    @SourceProduct(alias = "cth", optional = true)
    private Product cthProduct;

    @SourceProduct(alias = "filteredCtp", optional = true)
    private Product filteredCtpProduct;

    @SourceProduct(alias = "rhotoa", optional = true)
    private Product reflectanceProduct;

    private Band origCloudFlagBand;

    private Band ctpBand;
    private Band cthBand;
    private Band filteredPressureBand;
    private Band cirrusReflectanceBand;
    private Band cirrusGreenReflectanceBand;
    private Band cirrusNirReflectanceBand;
    private Band cirrusQualityFlagBand;
    private Band waterReflectanceBand;
    private Band nirReflectanceBand;
    private Band redReflectanceBand;
    private Band redEdgeReflectanceBand;
    private TiePointGrid szaTPG;
    private TiePointGrid saaTPG;
    private TiePointGrid ozaTPG;
    private TiePointGrid oaaTPG;
    private TiePointGrid slpTPG;
    private TiePointGrid[] temperatureProfileTPGs;
    private Band altBand;
    private Band mountainShadowFlagBand;

    private GeoCoding geoCoding;

    private RectangleExtender rectExtender;
    private RectangleExtender spectralRectExtender;
    private RectangleExtender spectralCandidateExtender;
    private int spectralSearchRadius;
    private int growthSteps;
    private int growthSearchRadius;
    private volatile IdepixOlciCloudObjectHeights objectHeights;

    @Override
    public void initialize() throws OperatorException {
        Product postProcessedCloudProduct = IdepixIO.createCompatibleTargetProduct(olciCloudProduct,
                "postProcessedCloud",
                "postProcessedCloud",
                true);

        geoCoding = l1bProduct.getSceneGeoCoding();

        if (computeCloudShadow && (ctpProduct == null || !ctpProduct.containsBand("ctp"))) {
            throw new OperatorException("Cloud shadow computation needs a CTP product containing a band named 'ctp'.");
        }

        origCloudFlagBand = olciCloudProduct.getBand(IdepixConstants.CLASSIF_BAND_NAME);

        szaTPG = l1bProduct.getTiePointGrid("SZA");
        saaTPG = l1bProduct.getTiePointGrid("SAA");
        ozaTPG = l1bProduct.getTiePointGrid("OZA");
        oaaTPG = l1bProduct.getTiePointGrid("OAA");
        slpTPG = l1bProduct.getTiePointGrid("sea_level_pressure");

        final Band latBand = l1bProduct.getBand(IdepixOlciConstants.OLCI_LATITUDE_BAND_NAME);
        final Band lonBand = l1bProduct.getBand(IdepixOlciConstants.OLCI_LONGITUDE_BAND_NAME);
        altBand = l1bProduct.getBand(IdepixOlciConstants.OLCI_ALTITUDE_BAND_NAME);

        temperatureProfileTPGs = new TiePointGrid[IdepixOlciConstants.referencePressureLevels.length];
        for (int i = 0; i < IdepixOlciConstants.referencePressureLevels.length; i++) {
            temperatureProfileTPGs[i] =
                    l1bProduct.getTiePointGrid("atmospheric_temperature_profile_pressure_level_" + (i + 1));
        }

        if (computeMountainShadow) {
            ensureBandsAreCopied(l1bProduct, olciCloudProduct, latBand.getName(), lonBand.getName(), altBand.getName());
            Map<String, Object> mntShadowParams = new HashMap<>();
            mntShadowParams.put("mntShadowExtent", mntShadowExtent);

            HashMap<String, Product> input = new HashMap<>();
            input.put("l1b", l1bProduct);
            final Product mountainShadowProduct = GPF.createProduct(
                    OperatorSpi.getOperatorAlias(IdepixOlciMountainShadowOp.class), mntShadowParams, input);
            mountainShadowFlagBand = mountainShadowProduct.getBand(
                    IdepixOlciMountainShadowOp.MOUNTAIN_SHADOW_FLAG_BAND_NAME);
        }

        Rectangle sceneBounds = new Rectangle(l1bProduct.getSceneRasterWidth(), l1bProduct.getSceneRasterHeight());
        if (computeCloudShadow) {
            ctpBand = ctpProduct.getBand("ctp");
            if (cthProduct != null) {
                cthBand = cthProduct.getBand(IdepixOlciCloudTopHeightOp.CTH_BAND_NAME);
                if (cthBand == null) {
                    throw new OperatorException("Cloud shadow computation needs the cth band from the CTH product.");
                }
            }
            if (useSpectralCloudShadowMatching) {
                waterReflectanceBand = getShadowReflectanceBand(useOlciSpecificShadowBands ? "Oa01" : "Oa06");
                nirReflectanceBand = getShadowReflectanceBand("Oa17");
                if (useOlciSpecificShadowBands) {
                    redReflectanceBand = getShadowReflectanceBand("Oa08");
                    redEdgeReflectanceBand = getShadowReflectanceBand("Oa11");
                }
                boolean reducedResolution = IdepixOlciUtils.isReducedResolution(l1bProduct);
                if (useOlciSpecificShadowBands && growCloudShadowPatches) {
                    growthSteps = reducedResolution ? 1 : 4;
                    growthSearchRadius = reducedResolution ? 12 : 48;
                }
                int halo = spectralHalo();
                int radius = IdepixOlciCloudShadowMatcher.REFERENCE_RADIUS + halo;
                spectralCandidateExtender = new RectangleExtender(sceneBounds, halo, halo);
                spectralRectExtender = new RectangleExtender(sceneBounds, radius, radius);
                spectralSearchRadius = reducedResolution ? 32 : 128;
            }
            if (!"A".equals(cloudShadowScenario) && (cthBand == null || !useOlciSpecificShadowBands
                    || !useSpectralCloudShadowMatching)) {
                throw new OperatorException("Cloud shadow scenarios B–D need corrected CTH and OLCI spectral matching.");
            }
        }

        int cloudShadowExtent = l1bProduct.getName().contains("FR____") ? 64 : 16;
        if (spectralSearchRadius > 0) {
            cloudShadowExtent = spectralSearchRadius + spectralHalo();
        }
        int extent = computeCloudShadow ? cloudShadowExtent : computeCloudBuffer ? cloudBufferWidth : 0;
        rectExtender = new RectangleExtender(sceneBounds, extent, extent);

        ProductUtils.copyBand(IdepixConstants.CLASSIF_BAND_NAME, olciCloudProduct, postProcessedCloudProduct, false);
        if (filteredCtpProduct != null) {
            filteredPressureBand = IdepixOlciUtils.requireBand(filteredCtpProduct, IdepixOlciCtpFilterOp.FILTERED_CTP_BAND);
            Product reflectances = reflectanceProduct == null
                    ? IdepixOlciUtils.computeRadiance2ReflectanceProduct(l1bProduct) : reflectanceProduct;
            cirrusReflectanceBand = IdepixOlciUtils.requireBand(reflectances, "Oa21_reflectance");
            cirrusGreenReflectanceBand = IdepixOlciUtils.requireBand(reflectances, "Oa06_reflectance");
            cirrusNirReflectanceBand = IdepixOlciUtils.requireBand(reflectances, "Oa17_reflectance");
            cirrusQualityFlagBand = IdepixOlciUtils.requireBand(l1bProduct, IdepixOlciConstants.OLCI_QUALITY_FLAGS_BAND_NAME);
            IdepixOlciUtils.addCirrusFlag(postProcessedCloudProduct, cirrusWaterThreshold, cirrusWaterMinReflectance,
                    postProcessedCloudProduct.getMaskGroup().getNodeCount());
        }
        setTargetProduct(postProcessedCloudProduct);
    }

    private int spectralHalo() {
        // A seed needs one neighbour, and the original mask uses a separate gap-fill radius.
        return IdepixOlciCloudShadowFronts.GAP_RADIUS + (growthSteps > 0 ? growthSteps + 1 : 0);
    }

    private Band getShadowReflectanceBand(String bandName) {
        Band band = reflectanceProduct == null ? null : reflectanceProduct.getBand(bandName + "_reflectance");
        if (band == null) {
            throw new OperatorException("Spectral cloud shadow matching needs the " + bandName + " reflectance band.");
        }
        return band;
    }

    private IdepixOlciCloudObjectHeights getObjectHeights() {
        if ("A".equals(cloudShadowScenario)) return null;
        synchronized (this) {
            if (objectHeights == null) {
                Rectangle scene = new Rectangle(origCloudFlagBand.getRasterWidth(), origCloudFlagBand.getRasterHeight());
                Tile flags = getSourceTile(origCloudFlagBand, scene);
                Tile cth = getSourceTile(cthBand, scene);
                IdepixOlciCloudObjectHeights.HeightFit fitter = null;
                if ("D".equals(cloudShadowScenario)) {
                    var matcher = createMatcher(flags, scene);
                    fitter = forwardProjection(getSourceTile(altBand, scene)).fitter(cth, matcher);
                }
                objectHeights = new IdepixOlciCloudObjectHeights(flags, cth, fitter, this::checkForCancellation);
            }
            return objectHeights;
        }
    }

    private IdepixOlciForwardCloudShadow forwardProjection(Tile terrain) {
        return new IdepixOlciForwardCloudShadow(geoCoding, szaTPG, saaTPG, ozaTPG, oaaTPG, terrain,
                spectralSearchRadius);
    }

    private IdepixOlciCloudShadowMatcher createMatcher(Tile referenceFlags, Rectangle rectangle) {
        return new IdepixOlciCloudShadowMatcher(referenceFlags,
                getSourceTile(waterReflectanceBand, rectangle), getSourceTile(nirReflectanceBand, rectangle),
                useOlciSpecificShadowBands ? getSourceTile(redReflectanceBand, rectangle) : null,
                useOlciSpecificShadowBands ? getSourceTile(redEdgeReflectanceBand, rectangle) : null);
    }

    private void ensureBandsAreCopied(Product source, Product target, String... bandNames) {
        for (String bandName : bandNames) {
            if (!target.containsBand(bandName)) {
                ProductUtils.copyBand(bandName, source, target, true);
            }
        }
    }

    @Override
    public void computeTile(Band targetBand, final Tile targetTile, ProgressMonitor pm) throws OperatorException {
        Rectangle targetRectangle = targetTile.getRectangle();
        final Rectangle srcRectangle = rectExtender.extend(targetRectangle);

        final Tile sourceFlagTile = getSourceTile(origCloudFlagBand, srcRectangle);

        for (int y = srcRectangle.y; y < srcRectangle.y + srcRectangle.height; y++) {
            checkForCancellation();
            for (int x = srcRectangle.x; x < srcRectangle.x + srcRectangle.width; x++) {

                if (targetRectangle.contains(x, y)) {
                    boolean isCloud = sourceFlagTile.getSampleBit(x, y, IdepixConstants.IDEPIX_CLOUD);
                    combineFlags(x, y, sourceFlagTile, targetTile);
                    if (isCloud) {
                        targetTile.setSample(x, y, IdepixConstants.IDEPIX_SNOW_ICE, false);   // necessary??
                    }
                }
            }
        }

        if (computeCloudBuffer) {
            CloudBuffer.setCloudBuffer(targetTile, srcRectangle, sourceFlagTile, cloudBufferWidth);
            for (int y = targetRectangle.y; y < targetRectangle.y + targetRectangle.height; y++) {
                checkForCancellation();
                for (int x = targetRectangle.x; x < targetRectangle.x + targetRectangle.width; x++) {
                    IdepixUtils.consolidateCloudAndBuffer(targetTile, x, y);
                }
            }
        }

        if (computeCloudShadow) {
            IdepixOlciCloudObjectHeights heights = getObjectHeights();
            Tile szaTile = getSourceTile(szaTPG, srcRectangle);
            Tile saaTile = getSourceTile(saaTPG, srcRectangle);
            Tile ozaTile = getSourceTile(ozaTPG, srcRectangle);
            Tile oaaTile = getSourceTile(oaaTPG, srcRectangle);
            Tile cthTile = cthBand == null ? null : getSourceTile(cthBand, srcRectangle);
            Tile ctpTile = cthTile == null ? getSourceTile(ctpBand, srcRectangle) : null;
            Tile slpTile = cthTile == null ? getSourceTile(slpTPG, srcRectangle) : null;
            Rectangle candidateRectangle = spectralCandidateExtender == null
                    ? targetRectangle : spectralCandidateExtender.extend(targetRectangle);
            Tile altTile = getSourceTile(altBand, candidateRectangle);

            Tile[] temperatureProfileTPGTiles = new Tile[cthTile == null ? temperatureProfileTPGs.length : 0];
            for (int i = 0; i < temperatureProfileTPGTiles.length; i++) {
                temperatureProfileTPGTiles[i] = getSourceTile(temperatureProfileTPGs[i], srcRectangle);
            }

            // CloudShadowFronts was modified for OLCI:
            // - more advanced CTH computation
            // - use of 'apparent sun azimuth angle
            IdepixOlciCloudShadowFronts cloudShadowFronts = new IdepixOlciCloudShadowFronts(geoCoding,
                    szaTile, saaTile,
                    ozaTile, oaaTile,
                    ctpTile, slpTile, cthTile,
                    temperatureProfileTPGTiles,
                    altTile, heights);
            if (spectralRectExtender != null) {
                Rectangle reflectanceRectangle = spectralRectExtender.extend(targetRectangle);
                Tile referenceFlags = srcRectangle.contains(reflectanceRectangle)
                        ? sourceFlagTile : getSourceTile(origCloudFlagBand, reflectanceRectangle);
                IdepixOlciCloudShadowMatcher matcher = createMatcher(referenceFlags, reflectanceRectangle);
                byte[][] forwardCandidates = ("C".equals(cloudShadowScenario) || "D".equals(cloudShadowScenario))
                        ? forwardProjection(getSourceTile(altBand, srcRectangle)).candidates(
                        candidateRectangle, heights, this::checkForCancellation) : null;
                cloudShadowFronts.computeSpectralCloudShadow(sourceFlagTile, targetTile, matcher,
                        spectralSearchRadius, growthSteps, growthSearchRadius, forwardCandidates);
            } else {
                cloudShadowFronts.computeCloudShadow(sourceFlagTile, targetTile);
            }
        }

        if (computeMountainShadow) {
            final Tile mountainShadowFlagTile = getSourceTile(mountainShadowFlagBand, targetRectangle);
            for (int y = targetRectangle.y; y < targetRectangle.y + targetRectangle.height; y++) {
                checkForCancellation();
                for (int x = targetRectangle.x; x < targetRectangle.x + targetRectangle.width; x++) {
                    final boolean mountainShadow = mountainShadowFlagTile.getSampleInt(x, y) > 0;
                    targetTile.setSample(x, y, IdepixOlciConstants.IDEPIX_MOUNTAIN_SHADOW, mountainShadow);
                }
            }
        }

        if (filteredPressureBand != null) {
            Tile filteredPressure = getSourceTile(filteredPressureBand, targetRectangle);
            Tile cirrusReflectance = getSourceTile(cirrusReflectanceBand, targetRectangle);
            Tile greenReflectance = getSourceTile(cirrusGreenReflectanceBand, targetRectangle);
            Tile nirReflectance = getSourceTile(cirrusNirReflectanceBand, targetRectangle);
            Tile qualityFlags = getSourceTile(cirrusQualityFlagBand, targetRectangle);
            for (int y = targetRectangle.y; y < targetRectangle.y + targetRectangle.height; y++) {
                checkForCancellation();
                for (int x = targetRectangle.x; x < targetRectangle.x + targetRectangle.width; x++) {
                    boolean landOrCoast = sourceFlagTile.getSampleBit(x, y, IdepixConstants.IDEPIX_LAND)
                            || sourceFlagTile.getSampleBit(x, y, IdepixConstants.IDEPIX_COASTLINE);
                    boolean inlandWater = qualityFlags.getSampleBit(x, y, IdepixOlciConstants.L1_F_FRESH_INLAND_WATER);
                    boolean water = !landOrCoast || inlandWater || isWaterByNdwi(
                            greenReflectance.getSampleDouble(x, y), nirReflectance.getSampleDouble(x, y));
                    boolean cirrus = isCirrusCandidate(filteredPressure.getSampleDouble(x, y),
                            cirrusReflectance.getSampleFloat(x, y), water,
                            cirrusWaterThreshold, cirrusWaterMinReflectance);
                    targetTile.setSample(x, y, IdepixOlciConstants.IDEPIX_CIRRUS, cirrus);
                }
            }
        }
    }

    static boolean isWaterByNdwi(double green, double nir) {
        double sum = green + nir;
        return green >= 0 && nir >= 0 && sum > 0 && Double.isFinite(sum) && (green - nir) / sum > 0.1;
    }

    static boolean isCirrusCandidate(double pressure, float reflectance, boolean water,
                                     double waterThreshold, float minimumReflectance) {
        double threshold = water ? waterThreshold : IdepixOlciCtpFilterOp.LAND_CIRRUS_THRESHOLD_HPA;
        return IdepixOlciCtpFilterOp.isCirrus(pressure, threshold)
                && (!water || (Float.isFinite(reflectance) && reflectance >= minimumReflectance));
    }

    private void combineFlags(int x, int y, Tile sourceFlagTile, Tile targetTile) {
        int sourceFlags = sourceFlagTile.getSampleInt(x, y);
        int computedFlags = targetTile.getSampleInt(x, y);
        targetTile.setSample(x, y, sourceFlags | computedFlags);
    }

    /**
     * The Service Provider Interface (SPI) for the operator.
     * It provides operator meta-data and is a factory for new operator instances.
     */
    public static class Spi extends OperatorSpi {

        public Spi() {
            super(IdepixOlciPostProcessOp.class);
        }
    }

}
