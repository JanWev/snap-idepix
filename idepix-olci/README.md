# IdePix OLCI 14.0.1-SNAPSHOT

This update uses a fitted cloud-first projection for cloud shadows and adds an always-computed cirrus candidate flag. It applies to Sentinel-3 OLCI full-resolution (EFR) and reduced-resolution (ERR) Level-1B products. [SNAP operator help](src/main/javahelp/org/esa/snap/idepix/olci/docs/olci/OlciProcessorDescription.html)

## Cloud shadows

**Compute cloud shadow** is enabled by default and runs the following sequence.

1. Derive per-pixel cloud-top height (CTH) from the retrieved cloud-top pressure (CTP), sea-level pressure and atmospheric temperature profiles. Correct CTH camera seams before using the heights for projection.
2. Label four-connected clouds across the input product and use the median of each cloud’s valid corrected heights as its initial casting height. Evaluate up to 128 cloud pixels at offsets of 0, ±500, ±1,000 and ±1,500 m. Score the projected samples against spectrally dark patches. Keep the median when there are fewer than 16 usable samples or the best offset has fewer than four dark hits or improves on the unshifted projection by fewer than three hits.
3. Project each cloud pixel toward the ground using its local Sun and viewing angles to account for parallax across the swath. Update the displacement using terrain elevation at the projected position. The projection covers an interval from 300 m above the fitted cloud top to 30% of its height above ground below the top, with the below-top allowance limited to 600–1,500 m and clipped at ground level.
4. Compare projected pixels against clear, same-surface reference pixels. Use Oa01 over water and the combined Oa11/Oa17 darkening over land. Use the Oa08/Oa11 spectral shape to select comparable land references. A near ring samples offsets of 3–5 pixels and a wider ring samples offsets of 16–32 pixels at four-pixel intervals when the near ring cannot separate a broad shadow from its background. Each ring requires at least eight valid reference samples. Coastline, snow or ice, cloud and invalid pixels are excluded as candidates and references.
5. Fill short gaps between spectrally similar matches. Grow supported seeds into side-adjacent dark pixels of the same surface type, up to four pixels at full resolution and one at reduced resolution. Each added pixel must have a cloud within 48 full-resolution or 12 reduced-resolution pixels along its corrected projection direction. The result is included in `IDEPIX_CLOUD_SHADOW`.

The height fit reads the whole input cloud mask. Run comparisons on the same input extent because cropping before processing can split clouds and change the fitted heights. Whole-product preparation increases the memory needed for cloud-shadow processing.

## Cloud-top height and camera seams

The seam correction uses the Level-1B detector indices to locate camera transitions. It estimates the pressure or height step from neighbouring rows where cloud crosses the transition and Oa12 reflectance is similar. It uses a median step with a minimum support count and a dispersion check, then applies opposite corrections to the two edges. The correction tapers to zero within 16 pixels on each side at full resolution or four pixels at reduced resolution. CTH and CTP use separate limits in metres and hPa.

- **Write cloud-top height** (`outputCth`) exports the seam-corrected `cth` band in metres for cloudy pixels. This is the corrected retrieval used to initialise the shadow fit. The fitted casting height is internal.
- **Write cloud-top pressure** (`outputCtp`) exports the original `ctp` and the filtered `ctp_cirrus`, both in hPa.
- The standalone `Idepix.Olci.Cth` operator can derive CTH from an existing CTP export and aligned Level-1B input. Use `-PcorrectCthSeams=false` on that operator to export raw derived heights for comparison.
- The O₂A harmonized-radiance setting controls the inputs to cloud classification. The CTP retrieval uses harmonized O₂A transmittances in both settings.

## Cirrus candidate flag

`IDEPIX_CIRRUS` is produced independently of the cloud flag. Its mask appears directly after `IDEPIX_MOUNTAIN_SHADOW`, before the copied Level-1 quality masks. The raw CTP is seam-corrected in hPa and filtered using a 3 × 3 median. Invalid centre pixels stay invalid and missing neighbours are skipped.

| Surface rule | Cirrus candidate |
| --- | --- |
| Land and coastline | Filtered CTP strictly below 490 hPa |
| Water | Filtered CTP strictly below `cirrusWaterThreshold` (420 hPa by default) and Oa21 reflectance at least `cirrusWaterMinReflectance` (0.02 by default) |

The water rule applies to pixels classified as water, flagged as fresh inland water in the Level-1 product, or with a green/NIR water index above 0.1. The index is `(Oa06 − Oa17) / (Oa06 + Oa17)` for finite, nonnegative top-of-atmosphere reflectances with a positive sum. This rule affects the cirrus test only. The surface flags retain their original definitions. The reflectance floor screens very dark water and can also remove weak cirrus candidates over water.

### Migrating trial graphs

Remove `cloudShadowScenario`, `useSpectralCloudShadowMatching`, `useOlciSpecificShadowBands`, `growCloudShadowPatches`, `correctCthSeams` and `computeCirrus` from trial `Idepix.Olci` parameter sets. Keep `computeCloudShadow` if you want to disable cloud shadows, and use the two water cirrus thresholds to override their defaults. Growth is part of the existing cloud-shadow bit. The cirrus flag uses bit 13 in `pixel_classif_flags`.

## Review checks

- On a Sentinel-3A EFR granule acquired on 6 August 2019 at 12:42:42 UTC, the snapshot and final pre-snapshot build matched all 143,360 classification flag samples from the last trial build at the same 420 hPa water cutoff. The comparison used a 448 × 320 window at (1600, 3008) within a 1024 × 768 subset starting at (1408, 2784).
- In a visual comparison of three shadow methods on the full granule, the fitted cloud-first method covered 1,370 of 3,024 manually marked pixels in a narrow shadow core. The two comparison methods covered 1,070 and 1,118 pixels. None flagged pixels inside the two marked dark-water controls. These samples do not establish scene-wide accuracy.
- At camera boundary 3–4 in the same granule, seam correction reduced the median height jump from 1,722 m to 1,140 m across 1,182 cloudy crossings. The combined pressure correction and median filter reduced the corresponding median absolute pressure jump from 154 to 31 hPa. These are measurements of spatial continuity.
- The OLCI unit suite covers geometric projection, spectral matching, patch growth, seam correction, pressure filtering, cirrus thresholds and mask ordering.

Build and test the OLCI installer from the repository root with `mvn -pl idepix-olci package`.
