package com.locationlab.android;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class Scenario {
    static final long ROUTE_EPOCH = 1_700_000_000_000L;
    private static final long MAX_TIME = 604_800_000L;
    enum Mode { POSITION, MOVE, HOLD, JUMP, GAP }
    record Step(long at, Mode mode, Geo.Point point, float accuracy) {}
    record Fence(String id, Geo.Point center, double radius) {}
    record Check(String source, String event, String fenceId, int count) {}
    record Sample(Geo.Point point, float accuracy, float speed, float bearing) {}

    final String id, name;
    final int interval;
    final float accuracy;
    final List<Step> steps;
    final Fence fence;
    final List<Check> checks;
    private final boolean multiStop;

    private Scenario(String id, String name, int interval, float accuracy, List<Step> steps, Fence fence, List<Check> checks) {
        this(id, name, interval, accuracy, steps, fence, checks, false);
    }

    private Scenario(String id, String name, int interval, float accuracy, List<Step> steps, Fence fence, List<Check> checks,
                     boolean multiStop) {
        this.id = id;
        this.name = name;
        this.interval = interval;
        this.accuracy = accuracy;
        this.steps = Collections.unmodifiableList(steps);
        this.fence = fence;
        this.checks = Collections.unmodifiableList(checks);
        this.multiStop = multiStop;
    }

    long duration() { return steps.get(steps.size() - 1).at(); }

    int stepAt(double time) {
        int low = 0, high = steps.size() - 1;
        while (low < high) {
            int middle = (low + high + 1) >>> 1;
            if (steps.get(middle).at() <= time) low = middle;
            else high = middle - 1;
        }
        return low;
    }

    Sample sample(long time, double rate, boolean paused) {
        int low = stepAt(time);
        Step prior = steps.get(low);
        if (prior.mode() == Mode.GAP) return null;
        Step next = low + 1 < steps.size() ? steps.get(low + 1) : null;
        if (next == null || next.mode() != Mode.MOVE) return new Sample(prior.point(), prior.accuracy(), 0, 0);
        long duration = next.at() - prior.at();
        Geo.Point point = Geo.interpolate(prior.point(), next.point(), (time - prior.at()) / (double) duration);
        return new Sample(point, prior.accuracy(), paused ? 0 : (float) (Geo.distance(prior.point(), next.point()) * 1000 * rate / duration),
                Geo.bearing(prior.point(), next.point()));
    }

    List<Geo.RoutePoint> route() {
        List<Geo.RoutePoint> points = new ArrayList<>();
        for (int i = 0; i < steps.size(); i++) {
            Step step = steps.get(i);
            boolean breakBefore = i > 0 && (step.mode() == Mode.JUMP || step.mode() == Mode.POSITION
                    || step.mode() == Mode.GAP || steps.get(i - 1).mode() == Mode.GAP);
            points.add(new Geo.RoutePoint(step.point(), ROUTE_EPOCH + step.at(), breakBefore));
        }
        return points;
    }

    static Scenario fromRoute(String name, List<Geo.RoutePoint> route, float accuracy) {
        long[] offsets = Geo.timeline(route);
        List<Step> steps = new ArrayList<>();
        for (int i = 0; i < route.size(); i++) {
            Geo.RoutePoint point = route.get(i);
            steps.add(new Step(offsets[i], i == 0 ? Mode.POSITION : point.breakBefore() ? Mode.JUMP : Mode.MOVE,
                    point.point(), accuracy));
        }
        return new Scenario("manual-route", name, 500, accuracy, steps, null, Collections.emptyList());
    }

    static Scenario paced(String name, List<Geo.RoutePoint> route, double kmh, float accuracy, int interval) {
        if (route.size() < 2 || !Double.isFinite(kmh) || kmh < .1 || kmh > 300) {
            throw new IllegalArgumentException("路线至少两个点，速度须为 0.1–300 公里/小时");
        }
        List<Step> steps = new ArrayList<>();
        long at = 0;
        Geo.RoutePoint previous = null;
        for (Geo.RoutePoint point : route) {
            Mode mode = Mode.POSITION;
            if (previous != null) {
                mode = point.breakBefore() ? Mode.JUMP : Mode.MOVE;
                double speed = point.speed() == 0 ? kmh : point.speed();
                at += point.breakBefore() ? 1 : Math.max(1,
                        Math.round(Geo.distance(previous.point(), point.point()) * 3600 / speed));
            }
            steps.add(new Step(at, mode, point.point(), accuracy));
            if (point.dwell() > 0) {
                at += point.dwell() * 1000L;
                steps.add(new Step(at, Mode.HOLD, point.point(), accuracy));
            }
            previous = point;
            if (at > MAX_TIME || steps.size() > 6000) throw new IllegalArgumentException("路线过长，请提高速度或减少点位");
        }
        return new Scenario("paced-route", name, interval, accuracy, steps, null, Collections.emptyList());
    }

    static Scenario jumpTest(Geo.Point start, Geo.Point end, float accuracy, int interval) {
        return new Scenario("jump-test", "异常坐标跳变", interval, accuracy, java.util.Arrays.asList(
                new Step(0, Mode.POSITION, start, accuracy), new Step(2000, Mode.JUMP, end, accuracy),
                new Step(4000, Mode.HOLD, end, accuracy)), null, Collections.emptyList());
    }

    static Scenario fromStops(List<SimulationStop> stops, float accuracy) {
        if (stops.size() < 2) throw new IllegalArgumentException("请添加至少两个模拟点");
        List<Step> steps = new ArrayList<>();
        long time = 0;
        for (SimulationStop stop : stops) {
            steps.add(new Step(time, time == 0 ? Mode.POSITION : Mode.JUMP, stop.place().point(), accuracy));
            time += stop.seconds() * 1000L;
        }
        steps.add(new Step(time, Mode.HOLD, stops.get(stops.size() - 1).place().point(), accuracy));
        return new Scenario("multi-stop", "多点模拟", 500, accuracy, steps, null, Collections.emptyList(), true);
    }

    boolean isMultiStop() { return multiStop; }

    int stopIndex(long elapsed) {
        int index = 0;
        while (index + 1 < steps.size() - 1 && steps.get(index + 1).at() <= elapsed) index++;
        return index;
    }

    static Scenario read(String text) throws JSONException {
        JSONObject root = new JSONObject(text);
        if (root.getInt("schemaVersion") != 1 || !"WGS84".equals(root.getString("coordinateSystem"))) {
            throw new IllegalArgumentException("请选择 LocationLab v1 场景，坐标系应为 WGS84");
        }
        String id = root.getString("id").trim(), name = root.getString("name").trim();
        int interval = root.optInt("samplingIntervalMs", 500);
        float accuracy = (float) root.optDouble("accuracyM", 5);
        if (id.isEmpty() || id.length() > 100 || name.isEmpty() || name.length() > 100
                || interval < 250 || interval > 5000 || !validAccuracy(accuracy)) {
            throw new IllegalArgumentException("请检查名称、采样间隔与精度");
        }
        JSONArray events = root.getJSONArray("events");
        if (events.length() < 2 || events.length() > 6000) throw new IllegalArgumentException("场景需要 2–6000 个事件");
        Geo.Point point = null;
        float stepAccuracy = accuracy;
        long prior = -1;
        List<Step> steps = new ArrayList<>();
        for (int i = 0; i < events.length(); i++) {
            JSONObject event = events.getJSONObject(i);
            long time = event.getLong("atMs");
            if (time <= prior || time > MAX_TIME || (i == 0 && time != 0)) {
                throw new IllegalArgumentException("场景时间须从 0 开始递增，最长 7 天");
            }
            Mode mode = switch (event.getString("type")) {
                case "position" -> Mode.POSITION;
                case "moveTo" -> Mode.MOVE;
                case "hold" -> Mode.HOLD;
                case "jump" -> Mode.JUMP;
                case "gap" -> Mode.GAP;
                default -> throw new IllegalArgumentException("场景包含不支持的事件");
            };
            if (i == 0 && mode != Mode.POSITION) throw new IllegalArgumentException("第一个事件需要提供初始位置");
            if (mode == Mode.POSITION || mode == Mode.MOVE || mode == Mode.JUMP) point = point(event);
            stepAccuracy = (float) event.optDouble("accuracyM", stepAccuracy);
            if (!validAccuracy(stepAccuracy)) throw new IllegalArgumentException("定位精度须为 1–1000 米");
            steps.add(new Step(time, mode, point, stepAccuracy));
            prior = time;
        }
        Fence fence = null;
        JSONObject geometry = root.optJSONObject("geofence");
        if (geometry != null) {
            String fenceId = geometry.getString("id").trim();
            double radius = geometry.getDouble("radiusM");
            if (fenceId.isEmpty() || !Double.isFinite(radius) || radius < 1 || radius > 50_000) {
                throw new IllegalArgumentException("围栏需要 ID 和 1–50000 米半径");
            }
            fence = new Fence(fenceId, point(geometry), radius);
        }
        List<Check> checks = new ArrayList<>();
        JSONArray assertions = root.optJSONArray("assertions");
        if (assertions != null) {
            if (assertions.length() > 100) throw new IllegalArgumentException("每个场景最多 100 条断言");
            for (int i = 0; i < assertions.length(); i++) {
                JSONObject rule = assertions.getJSONObject(i);
                Check check = new Check(rule.getString("source"), rule.getString("event"), rule.getString("fenceId"), rule.getInt("count"));
                if (fence == null || !check.fenceId().equals(fence.id()) || check.count() < 0
                        || !(check.source().equals("app") || check.source().equals("probe"))
                        || !(check.event().equals("geofence.enter") || check.event().equals("geofence.exit"))) {
                    throw new IllegalArgumentException("请检查断言的围栏 ID、来源、事件和次数");
                }
                checks.add(check);
            }
        }
        return new Scenario(id, name, interval, accuracy, steps, fence, checks);
    }

    JSONObject json() throws JSONException {
        JSONArray events = new JSONArray(), assertions = new JSONArray();
        for (Step step : steps) {
            String type = switch (step.mode()) {
                case POSITION -> "position";
                case MOVE -> "moveTo";
                case HOLD -> "hold";
                case JUMP -> "jump";
                case GAP -> "gap";
            };
            JSONObject event = new JSONObject().put("atMs", step.at()).put("type", type).put("accuracyM", step.accuracy());
            if (step.mode() == Mode.POSITION || step.mode() == Mode.MOVE || step.mode() == Mode.JUMP) addPoint(event, step.point());
            events.put(event);
        }
        for (Check check : checks) assertions.put(new JSONObject().put("source", check.source()).put("event", check.event())
                .put("fenceId", check.fenceId()).put("count", check.count()));
        JSONObject result = new JSONObject().put("schemaVersion", 1).put("id", id).put("name", name)
                .put("coordinateSystem", "WGS84").put("samplingIntervalMs", interval).put("accuracyM", accuracy)
                .put("events", events).put("assertions", assertions);
        if (fence != null) result.put("geofence", addPoint(new JSONObject().put("id", fence.id()).put("radiusM", fence.radius()), fence.center()));
        return result;
    }

    private static boolean validAccuracy(float value) { return Float.isFinite(value) && value >= 1 && value <= 1000; }
    private static Geo.Point point(JSONObject x) throws JSONException { return new Geo.Point(x.getDouble("lat"), x.getDouble("lon")); }
    private static JSONObject addPoint(JSONObject x, Geo.Point point) throws JSONException {
        return x.put("lat", point.lat()).put("lon", point.lon());
    }
}
