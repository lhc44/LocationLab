package com.locationlab.android;

import android.util.Xml;
import org.xmlpull.v1.XmlPullParser;
import java.io.InputStream;
import java.time.Instant;
import java.time.DateTimeException;
import java.util.ArrayList;
import java.util.List;

final class Tracks {
    private static final int MAX_POINTS = 6000;

    static List<Geo.RoutePoint> read(InputStream input) throws Exception {
        XmlPullParser parser = Xml.newPullParser();
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
        if (parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
        }
        parser.setInput(input, null);
        List<Geo.RoutePoint> track = new ArrayList<>();
        List<Geo.RoutePoint> route = new ArrayList<>();
        String root = "";
        boolean breakBefore = false;
        for (int event = parser.nextToken(); event != XmlPullParser.END_DOCUMENT; event = parser.nextToken()) {
            if (event == XmlPullParser.DOCDECL) throw new IllegalArgumentException("路线文件不得包含文档类型声明");
            if (event != XmlPullParser.START_TAG) continue;
            String tag = parser.getName();
            if (parser.getDepth() == 1) root = tag;
            if ("kml".equals(root)) {
                if ("LineString".equals(tag)) readLine(parser, track);
                continue;
            }
            if (!"gpx".equals(root)) throw new IllegalArgumentException("请选择 GPX 或 KML 文件");
            if ("trkseg".equals(tag)) { breakBefore = !track.isEmpty(); continue; }
            if (!"trkpt".equals(tag) && !"rtept".equals(tag)) continue;
            List<Geo.RoutePoint> destination = "trkpt".equals(tag) ? track : route;
            if (destination.size() >= MAX_POINTS) throw new IllegalArgumentException("路线最多支持 6000 个点");
            Geo.Point point = new Geo.Point(Double.parseDouble(parser.getAttributeValue(null, "lat")),
                    Double.parseDouble(parser.getAttributeValue(null, "lon")));
            int depth = parser.getDepth();
            long timestamp = 0;
            while ((event = parser.next()) != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.END_TAG && parser.getDepth() == depth) break;
                if (event == XmlPullParser.START_TAG && parser.getDepth() == depth + 1 && "time".equals(parser.getName())) {
                    try { timestamp = Instant.parse(parser.nextText().trim()).toEpochMilli(); }
                    catch (DateTimeException | ArithmeticException ignored) { /* Untimed points use distance. */ }
                }
            }
            boolean isTrack = destination == track;
            destination.add(new Geo.RoutePoint(point, timestamp, isTrack && breakBefore));
            if (isTrack) breakBefore = false;
        }
        List<Geo.RoutePoint> chosen = track.size() >= 2 ? track : route;
        if (chosen.size() < 2) throw new IllegalArgumentException("路线至少需要两个有效轨迹点");
        return chosen;
    }
    private static void readLine(XmlPullParser parser, List<Geo.RoutePoint> points) throws Exception {
        int depth = parser.getDepth();
        for (int event = parser.next(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
            if (event == XmlPullParser.END_TAG && parser.getDepth() == depth) return;
            if (event != XmlPullParser.START_TAG || !"coordinates".equals(parser.getName())) continue;
            boolean breakBefore = !points.isEmpty();
            for (String tuple : parser.nextText().trim().split("\\s+")) {
                if (tuple.isEmpty()) continue;
                if (points.size() >= MAX_POINTS) throw new IllegalArgumentException("路线最多支持 6000 个点");
                String[] values = tuple.split(",", -1);
                if (values.length < 2) throw new IllegalArgumentException("KML 坐标格式有误");
                points.add(new Geo.RoutePoint(new Geo.Point(Double.parseDouble(values[1]),
                        Double.parseDouble(values[0])), 0, breakBefore));
                breakBefore = false;
            }
        }
    }
}
