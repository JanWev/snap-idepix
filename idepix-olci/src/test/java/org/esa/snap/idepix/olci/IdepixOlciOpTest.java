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

import org.esa.snap.core.datamodel.Mask;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.GPF;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.OperatorSpiRegistry;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.junit.Test;

import java.awt.Color;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class IdepixOlciOpTest {

    @Test
    public void testOperatorSpiIsLoaded() {
        OperatorSpiRegistry registry = GPF.getDefaultInstance().getOperatorSpiRegistry();
        OperatorSpi operatorSpi = registry.getOperatorSpi("Idepix.Olci");
        assertNotNull(operatorSpi);
        assertEquals("Idepix.Olci", operatorSpi.getOperatorAlias());
        assertNotNull(operatorSpi.getOperatorDescriptor());
        assertSame(operatorSpi.getOperatorClass(), operatorSpi.getOperatorDescriptor().getOperatorClass());
    }

    @Test
    public void exposesCirrusThresholdsAndTheCloudShadowSwitch() {
        var descriptor = new IdepixOlciOp.Spi().getOperatorDescriptor();
        List<String> parameters = Arrays.stream(descriptor.getParameterDescriptors())
                .map(parameter -> parameter.getName())
                .toList();
        assertTrue(parameters.containsAll(List.of("computeCloudShadow",
                "cirrusWaterThreshold", "cirrusWaterMinReflectance")));
        for (String removed : List.of("cloudShadowScenario", "useSpectralCloudShadowMatching", "useOlciSpecificShadowBands",
                "growCloudShadowPatches", "correctCthSeams", "computeCirrus")) {
            assertFalse(removed, parameters.contains(removed));
        }
    }

    @Test
    public void defaultsTo420HpaForCirrusOverWater() throws NoSuchFieldException {
        assertEquals("420", IdepixOlciOp.class.getDeclaredField("cirrusWaterThreshold")
                .getAnnotation(Parameter.class).defaultValue());
        assertEquals("420", IdepixOlciPostProcessOp.class.getDeclaredField("cirrusWaterThreshold")
                .getAnnotation(Parameter.class).defaultValue());
    }

    @Test
    public void insertsCirrusAfterTheOtherIdepixMasksAndBeforeLevelOneMasks() {
        Product product = new Product("test", "OLCI", 1, 1);
        product.getFlagCodingGroup().add(IdepixOlciUtils.createOlciFlagCoding());
        product.getMaskGroup().add(Mask.BandMathsType.create("quality_land", "", 1, 1, "true", Color.RED, 0.5));

        IdepixOlciUtils.setupOlciClassifBitmask(product, 440, 0.02f);

        String[] masks = product.getMaskGroup().getNodeNames();
        assertArrayEquals(new String[]{"IDEPIX_MOUNTAIN_SHADOW", "IDEPIX_CIRRUS", "quality_land"},
                Arrays.copyOfRange(masks, masks.length - 3, masks.length));
    }

}
