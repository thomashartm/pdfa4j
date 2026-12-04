// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import java.io.IOException;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/** A finished PDF with the validator's report. */
public final class ArchiveResult {

    private final byte[] pdf;
    private final ValidationReport validation;
    private final List<String> actions;
    private final String sha256;

    ArchiveResult(byte[] pdf, ValidationReport validation, List<String> actions) {
        this.pdf = Objects.requireNonNull(pdf, "pdf");
        this.validation = Objects.requireNonNull(validation, "validation");
        this.actions = List.copyOf(actions);
        try {
            this.sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(pdf));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every JRE must provide SHA-256", e);
        }
    }

    public void writeTo(OutputStream out) throws IOException {
        out.write(pdf);
    }

    /** Lower-case hex SHA-256 of the bytes that {@link #writeTo} writes. */
    public String sha256() {
        return sha256;
    }

    public ValidationReport validation() {
        return validation;
    }

    public List<String> actions() {
        return actions;
    }
}
