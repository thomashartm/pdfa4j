// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.Objects;

/** A finished PDF with the validator's report. */
public final class ArchiveResult {

    private final byte[] pdf;
    private final ValidationReport validation;
    private final List<String> actions;

    ArchiveResult(byte[] pdf, ValidationReport validation, List<String> actions) {
        this.pdf = Objects.requireNonNull(pdf, "pdf");
        this.validation = Objects.requireNonNull(validation, "validation");
        this.actions = List.copyOf(actions);
    }

    public void writeTo(OutputStream out) throws IOException {
        out.write(pdf);
    }

    public ValidationReport validation() {
        return validation;
    }

    public List<String> actions() {
        return actions;
    }
}
