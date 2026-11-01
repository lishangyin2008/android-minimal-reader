package com.quietreader.app;

import android.graphics.Color;

final class Palette {
    final boolean dark;
    final int background, ink, muted, glass, rim, paper;
    Palette(boolean dark) {
        this.dark = dark;
        background = Color.parseColor(dark ? "#191C1B" : "#F4EFE7");
        ink = Color.parseColor(dark ? "#E7E5DE" : "#303731");
        muted = Color.parseColor(dark ? "#ADB2AA" : "#777D73");
        glass = Color.parseColor(dark ? "#B0333835" : "#B8FFFDF8");
        rim = Color.parseColor(dark ? "#405E665F" : "#D9FFFFFF");
        paper = Color.parseColor(dark ? "#242925" : "#FBF7EE");
    }
}
