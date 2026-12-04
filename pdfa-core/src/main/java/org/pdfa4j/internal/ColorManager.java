// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j.internal;

import java.io.IOException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.graphics.color.PDOutputIntent;

/** Adds the sRGB colour profile that PDF/A needs for device colours. */
public final class ColorManager {

    private static final String PROFILE = "sRGB2014.icc";

    private ColorManager() {}

    public static void addOutputIntent(PDDocument document) throws IOException {
        try (var in = ColorManager.class.getResourceAsStream(PROFILE)) {
            if (in == null) {
                throw new IOException("The colour profile " + PROFILE + " is missing from the library");
            }
            var intent = new PDOutputIntent(document, in);
            intent.setInfo("sRGB2014");
            intent.setOutputCondition("sRGB2014");
            intent.setOutputConditionIdentifier("sRGB2014");
            intent.setRegistryName("http://www.color.org");
            document.getDocumentCatalog().addOutputIntent(intent);
        }
    }
}
