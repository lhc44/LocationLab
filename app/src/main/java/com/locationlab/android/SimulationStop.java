package com.locationlab.android;

record SimulationStop(Geo.Place place, int seconds) {
    static final int DEFAULT_SECONDS = 30;
    static final int MAX_SECONDS = 3600;
    static final int LIMIT = 100;

    SimulationStop {
        if (seconds < 1 || seconds > MAX_SECONDS) throw new IllegalArgumentException("停留时间为 1–3600 秒");
    }
}
