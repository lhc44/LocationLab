package com.locationlab.android;

/** Coordinates remain WGS 84 in storage, playback, geometry, and reports. */
final class CoordinateInput {
    enum System { WGS84, GCJ02, BD09 }

    private static final double BD_PHASE = Math.PI * 3000.0 / 180.0;

    private CoordinateInput() {}

    static boolean usesDomesticMapCoordinates(Geo.Point point) {
        return point.lat() >= .8293 && point.lat() <= 55.8271
                && point.lon() >= 72.004 && point.lon() <= 137.8347;
    }

    static Geo.Point toBaiduMap(Geo.Point point) {
        if (!usesDomesticMapCoordinates(point)) return point;
        Geo.Point offset = gcjOffset(point.lat(), point.lon());
        double lat = point.lat() + offset.lat(), lon = point.lon() + offset.lon();
        double radius = Math.hypot(lon, lat) + .00002 * Math.sin(lat * BD_PHASE);
        double angle = Math.atan2(lat, lon) + .000003 * Math.cos(lon * BD_PHASE);
        return new Geo.Point(radius * Math.sin(angle) + .006, radius * Math.cos(angle) + .0065);
    }

    static Geo.Point fromBaiduMap(Geo.Point point) {
        // The SDK uses WGS 84 outside its domestic coordinate region.
        if (!usesDomesticMapCoordinates(point)) return point;
        try { return toWgs84(point, System.BD09); }
        catch (IllegalArgumentException boundary) { return point; }
    }

    static Geo.Point toWgs84(Geo.Point point, System system) {
        if (system == System.WGS84) return point;
        double lat = point.lat(), lon = point.lon();
        if (system == System.BD09) {
            double x = lon - .0065, y = lat - .006;
            double radius = Math.hypot(x, y) - .00002 * Math.sin(y * BD_PHASE);
            double angle = Math.atan2(y, x) - .000003 * Math.cos(x * BD_PHASE);
            lat = radius * Math.sin(angle);
            lon = radius * Math.cos(angle);
        }
        if (lat < .8293 || lat > 55.8271 || lon < 72.004 || lon > 137.8347) {
            throw new IllegalArgumentException("该坐标超出转换范围，请核对坐标系");
        }
        double candidateLat = lat, candidateLon = lon;
        for (int attempt = 0; attempt < 6; attempt++) {
            Geo.Point offset = gcjOffset(candidateLat, candidateLon);
            candidateLat = lat - offset.lat();
            candidateLon = lon - offset.lon();
        }
        return new Geo.Point(candidateLat, candidateLon);
    }

    private static Geo.Point gcjOffset(double lat, double lon) {
        double x = lon - 105, y = lat - 35;
        double radians = Math.toRadians(lat);
        double sinLat = Math.sin(radians);
        double magic = 1 - .006693421622965943 * sinLat * sinLat;
        double latitudeScale = 6335552.717000426 / (magic * Math.sqrt(magic));
        double longitudeScale = 6378245.0 * Math.cos(radians) / Math.sqrt(magic);
        return new Geo.Point(Math.toDegrees(latitudeOffset(x, y) / latitudeScale),
                Math.toDegrees(longitudeOffset(x, y) / longitudeScale));
    }
    private static double latitudeOffset(double x, double y) {
        return -100 + 2*x + 3*y + .2*y*y + .1*x*y + .2*Math.sqrt(Math.abs(x))
                + wave(x) + (20*Math.sin(y*Math.PI) + 40*Math.sin(y*Math.PI/3)) * 2/3
                + (160*Math.sin(y*Math.PI/12) + 320*Math.sin(y*Math.PI/30)) * 2/3;
    }

    private static double longitudeOffset(double x, double y) {
        return 300 + x + 2*y + .1*x*x + .1*x*y + .1*Math.sqrt(Math.abs(x))
                + wave(x) + (20*Math.sin(x*Math.PI) + 40*Math.sin(x*Math.PI/3)) * 2/3
                + (150*Math.sin(x*Math.PI/12) + 300*Math.sin(x*Math.PI/30)) * 2/3;
    }

    private static double wave(double x) {
        return (20*Math.sin(6*x*Math.PI) + 20*Math.sin(2*x*Math.PI)) * 2/3;
    }
}
