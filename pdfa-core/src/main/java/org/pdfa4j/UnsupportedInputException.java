// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm
package org.pdfa4j;

public class UnsupportedInputException extends RuntimeException {

    public UnsupportedInputException(String message) {
        super(message);
    }

    public UnsupportedInputException(String message, Throwable cause) {
        super(message, cause);
    }
}
