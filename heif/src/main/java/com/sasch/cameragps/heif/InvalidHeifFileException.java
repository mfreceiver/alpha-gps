package com.sasch.cameragps.heif;

import java.io.IOException;

/** libheif identified invalid or unsupported file input. */
public final class InvalidHeifFileException extends IOException {
    public InvalidHeifFileException(String message) { super(message); }
}
