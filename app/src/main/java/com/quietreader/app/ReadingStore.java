package com.quietreader.app;

import android.content.Context;
import android.content.SharedPreferences;

/** Persists the logical character offset of the current page, tied to a fingerprint of the reading text. */
final class ReadingStore {
    private final SharedPreferences prefs;
    private final int fingerprint;

    ReadingStore(Context context, String text) {
        prefs = context.getSharedPreferences("reading", Context.MODE_PRIVATE);
        fingerprint = text.hashCode();
    }

    int load(int textLength) {
        if (prefs.getInt("fingerprint", 0) != fingerprint) return 0;
        return Math.max(0, Math.min(prefs.getInt("offset", 0), Math.max(0, textLength - 1)));
    }

    void save(int offset) {
        prefs.edit().putInt("fingerprint", fingerprint).putInt("offset", offset).apply();
    }
}
