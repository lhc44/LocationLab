package com.locationlab.android;

import java.text.Normalizer;
import java.util.Locale;

final class PlaceSearch {
    private PlaceSearch() {}

    static boolean matches(String name, String address, String query) {
        String key = normalize(query);
        String title = normalize(name);
        String detail = normalize(address);
        if (title.contains(key) || detail.contains(key)) return true;
        // Allow omitted characters in longer names without making short searches overly broad.
        return key.length() >= 4 && (orderedMatch(title, key) || orderedMatch(detail, key));
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[\\p{P}\\p{Z}\\s]", "");
    }

    private static boolean orderedMatch(String value, String query) {
        int position = 0;
        for (int i = 0; i < query.length(); i++) {
            int next = value.indexOf(query.charAt(i), position);
            if (next < 0 || (i > 0 && next - position > 3)) return false;
            position = next + 1;
        }
        return true;
    }
}
