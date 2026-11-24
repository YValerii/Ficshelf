package com.ffreader.api.service;

public enum ParseMode {
    /** Delete every chapter, the PDF and translated text, then load the whole story again. */
    FULL,
    /** Keep the chapters already loaded and fetch only the ones that are missing or new. */
    MISSING
}
