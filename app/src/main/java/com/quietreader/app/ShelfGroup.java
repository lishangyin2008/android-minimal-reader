package com.quietreader.app;

import java.util.ArrayList;
import java.util.List;

/**
 * One shelf group. Pure data plus the name/order rules the store enforces, so the rules stay
 * unit-testable on a plain JVM. Field names are fixed for the shelf UI: {@link #id},
 * {@link #name}, {@link #order}.
 */
final class ShelfGroup {
    /** Id of the built-in bucket that holds every ungrouped book. Never stored in the table. */
    static final long UNGROUPED_ID = Book.UNGROUPED;
    /** Display name of the built-in bucket; reserved, so no user group may take it. */
    static final String UNGROUPED_NAME = "未分组";
    /** Longest accepted group name, in characters. */
    static final int MAX_NAME_LENGTH = 24;

    final long id;
    final String name;
    /** Position on the right-hand rail: 0 is the built-in bucket, 1..n follow in stored order. */
    final int order;

    ShelfGroup(long id, String name, int order) {
        this.id = id;
        this.name = name == null ? "" : name;
        this.order = Math.max(0, order);
    }

    /** The built-in bucket, synthesised on every read so id 0 always exists. */
    static ShelfGroup ungrouped() {
        return new ShelfGroup(UNGROUPED_ID, UNGROUPED_NAME, 0);
    }

    boolean isUngrouped() {
        return id == UNGROUPED_ID;
    }

    /**
     * Clean name accepted by create/rename, or null when it must be refused: blank, longer than
     * {@link #MAX_NAME_LENGTH}, carrying control characters (newlines, tabs), or shadowing the
     * reserved {@link #UNGROUPED_NAME}.
     */
    static String cleanName(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_NAME_LENGTH) return null;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < 0x20 || c == 0x7f) return null;
        }
        if (sameName(trimmed, UNGROUPED_NAME)) return null;
        return trimmed;
    }

    /** Case-insensitive comparison of two names, ignoring surrounding spaces. */
    static boolean sameName(String a, String b) {
        if (a == null || b == null) return false;
        return a.trim().equalsIgnoreCase(b.trim());
    }

    /**
     * Resolves the stored order after a reorder request: the requested ids come first, in the
     * order given, and every existing group left out of the request keeps its relative place at
     * the end. Unknown, duplicate and non-positive ids are dropped, so the result is always a
     * clean permutation of {@code existing} that the store can write back as 1..n.
     */
    static List<Long> planOrder(List<Long> requested, List<Long> existing) {
        List<Long> known = new ArrayList<>();
        if (existing != null) {
            for (Long id : existing) {
                if (id != null && id > 0 && !known.contains(id)) known.add(id);
            }
        }
        List<Long> order = new ArrayList<>(known.size());
        if (requested != null) {
            for (Long id : requested) {
                if (id == null || id <= 0) continue;
                if (known.contains(id) && !order.contains(id)) order.add(id);
            }
        }
        for (Long id : known) if (!order.contains(id)) order.add(id);
        return order;
    }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ShelfGroup)) return false;
        ShelfGroup group = (ShelfGroup) other;
        return id == group.id && order == group.order && name.equals(group.name);
    }

    @Override public int hashCode() {
        int result = (int) (id ^ (id >>> 32));
        result = 31 * result + name.hashCode();
        return 31 * result + order;
    }

    @Override public String toString() {
        return "ShelfGroup{id=" + id + ", name=" + name + ", order=" + order + '}';
    }
}
