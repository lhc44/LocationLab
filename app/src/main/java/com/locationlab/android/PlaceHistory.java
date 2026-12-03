package com.locationlab.android;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

final class PlaceHistory {
    static final int LIMIT = 200;
    private final List<Entry> entries = new ArrayList<>();

    record Entry(Geo.Place place, long selectedAt, long simulatedAt) {
        long lastUsed() { return Math.max(selectedAt, simulatedAt); }
    }

    void record(Geo.Place place, boolean simulated, long now) {
        Entry previous = null;
        for (int i = 0; i < entries.size(); i++) {
            if (!entries.get(i).place().detail().startsWith("模拟｜")
                    && entries.get(i).place().point().precise().equals(place.point().precise())) {
                previous = entries.remove(i);
                break;
            }
        }
        long selectedAt = simulated ? previous == null ? 0 : previous.selectedAt() : now;
        long simulatedAt = simulated ? now : previous == null ? 0 : previous.simulatedAt();
        entries.add(0, new Entry(place, selectedAt, simulatedAt));
        if (entries.size() > LIMIT) entries.remove(entries.size() - 1);
    }

    void recordRun(Geo.Place place, long now) {
        entries.removeIf(entry -> entry.simulatedAt() > 0 && now - entry.simulatedAt() < 60_000
                && entry.place().name().equals(place.name()) && entry.place().detail().equals(place.detail())
                && entry.place().point().precise().equals(place.point().precise()));
        entries.add(0, new Entry(place, 0, now));
        if (entries.size() > LIMIT) entries.remove(entries.size() - 1);
    }

    void restore(Entry entry) { if (entries.size() < LIMIT) entries.add(entry); }
    void remove(Entry entry) { entries.remove(entry); }
    void clear() { entries.clear(); }
    List<Entry> entries() { return Collections.unmodifiableList(entries); }

    List<Entry> matching(String query, int limit) {
        String needle = query.trim().toLowerCase(Locale.ROOT);
        List<Entry> results = new ArrayList<>();
        for (Entry entry : entries) {
            Geo.Place point = entry.place();
            String text = point.name() + " " + point.detail() + " " + point.point().display() + " " + point.point().precise();
            if (!text.toLowerCase(Locale.ROOT).contains(needle) && !PlaceSearch.matches(point.name(), point.detail(), needle)) continue;
            results.add(entry);
            if (results.size() >= limit) break;
        }
        return results;
    }
}
