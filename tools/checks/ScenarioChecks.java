package com.locationlab.android;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

public final class ScenarioChecks {
    private static void require(boolean condition, String failure) {
        if (!condition) throw new AssertionError(failure);
    }

    public static void main(String[] arguments) throws Exception {
        Scenario scenario = Scenario.read(Files.readString(Path.of(arguments[0])));
        Scenario roundTrip = Scenario.read(scenario.json().toString());
        require(scenario.steps.equals(roundTrip.steps), "Scenario round-trip changed the steps");
        require(scenario.duration() == 41000, "Incorrect duration");
        require(scenario.checks.size() == 3, "Assertions lost");
        for (long time = 0; time <= scenario.duration(); time += scenario.interval) {
            require(scenario.sample(time, 1, false).point().equals(scenario.sample(time, 4, false).point()),
                    "Rate changed the logical route");
        }
        require(Geo.distance(scenario.sample(24000, 1, false).point(), scenario.fence.center()) < 0.001,
                "Missed the fence center");
        String gapAndJump = """
                {"schemaVersion":1,"id":"test","name":"Test","coordinateSystem":"WGS84","events":[
                {"atMs":0,"type":"position","lat":39.1,"lon":117.2},
                {"atMs":1000,"type":"gap"},
                {"atMs":3000,"type":"jump","lat":39.2,"lon":117.2,"accuracyM":20},
                {"atMs":4000,"type":"hold"}]}
                """;
        Scenario fault = Scenario.read(gapAndJump);
        require(fault.sample(1000, 1, false) == null && fault.sample(2900, 1, false) == null, "Gap emitted samples");
        require(fault.sample(3000, 1, false).accuracy() == 20 && fault.route().get(2).breakBefore(), "Jump not applied");
        require(Math.abs(Geo.interpolate(new Geo.Point(1, 179), new Geo.Point(1, -179), .5).lon()) == 180,
                "Antimeridian interpolation");
        PlaceHistory history = new PlaceHistory();
        Geo.Place first = new Geo.Place("天津站", "海河", new Geo.Point(39.135, 117.207), 14);
        Geo.Place second = new Geo.Place("另一个名称", "", first.point(), 15);
        history.record(first, false, 100);
        history.record(second, true, 200);
        require(history.entries().size() == 1 && history.entries().get(0).selectedAt() == 100
                && history.entries().get(0).simulatedAt() == 200, "History failed to merge timestamps");
        require(history.matching("117.207", 2).size() == 1, "History coordinate lookup failed");
        for (int i = 0; i < PlaceHistory.LIMIT + 5; i++) {
            history.record(new Geo.Place("point " + i, "", new Geo.Point(i / 100.0, 0), 13), false, 300 + i);
        }
        require(history.entries().size() == PlaceHistory.LIMIT && history.entries().get(0).lastUsed() == 504,
                "History limit or newest ordering failed");
        Geo.Point wgs84 = new Geo.Point(39.908823, 116.39747);
        Geo.Point gcj02 = new Geo.Point(39.910226, 116.403714);
        Geo.Point bd09 = new Geo.Point(39.916565, 116.410086);
        require(Geo.distance(wgs84, CoordinateInput.toWgs84(gcj02, CoordinateInput.System.GCJ02)) < 2,
                "GCJ-02 import deviated from the WGS 84 reference");
        require(Geo.distance(wgs84, CoordinateInput.toWgs84(bd09, CoordinateInput.System.BD09)) < 2,
                "BD-09 import deviated from the WGS 84 reference");
        require(Geo.distance(bd09, CoordinateInput.toBaiduMap(wgs84)) < 2,
                "Baidu map markers deviated from the BD-09 reference");
        Geo.Point mapCenter = new Geo.Point(39.12750, 117.19940);
        require(Geo.distance(mapCenter, CoordinateInput.fromBaiduMap(CoordinateInput.toBaiduMap(mapCenter))) < 2,
                "Picked map center changed its WGS 84 position");
        Geo.Point overseas = new Geo.Point(37.7749, -122.4194);
        require(overseas.equals(CoordinateInput.toBaiduMap(overseas))
                && overseas.equals(CoordinateInput.fromBaiduMap(overseas)), "Overseas WGS 84 point was converted");
        require(Math.abs(Geo.distance(wgs84, Geo.shift(wgs84, 3, 4)) - 5) < .001,
                "Joystick geodesic shift length changed");
        require(PlaceSearch.matches("天津市医疗器械质量监督检验中心", "天津市西青区海泰华科大街 5 号",
                "天津市医疗器械质量检验中心"), "Search should match an omitted word in a long name");
        require(PlaceSearch.matches("检验中心", "海泰华科大街 5 号", "海泰华科大街5号"), "Address spacing prevented a match");
        require(!PlaceSearch.matches("天津站", "海河", "医疗器械质量检验中心"), "Unrelated result matched");
        Geo.Place stopA = new Geo.Place("A", "", wgs84, 16);
        Geo.Place stopB = new Geo.Place("B", "", new Geo.Point(39.92, 116.40), 16);
        Geo.Place stopC = new Geo.Place("C", "", new Geo.Point(39.93, 116.41), 16);
        Scenario sequence = Scenario.fromStops(Arrays.asList(new SimulationStop(stopA, 2),
                new SimulationStop(stopB, 4), new SimulationStop(stopC, 1)), 5);
        require(sequence.duration() == 7000 && sequence.isMultiStop(), "Wrong multi-stop duration");
        require(!Scenario.read(sequence.json().toString()).isMultiStop(), "An imported scenario used the multi-point controls");
        require(sequence.sample(1999, 1, false).point().equals(stopA.point()), "First stop did not hold its position");
        require(sequence.sample(2000, 1, false).point().equals(stopB.point()), "Second stop did not start at its boundary");
        require(sequence.stopIndex(5999) == 1 && sequence.stopIndex(6000) == 2 && sequence.stopIndex(7000) == 2,
                "Current stop changed at the wrong time");
        require(sequence.sample(7000, 1, false).point().equals(stopC.point()), "The last stop did not hold its position");
        Geo.Point a = wgs84, b = Geo.shift(a, 100, 0), c = Geo.shift(b, 0, 100);
        List<Geo.RoutePoint> points = Arrays.asList(new Geo.RoutePoint(a, 0, false, 2, 0, "A"),
                new Geo.RoutePoint(b, 0, false, 3, 36, "B"), new Geo.RoutePoint(c, 0, false, 4, 0, "C"));
        Scenario paced = Scenario.paced("分段", points, 18, 5, 500);
        require(paced.duration() == 39000, "Segment pace or dwell was lost");
        PlaybackTimeline timeline = new PlaybackTimeline(paced);
        timeline.advance(2000, 2, 1);
        require(timeline.elapsed() == 2000 && timeline.progress(2, 1, true).moved() < .01, "Live speed scaled first dwell");
        timeline.advance(5000, 2, 1);
        require(timeline.elapsed() == 12000 && timeline.progress(2, 1, true).dwellMs() == 3000,
                "Continuous playback did not reach the second point");
        timeline.advance(4000, 1, 1);
        require(timeline.elapsed() == 16000 && timeline.progress(1, 1, true).moved() > 104,
                "Live speed reset playback or skipped dwell");
        require(PlaybackTimeline.roundTrip(points).size() == 5 && PlaybackTimeline.reverse(points).get(2).speed() == 36,
                "Reversed path changed the configured segment speed");
        require(Scenario.read(paced.json().toString()).steps.equals(paced.steps), "Paced route did not serialize");

        Random random = new Random(110);
        int[] rings = new int[4], axes = new int[4];
        for (int i = 0; i < 16000; i++) {
            Geo.Point generated = RandomArea.circle(a, 1000, random);
            double d = Geo.distance(a, generated);
            require(d < 1000, "Random sample escaped the circle");
            rings[(int) (d*d*4/1_000_000)]++;
            axes[(int) (Geo.bearing(a, generated)/90)]++;
        }
        for (int count : rings) require(Math.abs(count - 4000) < 225, "Circle is not area uniform");
        for (int count : axes) require(Math.abs(count - 4000) < 225, "Circle is not direction uniform");
        require(RandomArea.circle(a,100,new Random(61)).equals(RandomArea.circle(a,100,new Random(61))), "Seed not repeatable");

        // An L shape has twice as much area below y=100 as above it.
        List<Geo.Point> shape = Arrays.asList(a, Geo.shift(a,200,0), Geo.shift(a,200,100),
                Geo.shift(a,100,100), Geo.shift(a,100,200), Geo.shift(a,0,200));
        RandomArea.Polygon polygon = new RandomArea.Polygon(shape);
        int top = 0;
        double divide = Geo.shift(a,0,100).lat();
        for (int i = 0; i < 9000; i++) {
            Geo.Point generated = polygon.sample(random);
            require(polygon.contains(generated), "Polygon sample outside boundary");
            if (generated.lat() > divide) top++;
        }
        require(Math.abs(top - 3000) < 200, "Concave polygon sample was not proportional to area");
        try {
            new RandomArea.Polygon(Arrays.asList(a, Geo.shift(a,100,100), b, Geo.shift(a,0,100)));
            throw new AssertionError("Accepted self-intersecting polygon");
        } catch (IllegalArgumentException expected) { }
        Geo.Point seam = new Geo.Point(8, 179.9999);
        RandomArea.Polygon across = new RandomArea.Polygon(Arrays.asList(seam, Geo.shift(seam,100,0),
                Geo.shift(seam,100,100), Geo.shift(seam,0,100)));
        require(across.contains(across.sample(random)), "Sampling across the antimeridian failed");
        history.recordRun(new Geo.Place("A","模拟｜固定点",a,16), 1000);
        history.recordRun(new Geo.Place("A","模拟｜固定点",a,16), 1010);
        history.record(stopA, false, 1020);
        require(history.entries().stream().filter(entry -> entry.place().detail().equals("模拟｜固定点")).count() == 1,
                "Repeated simulation history did not merge");
        System.out.println("PASS scenario timing, geography, coordinate input, joystick and history");
        System.out.println("PASS fuzzy place matching, stop timing, and immediate point transitions");
        System.out.println("PASS route clock, segment speed, dwell, reversal, geographic random areas and seeds");
    }
}
