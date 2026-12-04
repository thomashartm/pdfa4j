// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

/** The PDF/A-3 level that the PDF claims and that the validator checks. */
public enum Conformance {
    /** Level U: like level B, and all text can be searched and copied. */
    PDFA_3U,
    /** Level B: the pages always look the same. */
    PDFA_3B
}
