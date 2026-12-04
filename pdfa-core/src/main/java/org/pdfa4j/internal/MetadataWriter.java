// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j.internal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.GregorianCalendar;
import javax.xml.transform.TransformerException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.common.PDMetadata;
import org.apache.xmpbox.XMPMetadata;
import org.apache.xmpbox.type.BadFieldValueException;
import org.apache.xmpbox.xml.XmpSerializer;
import org.pdfa4j.Conformance;
import org.pdfa4j.DocumentMetadata;

/** Writes the Info dictionary and the XMP packet from the same values. */
public final class MetadataWriter {

    private static final String PRODUCER = "pdfa4j";

    private MetadataWriter() {}

    public static void write(PDDocument document, DocumentMetadata metadata, Conformance conformance,
            Instant now) throws IOException {
        // The Info dictionary keeps whole seconds only, so the XMP gets the same instant.
        var date = GregorianCalendar.from(now.truncatedTo(ChronoUnit.SECONDS).atZone(ZoneOffset.UTC));
        var title = metadata.title();

        var info = document.getDocumentInformation();
        info.setProducer(PRODUCER);
        info.setCreationDate(date);
        info.setModificationDate(date);
        if (title != null) {
            info.setTitle(title);
        }

        try {
            var xmp = XMPMetadata.createXMPMetadata();
            var id = xmp.createAndAddPDFAIdentificationSchema();
            id.setPart(3);
            id.setConformance(conformance == Conformance.PDFA_3U ? "U" : "B");
            xmp.createAndAddAdobePDFSchema().setProducer(PRODUCER);
            var basic = xmp.createAndAddXMPBasicSchema();
            basic.setCreateDate(date);
            basic.setModifyDate(date);
            basic.setMetadataDate(date);
            if (title != null) {
                xmp.createAndAddDublinCoreSchema().setTitle(title);
            }
            var out = new ByteArrayOutputStream();
            new XmpSerializer().serialize(xmp, out, true);
            var stream = new PDMetadata(document);
            stream.importXMPMetadata(out.toByteArray());
            document.getDocumentCatalog().setMetadata(stream);
        } catch (BadFieldValueException | TransformerException e) {
            throw new IOException("Cannot write the XMP metadata", e);
        }
    }
}
