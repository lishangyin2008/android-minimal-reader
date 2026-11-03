package com.quietreader.app;

import android.graphics.Color;

/** App chrome palette (shelf, nav, sources, search, settings, reader menu). Reading paper themes live in ReaderView. */
final class Palette {
    final boolean dark;
    final int background, ink, muted, glass, rim, paper;
    /** Blue accent, text/icons on it, selected-row fill, secondary fill, hairline, scrim, error colour. */
    final int accent, onAccent, selected, field, hairline, scrim, danger;
    Palette(boolean dark) {
        this.dark = dark;
        background = Color.parseColor(dark ? "#10151E" : "#F7F9FC");
        ink = Color.parseColor(dark ? "#EDF2F8" : "#182230");
        muted = Color.parseColor(dark ? "#9AAAC0" : "#68778D");
        glass = Color.parseColor(dark ? "#B01A2230" : "#B8FFFFFF");
        rim = Color.parseColor(dark ? "#40B8CCE6" : "#D9FFFFFF");
        paper = Color.parseColor(dark ? "#1A2230" : "#FFFFFF");
        accent = Color.parseColor(dark ? "#76A7FF" : "#3478F6");
        onAccent = Color.parseColor(dark ? "#10151E" : "#FFFFFF");
        selected = Color.parseColor(dark ? "#233958" : "#E8F0FF");
        field = Color.parseColor(dark ? "#222C3D" : "#EEF2F8");
        hairline = Color.parseColor(dark ? "#33EDF2F8" : "#29182230");
        scrim = Color.parseColor(dark ? "#99070B12" : "#66182230");
        danger = Color.parseColor(dark ? "#FF8A80" : "#C5362B");
    }
}
