package com.locationlab.android;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class PlaybackTimeline {
    record Progress(double moved, double remaining, long remainingMs, long dwellMs,
                    int point, List<Geo.RoutePoint> completed) {}

    private final Scenario plan;
    private final double[] distances;
    private final int[] pointNumbers;
    private double cursor;

    PlaybackTimeline(Scenario plan) {
        this.plan = plan;
        distances = new double[plan.steps.size()];
        pointNumbers = new int[plan.steps.size()];
        pointNumbers[0] = 1;
        for (int i = 1; i < distances.length; i++) {
            Scenario.Step previous = plan.steps.get(i - 1), step = plan.steps.get(i);
            distances[i] = distances[i - 1] + (step.mode() == Scenario.Mode.MOVE
                    ? Geo.distance(previous.point(), step.point()) : 0);
            pointNumbers[i] = pointNumbers[i - 1] + (step.mode() == Scenario.Mode.HOLD ? 0 : 1);
        }
    }

    long elapsed() { return Math.min(plan.duration(), (long) cursor); }
    void reset() { cursor = 0; }

    void advance(long realMs, double movementRate, double dwellRate) {
        double budget = realMs;
        int i = plan.stepAt(cursor) + 1;
        while (budget > 0 && i < plan.steps.size()) {
            Scenario.Step next = plan.steps.get(i);
            double rate = next.mode() == Scenario.Mode.MOVE ? movementRate : dwellRate;
            double segmentReal = (next.at() - cursor) / rate;
            if (budget < segmentReal) {
                cursor += budget * rate;
                return;
            }
            cursor = next.at();
            budget -= segmentReal;
            i++;
        }
    }

    long delayUntilNext(int interval, double movementRate, double dwellRate) {
        int index = plan.stepAt(cursor) + 1;
        if (index >= plan.steps.size()) return interval;
        Scenario.Step next = plan.steps.get(index);
        double rate = next.mode() == Scenario.Mode.MOVE ? movementRate : dwellRate;
        return Math.max(1, Math.min(interval, (long) Math.ceil((next.at() - cursor) / rate)));
    }

    Progress progress(double movementRate, double dwellRate, boolean withGeometry) {
        int index = plan.stepAt(cursor);
        Scenario.Step next = index + 1 < plan.steps.size() ? plan.steps.get(index + 1) : null;
        double moved = distances[index], remainingMs = 0;
        long dwellMs = 0;
        if (next != null) {
            if (next.mode() == Scenario.Mode.MOVE) {
                moved += (distances[index + 1] - distances[index]) * (cursor - plan.steps.get(index).at())
                        / (next.at() - plan.steps.get(index).at());
            }
            if (next.mode() == Scenario.Mode.HOLD) dwellMs = (long) Math.ceil((next.at() - cursor) / dwellRate);
            double previous = cursor;
            for (int i = index + 1; i < plan.steps.size(); i++) {
                Scenario.Step step = plan.steps.get(i);
                remainingMs += (step.at() - previous) / (step.mode() == Scenario.Mode.MOVE ? movementRate : dwellRate);
                previous = step.at();
            }
        }
        List<Geo.RoutePoint> completed = Collections.emptyList();
        if (withGeometry && plan.steps.size() <= 1000) {
            completed = new ArrayList<>();
            for (int i = 0; i <= index; i++) {
                Scenario.Step step = plan.steps.get(i);
                if (step.mode() != Scenario.Mode.HOLD) {
                    completed.add(new Geo.RoutePoint(step.point(), 0, step.mode() != Scenario.Mode.MOVE));
                }
            }
            if (next != null && next.mode() == Scenario.Mode.MOVE) {
                completed.add(new Geo.RoutePoint(plan.sample(elapsed(), 1, false).point(), 0));
            }
        }
        return new Progress(moved, Math.max(0, distances[distances.length - 1] - moved),
                (long) Math.ceil(remainingMs), dwellMs, pointNumbers[index], completed);
    }

    static List<Geo.RoutePoint> reverse(List<Geo.RoutePoint> route) {
        List<Geo.RoutePoint> result = new ArrayList<>(route.size());
        for (int i = route.size() - 1; i >= 0; i--) {
            Geo.RoutePoint from = i + 1 < route.size() ? route.get(i + 1) : null;
            result.add(route.get(i).reversedWith(from == null ? 0 : from.speed(), from != null && from.breakBefore()));
        }
        return result;
    }

    static List<Geo.RoutePoint> roundTrip(List<Geo.RoutePoint> route) {
        List<Geo.RoutePoint> result = new ArrayList<>(route);
        List<Geo.RoutePoint> reverse = reverse(route);
        result.addAll(reverse.subList(1, reverse.size()));
        return result;
    }
}
