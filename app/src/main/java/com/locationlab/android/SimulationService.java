package com.locationlab.android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.ComponentName;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.location.provider.ProviderProperties;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class SimulationService extends Service {
    private static final String PROVIDER = LocationManager.GPS_PROVIDER;
    private static final String[] SECONDARY_PROVIDERS = {LocationManager.NETWORK_PROVIDER, "fused"};
    private static final long PROVIDER_RETRY_MS = 5_000;
    private static final String CHANNEL = "simulation";
    private static final String START = "com.locationlab.android.START";
    private static final String STOP = "com.locationlab.android.STOP";
    private static final int ID = 10;
    private static String monitorStatus = "启动模拟后自动接收";
    static String monitorStatus() { return monitorStatus; }
    static void retryMonitor() {
        if (instance != null && status.running() && !"正在接收系统 GPS".equals(monitorStatus)) {
            if (instance.hasPreciseLocation()) {
                try { instance.promoteForeground(); }
                catch (RuntimeException error) { android.util.Log.w("LocationLab", "Unable to activate GPS monitor", error); }
            }
            instance.disconnectMonitor();
            instance.connectMonitor();
        }
    }
    private static RunReport report;
    static RunReport report() { return report; }
    private static Session pending;
    private static SimulationService instance;
    private static Status status = new Status(false, false, false, null, 0, 0, 0, null);

    private record Session(List<Geo.RoutePoint> points, Scenario scenario, int rate, RunOptions options,
                           boolean loop, Geo.Place history) {}
    record Status(boolean running, boolean route, boolean paused, Geo.Point point,
                  long elapsed, long duration, long sent, String message) {}

    private final Handler clock = new Handler(Looper.getMainLooper());
    private final Set<String> testProviders = new HashSet<>();
    private final Map<String, Long> providerRetryAfter = new HashMap<>();
    private LocationManager locationManager;
    private Session session;
    private Scenario plan;
    private boolean monitorBound;
    private boolean foregroundLocation;
    private final Messenger monitorReceiver = new Messenger(new Handler(Looper.getMainLooper(), this::handleMonitor));
    private final ServiceConnection monitor = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder endpoint) {
            Message request = Message.obtain(null, SystemLocationMonitor.CONNECT);
            request.replyTo = monitorReceiver;
            try { new Messenger(endpoint).send(request); }
            catch (RemoteException error) { monitorStatus = "系统接收服务连接中断"; }
        }
        @Override public void onServiceDisconnected(ComponentName name) { monitorStatus = "正在重连系统接收服务"; }
        @Override public void onBindingDied(ComponentName name) {
            disconnectMonitor();
            if (session != null) connectMonitor();
        }
        @Override public void onNullBinding(ComponentName name) { monitorStatus = "系统接收服务不可用"; }
    };

    private void connectMonitor() {
        if (!hasPreciseLocation()) {
            monitorStatus = "授权精确位置后可接收";
            return;
        }
        if (!foregroundLocation) {
            monitorStatus = "系统未允许后台 GPS 接收，可返回诊断页查看前台回调";
            return;
        }
        monitorStatus = "正在连接系统接收服务";
        try {
            monitorBound = bindService(new Intent(this, SystemLocationMonitor.class), monitor, BIND_AUTO_CREATE);
            if (!monitorBound) monitorStatus = "系统接收服务不可用";
        } catch (RuntimeException error) { monitorStatus = "系统接收服务不可用"; }
    }

    private void disconnectMonitor() {
        if (!monitorBound) return;
        monitorBound = false;
        try { unbindService(monitor); }
        catch (IllegalArgumentException error) {
            android.util.Log.w("LocationLab", "GPS receiver binding was already released", error);
        }
    }

    private boolean handleMonitor(Message message) {
        if (session == null || !monitorBound || report == null) return true;
        if (message.what == SystemLocationMonitor.READY) {
            monitorStatus = "正在接收系统 GPS";
            if (sent == 0 && status.point() == null && waitingForMonitor) {
                waitingForMonitor = false;
                clock.removeCallbacks(firstFrame);
                firstFrame.run();
            }
        } else if (message.what == SystemLocationMonitor.UNAVAILABLE) {
            monitorStatus = "当前无法接收系统 GPS";
        } else if (message.what == SystemLocationMonitor.FIX) {
            Bundle sample = message.getData();
            float accuracy = sample.getFloat("accuracy", -1);
            if (!Float.isFinite(accuracy) || accuracy < 0) return true;
            try {
                Geo.Point position = new Geo.Point(sample.getDouble("lat", Double.NaN), sample.getDouble("lon", Double.NaN));
                report.receive(position, sample.getBoolean("mock"), sample.getLong("fixNanos"), accuracy);
            } catch (IllegalArgumentException ignored) { /* Ignore invalid coordinates. */ }
        }
        return true;
    }

    private boolean waitingForMonitor;
    private final Runnable firstFrame = () -> {
        waitingForMonitor = false;
        started = lastFrame = SystemClock.elapsedRealtime();
        publish();
    };
    private Geo.Point fixed, lastPoint;
    private long started, lastFrame, sent;
    private boolean paused, outputPaused, held;
    private int cycle;
    private double liveMultiplier;
    private PlaybackTimeline timeline;
    private String notificationState;
    private final Runnable ticker = this::publish;
    private final Runnable advanceCycle = () -> {
        timeline.reset();
        lastFrame = SystemClock.elapsedRealtime();
        cycle++;
        report.loop();
        publish();
    };
    private final Runnable endRoute = () -> finish("路线回放完成");

    static Status read() { return status; }
    static boolean outputPaused() { return instance != null && instance.outputPaused; }
    static int cycle() { return instance == null ? 0 : instance.cycle; }
    static double liveMultiplier() { return instance == null ? 1 : instance.liveMultiplier; }

    static PlaybackTimeline.Progress progress(boolean geometry) {
        if (instance == null || instance.timeline == null || !status.running()) return null;
        return instance.timeline.progress(instance.movementRate(), instance.dwellRate(), geometry);
    }

    static void changeSpeed(double multiplier) {
        if (instance == null || !status.running() || !status.route() || !Double.isFinite(multiplier)
                || multiplier < .1 || multiplier > 20) return;
        instance.advance(SystemClock.elapsedRealtime());
        instance.liveMultiplier = multiplier;
        instance.reschedule();
    }

    static void toggleOutput() {
        if (instance == null || !status.running()) return;
        instance.advance(SystemClock.elapsedRealtime());
        instance.outputPaused = !instance.outputPaused;
        instance.reschedule();
    }

    static void start(Context context, List<Geo.RoutePoint> points, Scenario scenario, int rate, RunOptions options,
                      boolean loop, Geo.Place history) {
        if (status.running() || pending != null) return;
        pending = new Session(new java.util.ArrayList<>(points), scenario, rate, options, loop, history);
        status = new Status(false, points.size() > 1, false, null, 0, 0, 0, "正在启动…");
        try {
            context.startForegroundService(new Intent(context, SimulationService.class).setAction(START));
        } catch (RuntimeException exception) {
            pending = null;
            status = new Status(false, false, false, null, 0, 0, 0, "无法启动，请在应用前台重试");
        }
    }

    static void stop(Context context) {
        pending = null;
        if (instance != null) instance.finish("已停止");
        else {
            status = new Status(false, false, false, null, 0, 0, 0, "已停止");
            context.stopService(new Intent(context, SimulationService.class));
        }
    }

    static void togglePause() {
        if (instance == null || !status.running() || instance.held) return;
        instance.advance(SystemClock.elapsedRealtime());
        instance.paused = !instance.paused;
        instance.reschedule();
    }

    private void reschedule() {
        clock.removeCallbacks(ticker);
        clock.removeCallbacks(advanceCycle);
        clock.removeCallbacks(endRoute);
        publish();
    }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        locationManager = getSystemService(LocationManager.class);
        NotificationChannel channel = new NotificationChannel(CHANNEL, "定位模拟", NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? "" : intent.getAction();
        if (STOP.equals(action)) {
            pending = null;
            finish("已停止");
            return START_NOT_STICKY;
        }
        if (!START.equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            promoteForeground();
        } catch (RuntimeException exception) {
            pending = null;
            android.util.Log.w("LocationLab", "Foreground service startup failed", exception);
            finish("系统无法启动模拟服务，请返回应用前台重试");
            return START_NOT_STICKY;
        }
        Session next = pending;
        pending = null;
        if (next == null || next.points().isEmpty()) {
            if (session == null) finish("已停止");
            return START_NOT_STICKY;
        }
        clock.removeCallbacksAndMessages(null);
        disconnectMonitor();
        session = next;
        plan = session.scenario();
        if (plan == null && session.points().size() > 1) plan = Scenario.fromRoute("手绘或导入路线", session.points(), session.options().accuracy());
        report = new RunReport(plan);
        timeline = plan == null ? null : new PlaybackTimeline(plan);
        paused = outputPaused = held = false;
        cycle = 1;
        liveMultiplier = 1;
        notificationState = null;
        sent = 0;
        lastPoint = null;
        fixed = next.points().get(0).point();
        started = lastFrame = SystemClock.elapsedRealtime();
        providerRetryAfter.clear();
        try {
            if (!testProviders.contains(PROVIDER)) registerProvider(PROVIDER);
            connectMonitor();
            waitingForMonitor = monitorBound;
            if (waitingForMonitor) clock.postDelayed(firstFrame, 1100);
            else firstFrame.run();
        } catch (SecurityException exception) {
            finish("请在开发者选项中将 LocationLab 设为模拟位置信息应用");
        } catch (RuntimeException exception) {
            finish("系统未能启用 GPS 模拟。请检查定位开关和系统设置");
        }
        return START_NOT_STICKY;
    }

    private void registerProvider(String name) {
        boolean gps = PROVIDER.equals(name);
        boolean network = LocationManager.NETWORK_PROVIDER.equals(name);
        int power = gps ? ProviderProperties.POWER_USAGE_HIGH : ProviderProperties.POWER_USAGE_MEDIUM;
        if (Build.VERSION.SDK_INT >= 31) {
            ProviderProperties properties = new ProviderProperties.Builder()
                    .setHasNetworkRequirement(network).setHasSatelliteRequirement(gps)
                    .setHasAltitudeSupport(true).setHasSpeedSupport(true).setHasBearingSupport(true)
                    .setPowerUsage(power).setAccuracy(ProviderProperties.ACCURACY_FINE).build();
            locationManager.addTestProvider(name, properties);
        } else {
            locationManager.addTestProvider(name, network, gps, false, false,
                    true, true, true, power, ProviderProperties.ACCURACY_FINE);
        }
        testProviders.add(name);
        locationManager.setTestProviderEnabled(name, true);
    }

    private void submitToProvider(String name, Location sample) {
        if (!testProviders.contains(name)) registerProvider(name);
        try {
            locationManager.setTestProviderLocation(name, sample);
        } catch (IllegalArgumentException lostProvider) {
            // A provider can disappear while the session is running. Retry the same sample once.
            registerProvider(name);
            locationManager.setTestProviderLocation(name, sample);
        }
    }

    private void submitToSecondaryProviders(Location sample, long now) {
        for (String name : SECONDARY_PROVIDERS) {
            if (now < providerRetryAfter.getOrDefault(name, 0L)) continue;
            try {
                if (!testProviders.contains(name) && !locationManager.getAllProviders().contains(name)) {
                    providerRetryAfter.put(name, now + PROVIDER_RETRY_MS);
                    continue;
                }
                Location copy = new Location(sample);
                copy.setProvider(name);
                submitToProvider(name, copy);
                providerRetryAfter.remove(name);
            } catch (RuntimeException error) {
                removeProvider(name);
                providerRetryAfter.put(name, now + PROVIDER_RETRY_MS);
                android.util.Log.w("LocationLab", "Secondary test provider unavailable: " + name, error);
            }
        }
    }

    private double movementRate() { return session.rate() * liveMultiplier; }
    private double dwellRate() { return session.rate(); }

    private void advance(long now) {
        if (timeline != null && !paused && !outputPaused && !held) {
            timeline.advance(Math.max(0, now - lastFrame), movementRate(), dwellRate());
        }
        lastFrame = now;
    }

    private void publish() {
        if (session == null) return;
        RunOptions options = session.options();
        long now = SystemClock.elapsedRealtime();
        long timeout = options.duration() == 0 ? Long.MAX_VALUE : started + options.duration() * 1000L;
        advance(Math.min(now, timeout));
        boolean route = timeline != null;
        long duration = route ? plan.duration() : 0;
        long elapsed = route ? timeline.elapsed() : 0;
        boolean due = !held && now >= timeout;
        if (due && !options.keepLast()) { finish("已到设置时长"); return; }
        if (due) held = true;
        boolean inactive = paused || outputPaused || held;
        Scenario.Sample reading = route ? plan.sample(elapsed, movementRate(), inactive)
                : new Scenario.Sample(fixed, options.accuracy(), 0, 0);
        if (held && lastPoint != null) reading = new Scenario.Sample(lastPoint, options.accuracy(), 0, 0);

        if (reading != null && !outputPaused && (!paused || held || lastPoint == null)) {
            Geo.Point point = reading.point();
            Location sample = new Location(PROVIDER);
            sample.setLatitude(point.lat());
            sample.setLongitude(point.lon());
            sample.setAltitude(options.altitude());
            sample.setAccuracy(reading.accuracy());
            sample.setSpeed(reading.speed());
            sample.setBearing(reading.bearing());
            sample.setTime(System.currentTimeMillis());
            sample.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
            try {
                submitToProvider(PROVIDER, sample);
                submitToSecondaryProviders(sample, now);
                if (sent == 0) recordRun(point);
                sent++;
                report.submit(point, sample.getElapsedRealtimeNanos(), elapsed);
                lastPoint = point;
            } catch (SecurityException exception) {
                finish("模拟授权已失效，请检查开发者选项");
                return;
            } catch (RuntimeException exception) {
                finish("系统拒绝了这次定位更新");
                return;
            }
        }
        String state = outputPaused ? "定位输出已暂停" : held ? "保持最终位置" : paused ? "已暂停"
                : reading == null ? "场景断流" : null;
        status = new Status(true, route, paused || outputPaused, lastPoint, elapsed, duration, sent, state);
        updateNotification(state);
        long delay = options.interval();
        if (route && !inactive && elapsed >= duration) {
            if (session.loop()) {
                clock.postDelayed(advanceCycle, Math.min(350, Math.max(1, timeout - now)));
                return;
            }
            if (options.keepLast()) {
                held = true;
                status = new Status(true, true, false, lastPoint, elapsed, duration, sent, "保持最终位置");
                updateNotification("保持最终位置");
            } else {
                clock.postDelayed(endRoute, 350);
                return;
            }
        } else if (route && !inactive) delay = timeline.delayUntilNext(options.interval(), movementRate(), dwellRate());
        clock.postDelayed(ticker, Math.max(1, held ? delay : Math.min(delay, timeout - now)));
    }

    private void recordRun(Geo.Point first) {
        Geo.Place place = session.history();
        var prefs = getSharedPreferences("location_lab", MODE_PRIVATE);
        try {
            org.json.JSONArray queue = new org.json.JSONArray(prefs.getString("unread_runs", "[]"));
            if (queue.length() >= PlaceHistory.LIMIT) queue.remove(0);
            queue.put(new org.json.JSONObject().put("name", place.name()).put("detail", place.detail())
                    .put("lat", first.lat()).put("lon", first.lon()).put("zoom", place.zoom())
                    .put("time", System.currentTimeMillis()));
            prefs.edit().putString("unread_runs", queue.toString()).apply();
        } catch (org.json.JSONException error) {
            android.util.Log.w("LocationLab", "Could not store the session history", error);
        }
    }

    private void updateNotification(String state) {
        String next = state == null ? session.points().size() > 1
                ? session.loop() ? "路线模拟中 · 第 " + cycle + " 圈" : "路线模拟中" : "单点模拟中" : state;
        if (next.equals(notificationState)) return;
        notificationState = next;
        getSystemService(NotificationManager.class).notify(ID, notification());
    }

    private boolean hasPreciseLocation() {
        return checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void promoteForeground() {
        Notification ongoing = notification();
        foregroundLocation = false;
        if (Build.VERSION.SDK_INT < 29) {
            startForeground(ID, ongoing);
            foregroundLocation = true;
            return;
        }
        int simulationType = Build.VERSION.SDK_INT >= 34 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE : 0;
        if (hasPreciseLocation()) {
            try {
                startForeground(ID, ongoing, simulationType | ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
                foregroundLocation = true;
                return;
            } catch (SecurityException error) {
                android.util.Log.w("LocationLab", "Could not start the optional GPS receiver", error);
            }
        }
        startForeground(ID, ongoing, simulationType);
    }

    private Notification notification() {
        int immutable = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), immutable);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, SimulationService.class).setAction(STOP), immutable);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_lab)
                .setContentTitle("LocationLab 正在模拟位置")
                .setContentText(notificationState == null ? "打开实验台查看状态，或停止模拟" : notificationState)
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "停止", stop).build())
                .build();
    }

    private void removeProvider(String name) {
        if (!testProviders.contains(name)) return;
        try {
            locationManager.removeTestProvider(name);
            testProviders.remove(name);
        } catch (RuntimeException error) {
            android.util.Log.w("LocationLab", "Could not remove test provider: " + name, error);
        }
    }

    private void clearProviders() {
        for (String name : new ArrayList<>(testProviders)) removeProvider(name);
        providerRetryAfter.clear();
    }

    private void finish(String message) {
        clock.removeCallbacksAndMessages(null);
        waitingForMonitor = false;
        disconnectMonitor();
        monitorStatus = "会话已结束";
        clearProviders();
        if (session != null && report != null) report.finish(message);
        status = new Status(false, status.route(), false, lastPoint, status.elapsed(), status.duration(), sent, message);
        session = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        clock.removeCallbacksAndMessages(null);
        clearProviders();
        if (status.running()) {
            status = new Status(false, status.route(), false, lastPoint, status.elapsed(), status.duration(), sent, "已停止");
        }
        disconnectMonitor();
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
