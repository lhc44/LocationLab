package com.locationlab.android;

import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;

final class RunReport {
    private record Sent(Geo.Point point, long at) {}
    private record Event(long at, String type, Geo.Point point, long delay, double delta, float accuracy) {}
    private final Scenario scenario;
    private final Map<Long, Sent> outstanding = new LinkedHashMap<>();
    private final ArrayDeque<Event> timeline = new ArrayDeque<>();
    private String result = "运行中";
    private long submitted, received, enters, exits, droppedRows;
    private Boolean inside;

    RunReport(Scenario scenario) { this.scenario = scenario; }

    void submit(Geo.Point point, long timestamp, long at) {
        outstanding.put(timestamp, new Sent(point, at));
        if (outstanding.size() > 160) outstanding.remove(outstanding.keySet().iterator().next());
        submitted++;
        add(new Event(at, "submitted", point, -1, -1, -1));
    }

    void receive(Geo.Point point, boolean mock, long timestamp, float accuracy) {
        if (!mock) return;
        Sent submittedFix = outstanding.remove(timestamp);
        if (submittedFix == null) return;
        received++;
        long delay = Math.max(0, (SystemClock.elapsedRealtimeNanos() - timestamp) / 1_000_000);
        double delta = Geo.distance(point, submittedFix.point());
        add(new Event(submittedFix.at(), "probe.received", point, delay, delta, accuracy));
        if (scenario == null || scenario.fence == null) return;
        boolean newInside = Geo.distance(point, scenario.fence.center()) <= scenario.fence.radius();
        if (inside != null && inside != newInside) {
            if (newInside) enters++;
            else exits++;
            add(new Event(submittedFix.at(), newInside ? "geofence.enter" : "geofence.exit", point, delay, delta, accuracy));
        }
        inside = newInside;
    }

    void loop() { inside = null; }
    void finish(String outcome) { result = outcome; }
    long received() { return received; }

    private void add(Event event) {
        timeline.addLast(event);
        if (timeline.size() > 1500) { timeline.removeFirst(); droppedRows++; }
    }

    String summary() {
        StringBuilder text = new StringBuilder(received == 0 ? "尚未匹配系统回调 · 已提交 " + submitted + " 次"
                : "已提交 " + submitted + " 次 · 系统回调确认 " + received + " 次");
        if (scenario != null && scenario.fence != null && received > 0) {
            text.append("\n几何围栏：进入 ").append(enters).append(" 次 · 离开 ").append(exits).append(" 次");
            for (Scenario.Check check : scenario.checks) {
                text.append("\n").append(check.source().equals("probe") ? "系统 GPS" : "业务")
                        .append(check.event().endsWith("enter") ? "进入" : "离开").append(" · ").append(status(check));
            }
        }
        return text.toString();
    }

    private String status(Scenario.Check check) {
        if (!check.source().equals("probe") || received == 0) return "未观测";
        if (!result.equals("路线回放完成")) return "未完成";
        return actual(check) == check.count() ? "通过" : "失败";
    }

    private long actual(Scenario.Check check) { return check.event().endsWith("enter") ? enters : exits; }

    java.util.List<String> recentEvents() {
        java.util.ArrayList<String> rows = new java.util.ArrayList<>();
        java.util.Iterator<Event> recent = timeline.descendingIterator();
        while (recent.hasNext() && rows.size() < 36) {
            Event event = recent.next();
            String type = switch (event.type()) {
                case "probe.received" -> "GPS 已收到";
                case "geofence.enter" -> "进入围栏";
                case "geofence.exit" -> "离开围栏";
                default -> "已发送";
            };
            String note = String.format(java.util.Locale.ROOT, "%.2f 秒  ·  %s", event.at() / 1000d, type);
            if (event.delay() >= 0) note += String.format(java.util.Locale.ROOT, "  ·  %d ms / %.1f m", event.delay(), event.delta());
            rows.add(note);
        }
        if (rows.isEmpty()) rows.add("等待第一条位置记录");
        return rows;
    }

    String csv(boolean redact) {
        StringBuilder text = new StringBuilder("scenarioMs,type,callbackLatencyMs,coordinateDeltaM,accuracyM");
        if (!redact) text.append(",lat,lon");
        text.append("\r\n");
        for (Event event : timeline) {
            text.append(event.at()).append(',').append(event.type()).append(',');
            if (event.delay() >= 0) text.append(event.delay());
            text.append(',');
            if (event.delay() >= 0) text.append(event.delta());
            text.append(',');
            if (event.delay() >= 0) text.append(event.accuracy());
            if (!redact) text.append(',').append(event.point().lat()).append(',').append(event.point().lon());
            text.append("\r\n");
        }
        return text.toString();
    }

    JSONObject json(boolean redact) throws JSONException {
        JSONArray rows = new JSONArray(), checks = new JSONArray();
        for (Event event : timeline) {
            JSONObject row = new JSONObject().put("scenarioMs", event.at()).put("type", event.type());
            if (!redact) row.put("lat", event.point().lat()).put("lon", event.point().lon());
            if (event.delay() >= 0) row.put("callbackLatencyMs", event.delay()).put("coordinateDeltaM", event.delta())
                    .put("accuracyM", event.accuracy());
            rows.put(row);
        }
        if (scenario != null) for (Scenario.Check check : scenario.checks) {
            boolean observed = check.source().equals("probe") && received > 0;
            checks.put(new JSONObject().put("source", check.source()).put("event", check.event())
                    .put("fenceId", check.fenceId()).put("expected", check.count())
                    .put("observed", observed ? actual(check) : JSONObject.NULL).put("status", status(check)));
        }
        return new JSONObject().put("schemaVersion", 1).put("scenario", redact ? "已隐藏场景名称" : scenario == null ? "固定位置" : scenario.name)
                .put("outcome", result).put("submitted", submitted).put("probeReceived", received)
                .put("probeFenceEnter", enters).put("probeFenceExit", exits).put("omittedTimelineRows", droppedRows)
                .put("coordinatesRedacted", redact).put("assertions", checks).put("timeline", rows);
    }
}
