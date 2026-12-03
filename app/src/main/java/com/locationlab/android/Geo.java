package com.locationlab.android;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Geo {
    static final double MAP_LAT = 85.05112878;
    private static final String NUMBER = "[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)";
    private static final Pattern PAIR = Pattern.compile("^\\s*(" + NUMBER + ")(?:\\s*[,，;；]\\s*|\\s+)(" + NUMBER + ")\\s*$");

    record Point(double lat, double lon) {
        Point {
            if (!Double.isFinite(lat) || !Double.isFinite(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180) {
                throw new IllegalArgumentException("纬度须在 ±90° 内，经度须在 ±180° 内");
            }
        }

        String display() { return String.format(Locale.US, "%.5f, %.5f", lat, lon); }
        String precise() { return String.format(Locale.US, "%.7f,%.7f", lat, lon); }
    }

    record Place(String name, String detail, Point point, double zoom) {}
    record RoutePoint(Point point, long timeMillis, boolean breakBefore, int dwell, double speed, String label) {
        RoutePoint {
            if (dwell < 0 || dwell > 3600 || !Double.isFinite(speed) || speed < 0
                    || speed > 300 || (speed > 0 && speed < .1)) throw new IllegalArgumentException("无效的速度或停留时间");
            if (label == null) label = "";
        }
        RoutePoint(Point point, long timeMillis, boolean breakBefore) { this(point, timeMillis, breakBefore, 0, 0, ""); }
        RoutePoint(Point point, long timeMillis) { this(point, timeMillis, false); }
        RoutePoint at(Point next) { return new RoutePoint(next, timeMillis, breakBefore, dwell, speed, label); }
        RoutePoint params(int seconds, double kmh) { return new RoutePoint(point, timeMillis, breakBefore, seconds, kmh, label); }
        RoutePoint reversedWith(double kmh, boolean jump) { return new RoutePoint(point, 0, jump, dwell, kmh, label); }
    }

    static Point parse(String text, boolean longitudeFirst) {
        Matcher match = PAIR.matcher(text);
        if (!match.matches()) return null;
        double first = Double.parseDouble(match.group(1));
        double second = Double.parseDouble(match.group(2));
        return longitudeFirst ? new Point(second, first) : new Point(first, second);
    }

    static double x(double lon) { return (lon + 180.0) / 360.0; }

    static double y(double lat) {
        double sin = Math.sin(Math.toRadians(Math.max(-MAP_LAT, Math.min(MAP_LAT, lat))));
        return (0.5 - Math.log((1 + sin) / (1 - sin)) / (4 * Math.PI));
    }

    static Point fromWorld(double x, double y) {
        x -= Math.floor(x);
        y = Math.max(0, Math.min(1, y));
        return new Point(Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * y)))), x * 360 - 180);
    }

    static double distance(Point a, Point b) {
        double dLat = Math.toRadians(b.lat - a.lat);
        double dLon = Math.toRadians(b.lon - a.lon);
        double h = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(Math.toRadians(a.lat)) * Math.cos(Math.toRadians(b.lat)) * Math.pow(Math.sin(dLon / 2), 2);
        return 12_742_017.6 * Math.asin(Math.sqrt(Math.min(1, h)));
    }

    static float bearing(Point a, Point b) {
        double delta = Math.toRadians(b.lon - a.lon);
        double first = Math.toRadians(a.lat);
        double second = Math.toRadians(b.lat);
        double angle = Math.atan2(Math.sin(delta) * Math.cos(second),
                Math.cos(first) * Math.sin(second) - Math.sin(first) * Math.cos(second) * Math.cos(delta));
        return (float) ((Math.toDegrees(angle) + 360) % 360);
    }

    static long[] timeline(List<RoutePoint> points) {
        long[] offsets = new long[points.size()];
        for (int i = 1; i < points.size(); i++) {
            RoutePoint a = points.get(i - 1);
            RoutePoint b = points.get(i);
            long recorded = a.timeMillis > 0 && b.timeMillis > a.timeMillis ? b.timeMillis - a.timeMillis : 0;
            long estimated = Math.max(1000, Math.round(distance(a.point, b.point) / 8 * 1000));
            long segment = recorded > 0 ? recorded : b.breakBefore ? 1000 : estimated;
            offsets[i] = offsets[i - 1] + Math.min(segment, 604_800_000L);
        }
        return offsets;
    }

    static Point shift(Point point, double east, double north) {
        if (east == 0 && north == 0) return point;
        double heading = Math.atan2(east, north);
        double angle = Math.hypot(east, north) / 6371008.8;
        double lat = Math.toRadians(point.lat()), lon = Math.toRadians(point.lon());
        double nextLat = Math.asin(Math.sin(lat) * Math.cos(angle) + Math.cos(lat) * Math.sin(angle) * Math.cos(heading));
        double nextLon = lon + Math.atan2(Math.sin(heading) * Math.sin(angle) * Math.cos(lat),
                Math.cos(angle) - Math.sin(lat) * Math.sin(nextLat));
        return new Point(Math.toDegrees(nextLat), (Math.toDegrees(nextLon) + 540) % 360 - 180);
    }

    static Point interpolate(Point a, Point b, double part) {
        double delta = b.lon - a.lon;
        if (delta > 180) delta -= 360;
        if (delta < -180) delta += 360;
        double longitude = (a.lon + delta * part + 540) % 360 - 180;
        return new Point(a.lat + (b.lat - a.lat) * part, longitude);
    }
}
