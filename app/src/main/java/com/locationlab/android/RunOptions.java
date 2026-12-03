package com.locationlab.android;

record RunOptions(float accuracy, double altitude, int interval, int duration, boolean keepLast, String seed) {
    static final RunOptions DEFAULT = new RunOptions(5, 0, 500, 0, false, "");
    RunOptions {
        if (!Float.isFinite(accuracy) || accuracy < 1 || accuracy > 1000
                || !Double.isFinite(altitude) || altitude < -500 || altitude > 100000
                || interval < 250 || interval > 5000 || duration < 0 || duration > 604800) {
            throw new IllegalArgumentException("参数超出允许范围");
        }
        if (seed == null) seed = "";
        if (!seed.isEmpty()) Long.parseLong(seed);
    }
}
