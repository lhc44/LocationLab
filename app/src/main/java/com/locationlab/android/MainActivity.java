package com.locationlab.android;

import android.Manifest;
import android.app.Activity;
import android.app.AppOpsManager;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.locationlab.android.LabUi.*;
import static com.locationlab.android.LabUi.Icon;
import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

public final class MainActivity extends Activity {
    private static final int MAP = 0, ROUTE = 1, SAVED = 2, PROBE = 3;
    private static final int IMPORT = 31, LOCATION = 32, NOTIFICATIONS = 33, EXPORT = 34, CURRENT_LOCATION = 36;
    private enum Mode { SINGLE, ROUTE }
    private enum SingleMode { FIXED, CIRCLE, POLYGON }
    private static final int MAX_MANUAL_POINTS = 200;
    private static final ExecutorService IO = Executors.newFixedThreadPool(2);
    private static final Geo.Place DEFAULT_PLACE =
            place("天津", "天津市 · 城市中心", 39.12750, 117.19940, 14.7);

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayList<Geo.RoutePoint> track = new ArrayList<>();
    private final ArrayList<SimulationStop> legacyStops = new ArrayList<>();
    private final ArrayList<Geo.Point> vertices = new ArrayList<>();
    private record SavedPlan(String name, Mode mode, SingleMode single, Geo.Place center, int radius,
                             List<Geo.Point> vertices, List<Geo.RoutePoint> track, double speed, int style,
                             RunOptions options, int rate, boolean imported, Scenario scenario) {
        SavedPlan renamed(String title) {
            return new SavedPlan(title, mode, single, center, radius, vertices, track, speed, style, options, rate, imported, scenario);
        }
        String type() {
            if (mode == Mode.ROUTE) return "路线";
            return switch (single) { case FIXED -> "固定点"; case CIRCLE -> "圆形随机"; case POLYGON -> "多边形随机"; };
        }
        Geo.Place searchPlace() {
            if (mode == Mode.ROUTE && !track.isEmpty()) return new Geo.Place(name, type(), track.get(0).point(), 16);
            if (single == SingleMode.POLYGON && !vertices.isEmpty()) return new Geo.Place(name, type(), vertices.get(0), 16);
            return new Geo.Place(name, type(), center.point(), center.zoom());
        }
    }
    private final ArrayList<SavedPlan> saved = new ArrayList<>();
    private SavedPlan editingPlan;
    private final PlaceHistory history = new PlaceHistory();
    private boolean favorites;
    private final LocationListener receiver = new LocationListener() {
        @Override public void onLocationChanged(Location location) {
            received = location;
            if (!isMock(location)) lastRealLocation = location;
            receivedCount++;
            refreshStatus();
        }
        @Override public void onProviderEnabled(String provider) { refreshStatus(); }
        @Override public void onProviderDisabled(String provider) { refreshStatus(); }
        @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
    };
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            refreshStatus();
            main.postDelayed(this, 300);
        }
    };

    private LabUi ui;
    private FrameLayout root;
    private FrameLayout body;
    private FrameLayout searchPage;
    private LinearLayout navigation;
    private LinearLayout searchResults;
    private EditText searchInput;
    private LabMap map;
    private boolean mapForeground;
    private boolean satellite;
    private String searchCity;
    private TextView cityAction;
    private BaiduPlaceSearch baiduSearch;
    private final Runnable autoSearch = () -> searchOnline(false);
    private SharedPreferences prefs;
    private LocationManager locations;
    private Location received;
    private Location lastRealLocation;
    private LocationListener locateListener;
    private Runnable locateTimeout;
    private long receivedCount;
    private boolean listening;
    private Geo.Place target = DEFAULT_PLACE;
    private Geo.Point camera;
    private double cameraZoom = DEFAULT_PLACE.zoom();
    private int tab;
    private int rate = 1;
    private RunOptions runOptions = RunOptions.DEFAULT;
    private SingleMode singleMode = SingleMode.FIXED;
    private int radius = 100;
    private double routeSpeed = 5;
    private int runStyle;
    private boolean importedTiming;
    private int insertAt = -1;
    private long shownElapsed = -1;
    private boolean detailsExpanded = true;
    private boolean choosing;
    private Mode mode = Mode.SINGLE;
    private Geo.Place candidate;
    private String query = "";
    private String routeTitle = "测试路线";
    private Scenario scenario;
    private Scenario pendingScenario;
    private boolean legacyLoop;
    private String exportText;
    private TextView probeEvidence;
    private int searchVersion;
    private String lastMessage;
    private TextView headerStatus;
    private TextView headline;
    private TextView caption;
    private TextView coordinate;
    private TextView mapAction;
    private TextView mapOption;
    private TextView planOption;
    private LinearLayout details;
    private TextView mapHint;
    private TextView mapLayer;
    private TextView footerNote;
    private TextView routeRun;
    private TextView routePause;
    private TextView routeProgress;
    private TextView probeSender;
    private TextView probeReceiver;
    private TextView probeSetup;
    private int safeTop, safeBottom, safeLeft, safeRight;
    private int osTop, osBottom;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new LabUi(this);
        prefs = getSharedPreferences("location_lab", MODE_PRIVATE);
        locations = getSystemService(LocationManager.class);
        readState();

        satellite = prefs.getBoolean("baidu_satellite", false);
        searchCity = prefs.getString("baidu_search_city", "天津");
        if (state != null) {
            tab = state.getInt("tab", MAP);
            query = state.getString("query", "");
            exportText = state.getString("exportText");
            choosing = state.getBoolean("choosing");
            camera = new Geo.Point(state.getDouble("cameraLat", camera.lat()), state.getDouble("cameraLon", camera.lon()));
            cameraZoom = state.getDouble("cameraZoom", cameraZoom);
            String staged = state.getString("candidate");
            if (staged != null) try { candidate = readPlace(new JSONObject(staged)); }
            catch (Exception ignored) { /* Keep the restored map center. */ }
        }
        root = new FrameLayout(this);
        root.setBackgroundColor(PAPER);
        setContentView(root);
        initWindow();
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                applySystemBarAppearance(view);
                android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                safeTop = safe.top;
                safeLeft = safe.left;
                safeRight = safe.right;
                osTop = safe.top;
                osBottom = safe.bottom;
                safeBottom = Math.max(safe.bottom, insets.getInsets(WindowInsets.Type.ime()).bottom);
            }
            applyInsets();
            return insets;
        });
        rebuild();
        root.requestApplyInsets();
    }

    private void initWindow() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        } else {
            getWindow().setStatusBarColor(PAPER);
            getWindow().setNavigationBarColor(PAPER);
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        if (Build.VERSION.SDK_INT >= 29) getWindow().setNavigationBarContrastEnforced(false);
    }

    private void applySystemBarAppearance(View view) {
        if (Build.VERSION.SDK_INT < 30) return;
        // Insets dispatch follows window attachment. Get the controller from the view, not PhoneWindow.
        WindowInsetsController controller = view.getWindowInsetsController();
        if (controller == null) return;
        int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        if ((controller.getSystemBarsAppearance() & light) != light) {
            controller.setSystemBarsAppearance(light, light);
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("tab", tab);
        state.putString("query", query);
        if (exportText != null && exportText.length() < 100_000) state.putString("exportText", exportText);
        state.putBoolean("choosing", choosing);
        if (candidate != null) try { state.putString("candidate", writePlace(candidate).toString()); }
        catch (Exception ignored) { /* The camera center is still restored. */ }
        state.putDouble("cameraLat", camera.lat());
        state.putDouble("cameraLon", camera.lon());
        state.putDouble("cameraZoom", cameraZoom);
    }

    @Override protected void onStart() {
        super.onStart();
        main.post(ticker);
        attachReceiver();
    }

    @Override protected void onResume() {
        super.onResume();
        mapForeground = true;
        if (map != null) map.foreground(true);
    }

    @Override protected void onPause() {
        mapForeground = false;
        if (map != null) map.foreground(false);
        super.onPause();
    }

    @Override protected void onStop() {
        main.removeCallbacks(ticker);
        cancelCurrentLocation();
        if (listening) {
            locations.removeUpdates(receiver);
            listening = false;
        }
        saveState();
        super.onStop();
    }

    @Override protected void onDestroy() {
        cancelBaiduSearch();
        if (map != null) map.dispose();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (searchPage != null) closeSearch();
        else if (choosing) { choosing = false; candidate = null; insertAt = -1; refreshMap(); }
        else if (tab != MAP) changeTab(MAP);
        else super.onBackPressed();
    }

    private void applyInsets() {
        View frame = root.getChildAt(0);
        if (frame != null) frame.setPadding(safeLeft, osTop, safeRight, osBottom);
        if (searchPage != null) searchPage.setPadding(safeLeft, safeTop, safeRight, safeBottom);
    }

    private int dp(float value) { return ui.dp(value); }

    private static Geo.Place place(String label, String detail, double lat, double lon, double zoom) {
        return new Geo.Place(label, detail, new Geo.Point(lat, lon), zoom);
    }

    private LinearLayout.LayoutParams lp(int width, int height) {
        return new LinearLayout.LayoutParams(width < 0 ? width : dp(width), height < 0 ? height : dp(height));
    }

    private FrameLayout.LayoutParams overlay(int width, int height, int gravity, int left, int top, int right, int bottom) {
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(width < 0 ? width : dp(width),
                height < 0 ? height : dp(height), gravity);
        params.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return params;
    }

    private void space(LinearLayout group, int height) {
        group.addView(new View(this), lp(MATCH_PARENT, height));
    }

    private TextView single(TextView text) {
        text.setSingleLine();
        text.setEllipsize(TextUtils.TruncateAt.END);
        return text;
    }

    private void rebuild() {
        root.removeAllViews();
        LinearLayout frame = ui.vertical();
        root.addView(frame, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        frame.addView(header(), lp(MATCH_PARENT, 34));
        body = new FrameLayout(this);
        frame.addView(body, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
        navigation = ui.horizontal();
        navigation.setBackground(ui.shape(LIGHT, 16, LINE));
        navigation.setPadding(dp(3), dp(3), dp(3), dp(3));
        LinearLayout.LayoutParams bottom = lp(MATCH_PARENT, 54);
        bottom.setMargins(dp(14), dp(1), dp(14), dp(3));
        frame.addView(navigation, bottom);
        applyInsets();
        showPage();
    }

    private View header() {
        LinearLayout row = ui.horizontal();
        row.setPadding(dp(15), 0, dp(13), 0);
        TextView title = single(ui.text("LocationLab", 17, INK, true));
        row.addView(title, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        headerStatus = single(ui.action("待机", null, GREEN, LIGHT, 12, this::statusMenu));
        row.addView(headerStatus, lp(100, 30));
        return row;
    }

    private void changeTab(int next) {
        if (searchPage != null) closeSearch();
        if (tab == next) return;
        choosing = false;
        candidate = null;
        insertAt = -1;
        tab = next;
        showPage();
    }

    private void showPage() {
        if (map != null) map.dispose();
        body.removeAllViews();
        navigation.removeAllViews();
        map = null;
        headline = caption = coordinate = mapAction = mapOption = planOption = footerNote = mapHint = null;
        routeRun = routePause = routeProgress = probeSender = probeReceiver = probeSetup = probeEvidence = null;
        View content = switch (tab) {
            case ROUTE -> routePage();
            case SAVED -> savedPage();
            case PROBE -> probePage();
            default -> mapPage();
        };
        body.addView(content, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        String[] labels = {"地图", "收藏"};
        Icon[] icons = {Icon.PIN, Icon.STAR};
        for (int i = 0; i < labels.length; i++) {
            final int position = i == 0 ? MAP : SAVED;
            boolean current = tab == position;
            int color = current ? WHITE : GREEN;
            TextView item = ui.action(labels[i], null, color, current ? GREEN : WHITE, 12, () -> changeTab(position));
            item.setTextSize(12);
            item.setPadding(0, dp(5), 0, dp(5));
            item.setCompoundDrawables(null, ui.drawable(icons[i], color, 16), null, null);
            item.setCompoundDrawablePadding(dp(2));
            item.setSelected(current);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, MATCH_PARENT, 1);
            if (i > 0) params.leftMargin = dp(3);
            navigation.addView(item, params);
        }
        if (map != null) refreshMap();
        refreshStatus();
    }

    private View mapPage() {
        LinearLayout layout = ui.vertical();
        layout.setPadding(dp(14), dp(3), dp(14), dp(1));
        layout.addView(modeBar(), lp(MATCH_PARENT, 31));
        space(layout, 4);
        FrameLayout field = mapField();
        LinearLayout card = mapCard();
        Configuration window = getResources().getConfiguration();
        boolean wide = window.screenWidthDp >= 600 || window.orientation == Configuration.ORIENTATION_LANDSCAPE;
        if (wide) {
            LinearLayout split = ui.horizontal();
            split.setGravity(Gravity.TOP);
            split.addView(field, new LinearLayout.LayoutParams(0, MATCH_PARENT, 1));
            ScrollView scroll = new ScrollView(this);
            scroll.setFillViewport(false);
            scroll.addView(card);
            LinearLayout.LayoutParams side = lp(285, MATCH_PARENT);
            side.leftMargin = dp(10);
            split.addView(scroll, side);
            layout.addView(split, lp(MATCH_PARENT, MATCH_PARENT));
        } else {
            layout.addView(field, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
            space(layout, 5);
            layout.addView(card, lp(MATCH_PARENT, WRAP_CONTENT));
        }
        return layout;
    }

    private LinearLayout modeBar() {
        LinearLayout row = ui.horizontal();
        String[] labels = {"单点", "路线"};
        for (Mode value : Mode.values()) {
            boolean active = mode == value;
            TextView button = ui.action(labels[value.ordinal()], null, active ? INK : SAGE, active ? MINT : LIGHT, 13,
                    () -> changeMode(value));
            button.setSelected(active);
            LinearLayout.LayoutParams slot = new LinearLayout.LayoutParams(0, MATCH_PARENT, 1);
            slot.setMargins(dp(2), 0, dp(2), 0);
            row.addView(button, slot);
        }
        return row;
    }

    private void changeMode(Mode value) {
        if (value == mode) return;
        if (simulationBusy()) { toast("请先停止当前模拟"); return; }
        mode = value;
        choosing = false;
        candidate = null;
        insertAt = -1;
        saveState();
        showPage();
    }

    private FrameLayout mapField() {
        FrameLayout field = new FrameLayout(this);
        field.setBackground(ui.shape(0xffe8eee2, 24, LINE));
        field.setClipToOutline(true);
        map = new LabMap(this, camera, cameraZoom, satellite, new LabMap.Listener() {
            @Override public void picked(Geo.Point point) {
                if (simulationBusy()) return;
                if (choosing) {
                    candidate = null;
                    map.center(point, map.zoom());
                    refreshMap();
                } else selectPlace(new Geo.Place("地图选点", "百度地图", point, map.zoom()), false);
            }
            @Override public void cameraChanged() {
                camera = map.center();
                cameraZoom = map.zoom();
                if (choosing) refreshMap();
            }
            @Override public boolean markerPicked(int index) {
                if (choosing || simulationBusy()) return false;
                if (mode == Mode.ROUTE && index >= 0 && index < track.size()) { pointActions(index); return true; }
                if (mode == Mode.SINGLE && singleMode == SingleMode.POLYGON && index >= 0 && index < vertices.size()) {
                    vertexActions(index); return true;
                }
                return false;
            }
            @Override public void markerDragged(int index, Geo.Point point, boolean done) {
                if (simulationBusy() || index < 0) return;
                if (mode == Mode.ROUTE && index < track.size()) {
                    track.set(index, track.get(index).at(point));
                    if (done) markRouteEdited();
                } else if (mode == Mode.SINGLE && singleMode == SingleMode.POLYGON && index < vertices.size()) {
                    vertices.set(index, point);
                } else return;
                updateMapGeometry(!done);
                if (done) { saveState(); refreshMap(); }
            }
        });
        map.selected(mode == Mode.SINGLE ? target.point() : null);
        updateMapPoints();
        field.addView(map, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        map.foreground(mapForeground);
        LabMap visible = map;
        if (!BuildConfig.BAIDU_CONFIGURED) map.showStatus("此构建尚未配置百度地图 AK");
        else if (prefs.getBoolean("baidu_map_consent", false)) {
            visible.post(() -> { if (map == visible && !isDestroyed()) visible.start(); });
        } else {
            field.addView(ui.action("启用百度地图", Icon.LAYERS, INK, WHITE, 15, () -> requestBaiduConsent(null)),
                    overlay(WRAP_CONTENT, 49, Gravity.CENTER, 0, 0, 0, 0));
        }

        LinearLayout search = ui.horizontal();
        search.setBackground(ui.shape(WHITE, 17, LINE));
        search.setElevation(dp(3));
        TextView goSearch = single(ui.action("搜索地址或坐标", Icon.SEARCH, INK, WHITE, 16, this::openSearch));
        goSearch.setGravity(Gravity.CENTER_VERTICAL);
        goSearch.setPadding(dp(15), 0, dp(4), 0);
        search.addView(goSearch, new LinearLayout.LayoutParams(0, MATCH_PARENT, 1));
        View separator = new View(this);
        separator.setBackgroundColor(LINE);
        search.addView(separator, lp(1, 24));
        search.addView(ui.icon(Icon.KEYBOARD, "输入经纬度", GREEN, WHITE, 16, this::coordinateDialog), lp(48, 48));
        field.addView(search, overlay(MATCH_PARENT, 52, Gravity.TOP, 11, 10, 11, 0));

        mapLayer = single(ui.action(satellite ? "百度卫星图" : "百度地图", Icon.LAYERS, INK, WHITE, 15, this::mapTypeDialog));
        mapLayer.setTextSize(12);
        mapLayer.setElevation(dp(2));
        field.addView(mapLayer, overlay(WRAP_CONTENT, 48, Gravity.TOP | Gravity.START, 11, 70, 0, 0));

        mapHint = single(ui.text("拖动地图，将准星移到目标位置", 11, INK, true));
        mapHint.setGravity(Gravity.CENTER);
        mapHint.setPadding(dp(11), 0, dp(11), 0);
        mapHint.setBackground(ui.shape(WHITE, 14, LINE));
        mapHint.setVisibility(View.GONE);
        field.addView(mapHint, overlay(WRAP_CONTENT, 30, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, 0, 0, 33));

        LinearLayout controls = ui.vertical();
        controls.setElevation(dp(2));
        controls.setBackground(ui.shape(WHITE, 17, LINE));
        controls.addView(ui.icon(Icon.PLUS, "放大地图", INK, WHITE, 17, () -> map.zoomBy(1)), lp(48, 48));
        controls.addView(ui.icon(Icon.MINUS, "缩小地图", INK, WHITE, 17, () -> map.zoomBy(-1)), lp(48, 48));
        controls.addView(ui.icon(Icon.TARGET, "当前位置", GREEN, WHITE, 17, this::useCurrentLocation), lp(48, 48));
        field.addView(controls, overlay(48, WRAP_CONTENT, Gravity.BOTTOM | Gravity.END, 0, 0, 11, 31));
        return field;
    }

    private LinearLayout mapCard() {
        LinearLayout card = ui.vertical();
        card.setPadding(dp(10), dp(3), dp(10), dp(6));
        card.setBackground(ui.shape(DARK, 17, 0));
        details = ui.horizontal();
        LinearLayout labels = ui.vertical();
        caption = single(ui.text("", 11, SOFT_GREEN, true));
        caption.setVisibility(View.GONE);
        headline = single(ui.text(target.name(), 14, WHITE_GREEN, true));
        coordinate = single(ui.text(target.point().display(), 11, SOFT_GREEN, false));
        labels.addView(headline, lp(MATCH_PARENT, WRAP_CONTENT));
        labels.addView(coordinate, lp(MATCH_PARENT, WRAP_CONTENT));
        details.addView(labels, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        TextView more = ui.icon(Icon.MENU, "地图操作菜单", WHITE_GREEN, 0xff315a4b, 12, this::targetMenu);
        LinearLayout.LayoutParams moreSlot = lp(48, 48);
        moreSlot.setMargins(dp(8), 0, 0, dp(3));
        details.addView(more, moreSlot);
        card.addView(details);
        LinearLayout actions = ui.horizontal();
        mapAction = single(ui.action("启动模拟", null, INK, MINT, 13, this::mapPrimary));
        planOption = single(ui.action("固定点", null, WHITE_GREEN, 0xff2b5044, 13, this::planAction));
        mapOption = single(ui.action("精确选点", null, WHITE_GREEN, 0xff2b5044, 13, this::togglePicking));
        actions.addView(mapAction, new LinearLayout.LayoutParams(0, dp(48), 1.1f));
        for (TextView action : new TextView[]{planOption, mapOption}) {
            LinearLayout.LayoutParams slot = new LinearLayout.LayoutParams(0, dp(48), 1);
            slot.leftMargin = dp(7);
            actions.addView(action, slot);
        }
        card.addView(actions, lp(MATCH_PARENT, 48));
        footerNote = ui.text("", 10, SOFT_GREEN, false);
        footerNote.setOnClickListener(v -> { detailsExpanded = !detailsExpanded; refreshStatus(); });
        footerNote.setContentDescription("路线进度，点击展开或收起");
        card.addView(footerNote, lp(MATCH_PARENT, WRAP_CONTENT));
        footerNote.setVisibility(View.GONE);
        return card;
    }

    private void planAction() {
        SimulationService.Status state = SimulationService.read();
        if (state.running()) {
            if (map != null && state.point() != null) {
                map.active(state.point());
                map.center(state.point(), map.zoom());
            }
        } else if (!simulationBusy()) {
            if (mode == Mode.ROUTE) pointsDialog();
            else singleModeDialog();
        }
    }

    private void togglePicking() {
        if (simulationBusy()) return;
        if (choosing) {
            choosing = false;
            candidate = null;
            insertAt = -1;
        } else choosing = true;
        refreshMap();
    }

    private void refreshMap() {
        if (map == null || headline == null) return;
        SimulationService.Status state = SimulationService.read();
        map.selecting(choosing);
        mapHint.setVisibility(choosing && map.ready() ? View.VISIBLE : View.GONE);
        if (choosing) {
            Geo.Place place = pickedPlace();
            headline.setText(insertAt >= 0 ? "选择要插入的位置" : "精确选点");
            coordinate.setText(place.point().display());
        } else if (mode == Mode.ROUTE) {
            headline.setText(track.isEmpty() ? "点击地图加路线点" : "路线 · " + track.size() + " 个点");
            coordinate.setText(routeSpeedLabel() + " · " + styleLabel());
        } else if (singleMode == SingleMode.POLYGON) {
            headline.setText("多边形 · " + vertices.size() + " 个顶点");
            coordinate.setText(vertices.size() < 3 ? "点击地图添加顶点" : polygonStatus());
        } else {
            headline.setText(target.name());
            coordinate.setText(target.point().display() + (singleMode == SingleMode.CIRCLE ? " · 半径 " + radius + " 米" : ""));
        }
        mapAction.setText(choosing ? (mode == Mode.ROUTE || singleMode == SingleMode.POLYGON ? "加入点位" : "确定位置")
                : state.running() ? "停止模拟" : "启动模拟");
        planOption.setText(state.running() ? "当前位置"
                : mode == Mode.ROUTE ? "路线设置" : singleModeLabel());
        planOption.setEnabled(!state.running() || state.point() != null);
        mapOption.setText(choosing ? "取消选点" : state.running() && state.route() ? "实时速度" : "精确选点");
        mapOption.setOnClickListener(v -> {
            if (SimulationService.read().running() && SimulationService.read().route() && scenario == null
                    && !importedTiming) liveSpeedDialog();
            else togglePicking();
        });
        mapOption.setEnabled(!state.running() || state.route() && scenario == null && !importedTiming);
    }

    private String polygonStatus() {
        try { new RandomArea.Polygon(vertices); return "拖动顶点可调整边界"; }
        catch (IllegalArgumentException e) { return e.getMessage(); }
    }

    private String singleModeLabel() {
        return switch (singleMode) { case FIXED -> "固定点"; case CIRCLE -> "圆内随机"; case POLYGON -> "多边形"; };
    }

    private String styleLabel() { return new String[]{"单次", "循环", "往返"}[runStyle]; }
    private String speedText() { return String.format(Locale.US, "%s", routeSpeed == (int) routeSpeed ? Integer.toString((int) routeSpeed) : Double.toString(routeSpeed)); }
    private String routeSpeedLabel() { return (scenario != null || importedTiming) ? rate + "× 回放" : speedText() + " 公里/小时"; }

    private Geo.Place pickedPlace() {
        Geo.Point point = map.center();
        if (candidate != null && Geo.distance(candidate.point(), point) < .25) return candidate;
        return new Geo.Place("地图选点", "百度地图", point, map.zoom());
    }

    private void mapPrimary() {
        if ("正在启动…".equals(SimulationService.read().message())) return;
        if (choosing) selectPlace(pickedPlace(), true);
        else if (SimulationService.read().running()) {
            SimulationService.stop(this);
            refreshStatus();
        } else if (mode == Mode.ROUTE) playRoute();
        else {
            try {
                java.util.Random random = RandomArea.generator(runOptions.seed());
                Geo.Point point = switch (singleMode) {
                    case FIXED -> target.point();
                    case CIRCLE -> RandomArea.circle(target.point(), radius, random);
                    case POLYGON -> new RandomArea.Polygon(vertices).sample(random);
                };
                startSimulation(Collections.singletonList(new Geo.RoutePoint(point, 0)), null);
            } catch (IllegalArgumentException e) { toast(e.getMessage()); }
        }
    }

    private void playRoute() {
        if (track.size() < 2) { toast("请先添加至少两个路线点"); return; }
        try { startSimulation(track, routePlan()); }
        catch (IllegalArgumentException e) { toast(e.getMessage()); }
    }

    private Scenario routePlan() {
        if (scenario != null && runStyle != 2) return scenario;
        if (importedTiming && runStyle != 2) return Scenario.fromRoute(routeTitle, track, runOptions.accuracy());
        List<Geo.RoutePoint> points = runStyle == 2 ? PlaybackTimeline.roundTrip(track) : track;
        return Scenario.paced(routeTitle, points, routeSpeed, runOptions.accuracy(), runOptions.interval());
    }

    private void selectPlace(Geo.Place place) { selectPlace(place, true); }

    private void selectPlace(Geo.Place place, boolean recenter) {
        if (simulationBusy()) { toast("请先停止当前模拟"); return; }
        if (mode == Mode.SINGLE && singleMode != SingleMode.POLYGON) {
            commit(place, recenter);
            return;
        }
        if (tab != MAP) changeTab(MAP);
        if (mode == Mode.ROUTE) {
            if (track.size() >= MAX_MANUAL_POINTS) { toast("路线最多添加 200 个手选点"); return; }
            track.add(insertAt < 0 ? track.size() : Math.min(insertAt, track.size()),
                    new Geo.RoutePoint(place.point(), 0, false, 0, 0, place.name()));
            markRouteEdited();
        } else {
            if (vertices.size() >= RandomArea.MAX_VERTICES) { toast("区域最多添加 80 个顶点"); return; }
            vertices.add(insertAt < 0 ? vertices.size() : Math.min(insertAt, vertices.size()), place.point());
        }
        choosing = false;
        candidate = null;
        insertAt = -1;
        if (recenter) map.center(place.point(), place.zoom());
        history.record(place, false, System.currentTimeMillis());
        redrawEdits();
    }

    private void commit(Geo.Place place, boolean recenter) {
        history.record(place, false, System.currentTimeMillis());
        choosing = false;
        candidate = null;
        target = place;
        if (recenter) { camera = target.point(); cameraZoom = target.zoom(); }
        if (tab != MAP) changeTab(MAP);
        if (map != null) {
            if (recenter) map.center(camera, cameraZoom);
            updateMapPoints();
        }
        saveState();
        refreshMap();
    }

    private boolean simulationBusy() {
        SimulationService.Status status = SimulationService.read();
        return status.running() || "正在启动…".equals(status.message());
    }

    private void updateMapPoints() { updateMapGeometry(false); }

    private void updateMapGeometry(boolean dragging) {
        if (map == null) return;
        boolean route = mode == Mode.ROUTE;
        boolean polygon = !route && singleMode == SingleMode.POLYGON;
        map.setGeometry(route ? track : Collections.emptyList(), polygon ? vertices : Collections.emptyList(),
                !route && !polygon ? target.point() : null,
                route ? scenario == null ? null : scenario.fence
                        : singleMode == SingleMode.CIRCLE ? new Scenario.Fence("radius", target.point(), radius) : null,
                dragging, !simulationBusy());
    }

    private void redrawEdits() { saveState(); updateMapPoints(); refreshMap(); }

    private void singleModeDialog() {
        LinearLayout rows = dialogBody();
        for (SingleMode value : SingleMode.values()) {
            String title = switch (value) { case FIXED -> "固定点"; case CIRCLE -> "圆形随机"; case POLYGON -> "多边形随机"; };
            String hint = switch (value) { case FIXED -> "停在地图选中的位置"; case CIRCLE -> "半径 " + radius + " 米";
                case POLYGON -> vertices.size() + " 个顶点"; };
            rows.addView(item(title, hint, value == SingleMode.FIXED ? Icon.PIN : value == SingleMode.CIRCLE ? Icon.TARGET : Icon.LAYERS,
                    () -> {
                        dismissCurrent();
                        singleMode = value;
                        choosing = false;
                        insertAt = -1;
                        redrawEdits();
                        if (value == SingleMode.CIRCLE) radiusDialog();
                        if (value == SingleMode.POLYGON) toast("点击地图添加区域顶点");
                    }));
        }
        if (singleMode == SingleMode.POLYGON && !vertices.isEmpty()) rows.addView(
                item("管理顶点", "插入、查看或删除顶点", Icon.MORE, () -> { dismissCurrent(); vertexList(); }));
        showDialog(new AlertDialog.Builder(this).setTitle("单点模拟模式").setView(rows).setNegativeButton("返回", null).create(), null);
    }

    private void radiusDialog() {
        LinearLayout panel = dialogBody();
        EditText input = numberEditor("半径（米）", Integer.toString(radius), false);
        panel.addView(input, lp(MATCH_PARENT, 48));
        watch(input, () -> {
            try {
                int value = Integer.parseInt(input.getText().toString().trim());
                if (value >= 1 && value <= RandomArea.MAX_METERS && map != null) {
                    map.fence(new Scenario.Fence("radius", target.point(), value));
                }
            } catch (NumberFormatException ignored) { }
        });
        AlertDialog d = new AlertDialog.Builder(this).setTitle("随机半径（米）").setView(panel)
                .setNegativeButton("取消", (dialog, which) -> updateMapPoints()).setPositiveButton("保存", null).create();
        d.setOnCancelListener(dialog -> updateMapPoints());
        d.setOnShowListener(dialog -> d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                int value = Integer.parseInt(input.getText().toString().trim());
                if (value < 1 || value > RandomArea.MAX_METERS) throw new NumberFormatException();
                radius = value;
                d.dismiss();
                redrawEdits();
            } catch (NumberFormatException e) { input.setError("请输入 1–10000 米"); }
        }));
        showDialog(d, input);
    }

    private void vertexList() {
        if (simulationBusy()) { toast("请先停止当前模拟"); return; }
        LinearLayout rows = dialogBody();
        if (!vertices.isEmpty()) {
            rows.addView(item("全部删除", "清空当前区域的 " + vertices.size() + " 个顶点", Icon.DELETE, () -> {
                dismissCurrent();
                confirmDeleteVertices();
            }));
        }
        for (int i = 0; i < vertices.size(); i++) {
            int index = i;
            rows.addView(item("顶点 " + (i + 1), vertices.get(i).display(), Icon.PIN, () -> { dismissCurrent(); vertexActions(index); }));
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(rows);
        showDialog(new AlertDialog.Builder(this).setTitle("区域顶点").setView(scroll).setPositiveButton("返回地图", null).create(), null);
    }

    private void confirmDeleteVertices() {
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("删除全部顶点？")
                .setMessage("将清空正在编辑的区域，共 " + vertices.size() + " 个顶点。")
                .setNegativeButton("取消", (d, which) -> vertexList())
                .setPositiveButton("全部删除", (d, which) -> {
                    if (simulationBusy()) { toast("请先停止当前模拟"); return; }
                    vertices.clear();
                    insertAt = -1;
                    choosing = false;
                    candidate = null;
                    redrawEdits();
                }).create();
        dialog.setOnCancelListener(d -> vertexList());
        showDialog(dialog, null);
    }

    private void vertexActions(int index) {
        showDialog(new AlertDialog.Builder(this).setTitle("顶点 " + (index + 1))
                .setItems(new String[]{"查看位置", "在此后插入顶点", "删除此顶点"}, (d, option) -> {
                    if (option == 2) { vertices.remove(index); redrawEdits(); }
                    else {
                        map.center(vertices.get(index), map.zoom());
                        if (option == 1) startInsertion(index + 1);
                    }
                }).setNegativeButton("返回", null).create(), null);
    }

    private void startInsertion(int index) {
        if (tab != MAP) changeTab(MAP);
        insertAt = index;
        choosing = true;
        refreshMap();
    }

    private void pointsDialog() {
        if (simulationBusy()) { toast("请先停止当前模拟"); return; }
        LinearLayout rows = dialogBody();
        rows.addView(item("速度与运行方式", routeSpeedLabel() + " · " + styleLabel(), Icon.TARGET, () -> {
            dismissCurrent(); playbackDialog();
        }));
        if (track.size() > 1) rows.addView(item("反转路线", "反向排列点位和分段设置", Icon.ARROW, () -> {
            dismissCurrent();
            List<Geo.RoutePoint> reversed = PlaybackTimeline.reverse(track);
            track.clear(); track.addAll(reversed);
            markRouteEdited(); redrawEdits(); pointsDialog();
        }));
        if (!legacyStops.isEmpty()) rows.addView(item("追加旧版多点", legacyStops.size() + " 个点，含停留时间", Icon.PLUS, () -> {
            dismissCurrent();
            if (track.size() + legacyStops.size() <= MAX_MANUAL_POINTS) { appendLegacyStops(); redrawEdits(); }
            else toast("请先减少现有路线点");
            pointsDialog();
        }));
        if (track.isEmpty()) addNote(rows, "返回地图后点击加点。", SAGE);
        else rows.addView(item("撤销最后一点", "", Icon.BACK, () -> {
            dismissCurrent(); track.remove(track.size() - 1); markRouteEdited(); redrawEdits(); pointsDialog();
        }));
        for (int i = 0; i < Math.min(track.size(), MAX_MANUAL_POINTS); i++) {
            int index = i;
            Geo.RoutePoint point = track.get(i);
            rows.addView(item((i + 1) + " · " + (point.label().isEmpty() ? "路线点" : point.label()),
                    "停留 " + point.dwell() + " 秒" + (point.speed() == 0 ? "" : " · 分段 " + point.speed() + " 公里/小时"),
                    Icon.PIN, () -> { dismissCurrent(); pointActions(index); }));
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(rows);
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle("路线设置").setView(scroll)
                .setPositiveButton("返回地图", null).setNeutralButton("路线工具", (d,b) -> changeTab(ROUTE));
        if (!track.isEmpty()) builder.setNegativeButton("清空", (d,b) -> confirmClearPoints());
        showDialog(builder.create(), null);
    }

    private void pointActions(int index) {
        Geo.RoutePoint point = track.get(index);
        LinearLayout rows = dialogBody();
        rows.addView(item("停留时间与到达速度", "停留 " + point.dwell() + " 秒", Icon.TARGET, () -> {
            dismissCurrent(); editPoint(index);
        }));
        rows.addView(item("在地图查看", point.point().display(), Icon.PIN, () -> {
            dismissCurrent();
            if (tab != MAP) changeTab(MAP);
            map.center(point.point(), 17);
        }));
        rows.addView(item("在此后插入", "", Icon.PLUS, () -> { dismissCurrent(); startInsertion(index + 1); }));
        if (index > 0) rows.addView(item("上移一位", "", Icon.ARROW, () -> reorder(index, index - 1)));
        if (index + 1 < track.size()) rows.addView(item("下移一位", "", Icon.ARROW, () -> reorder(index, index + 1)));
        showDialog(new AlertDialog.Builder(this).setTitle("路线点 " + (index + 1)).setView(rows)
                .setNegativeButton("返回列表", (d,b) -> pointsDialog()).setNeutralButton("删除此点", (d,b) -> {
                    track.remove(index); markRouteEdited(); redrawEdits(); pointsDialog();
                }).create(), null);
    }

    private void editPoint(int index) {
        Geo.RoutePoint point = track.get(index);
        LinearLayout rows = dialogBody();
        EditText dwell = formNumber(rows, "停留秒数（0–3600）", Integer.toString(point.dwell()), false);
        EditText speed = formNumber(rows, "到达此点的速度（公里/小时，0 用全局）", Double.toString(point.speed()), true);
        speed.setEnabled(index > 0);
        AlertDialog d = new AlertDialog.Builder(this).setTitle("路线点 " + (index + 1)).setView(rows)
                .setNegativeButton("取消", null).setPositiveButton("保存", null).create();
        d.setOnShowListener(dialog -> d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                track.set(index, point.params(Integer.parseInt(dwell.getText().toString().trim()), Double.parseDouble(speed.getText().toString().trim())));
                markRouteEdited();
                d.dismiss();
                redrawEdits();
                pointsDialog();
            } catch (IllegalArgumentException e) { speed.setError("速度 0 或 0.1–300，停留 0–3600 秒"); }
        }));
        showDialog(d, null);
    }

    private void reorder(int index, int next) {
        dismissCurrent(); Collections.swap(track,index,next); markRouteEdited(); redrawEdits(); pointsDialog();
    }

    private void confirmClearPoints() {
        showDialog(new AlertDialog.Builder(this).setTitle("清空路线点位？").setNegativeButton("取消", null)
                .setPositiveButton("清空", (d,b) -> { track.clear(); markRouteEdited(); redrawEdits(); }).create(), null);
    }

    private void markRouteEdited() { scenario = null; importedTiming = false; routeTitle = "手动路线"; }

    private void appendLegacyStops() {
        for (SimulationStop stop : legacyStops) track.add(new Geo.RoutePoint(stop.place().point(), 0, false, stop.seconds(), 0, stop.place().name()));
        legacyStops.clear();
        markRouteEdited();
    }

    private EditText numberEditor(String hint, String value, boolean decimal) {
        EditText field = editor(hint, value);
        field.setInputType(InputType.TYPE_CLASS_NUMBER | (decimal ? InputType.TYPE_NUMBER_FLAG_DECIMAL : 0));
        return field;
    }

    private EditText formNumber(LinearLayout panel, String label, String value, boolean decimal) {
        addNote(panel, label, SAGE);
        EditText field = numberEditor(label, value, decimal);
        panel.addView(field, lp(MATCH_PARENT, 48));
        return field;
    }

    private void watch(EditText editor, Runnable action) {
        editor.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { action.run(); }
            @Override public void afterTextChanged(Editable s) {}
        });
    }

    private static boolean isMock(Location location) {
        return Build.VERSION.SDK_INT >= 31 ? location.isMock() : location.isFromMockProvider();
    }

    private void useCurrentLocation() {
        if (map == null) return;
        if (simulationBusy()) {
            if (lastRealLocation == null) { toast("停止模拟后可获取当前位置"); return; }
            showCurrentLocation(lastRealLocation);
            toast("已显示开始模拟前的位置");
            return;
        }
        if (!locationEnabled()) { toast("请先开启手机定位"); return; }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, CURRENT_LOCATION);
            return;
        }
        cancelCurrentLocation();
        locateListener = new LocationListener() {
            @Override public void onLocationChanged(Location location) {
                if (locateListener != this || isMock(location)) return;
                cancelCurrentLocation();
                if (!simulationBusy() && tab == MAP) showCurrentLocation(location);
            }
            @Override public void onProviderEnabled(String provider) {}
            @Override public void onProviderDisabled(String provider) {}
            @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
        };
        boolean requested = false;
        for (String provider : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
            try {
                if (!locations.isProviderEnabled(provider)) continue;
                Location cached = locations.getLastKnownLocation(provider);
                if (cached != null && !isMock(cached) && (lastRealLocation == null
                        || cached.getElapsedRealtimeNanos() > lastRealLocation.getElapsedRealtimeNanos())) lastRealLocation = cached;
                locations.requestLocationUpdates(provider, 0L, 0f, locateListener, Looper.getMainLooper());
                requested = true;
            } catch (RuntimeException ignored) { /* The other provider may be available. */ }
        }
        if (lastRealLocation != null && SystemClock.elapsedRealtimeNanos() - lastRealLocation.getElapsedRealtimeNanos()
                < TimeUnit.SECONDS.toNanos(30)) {
            cancelCurrentLocation();
            showCurrentLocation(lastRealLocation);
        } else if (requested) {
            toast("正在获取当前位置…");
            locateTimeout = () -> {
                cancelCurrentLocation();
                toast("暂时没有定位，请稍后重试");
            };
            main.postDelayed(locateTimeout, 12_000);
        } else {
            cancelCurrentLocation();
            toast("当前系统定位不可用");
        }
    }

    private void showCurrentLocation(Location location) {
        lastRealLocation = location;
        if (map != null) {
            Geo.Point point = new Geo.Point(location.getLatitude(), location.getLongitude());
            map.realPosition(point);
            map.center(point, 16);
        }
    }

    private void cancelCurrentLocation() {
        if (locateTimeout != null) main.removeCallbacks(locateTimeout);
        locateTimeout = null;
        if (locateListener == null) return;
        LocationListener request = locateListener;
        locateListener = null;
        try { locations.removeUpdates(request); }
        catch (RuntimeException ignored) { /* The provider may have become unavailable. */ }
    }

    private void openSearch() {
        if (searchPage != null) return;
        searchPage = new FrameLayout(this);
        searchPage.setBackgroundColor(PAPER);
        searchPage.setClickable(true);
        LinearLayout page = ui.vertical();
        page.setPadding(dp(15), dp(8), dp(15), 0);
        searchPage.addView(page, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        LinearLayout bar = ui.horizontal();
        bar.setBackground(ui.shape(WHITE, 18, LINE));
        bar.addView(ui.icon(Icon.BACK, "返回地图", INK, WHITE, 16, this::closeSearch), lp(48, 48));
        searchInput = new EditText(this);
        searchInput.setSingleLine(true);
        searchInput.setTextSize(16);
        searchInput.setTextColor(INK);
        searchInput.setHintTextColor(SAGE);
        searchInput.setHint("搜地点或输入纬度,经度");
        searchInput.setBackgroundColor(Color.TRANSPARENT);
        searchInput.setPadding(0, 0, 0, 0);
        searchInput.setSelectAllOnFocus(false);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        searchInput.setInputType(InputType.TYPE_CLASS_TEXT);
        searchInput.setText(query);
        searchInput.setSelection(searchInput.length());
        bar.addView(searchInput, new LinearLayout.LayoutParams(0, dp(53), 1));
        bar.addView(ui.icon(Icon.CLOSE, "清空搜索", INK, WHITE, 16, () -> searchInput.setText("")), lp(36, 48));
        bar.addView(ui.action("百度搜索", null, INK, MINT, 13, this::searchOnline), lp(76, 48));
        page.addView(bar, lp(MATCH_PARENT, 54));
        cityAction = single(ui.action("搜索城市 · " + searchCity, Icon.PIN, GREEN, LIGHT, 13, this::searchCityDialog));
        page.addView(cityAction, lp(MATCH_PARENT, 42));
        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        searchResults = ui.vertical();
        searchResults.setPadding(dp(3), dp(5), dp(3), dp(5));
        searchResults.setBackground(ui.shape(WHITE, 15, LINE));
        scroll.addView(searchResults, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        LinearLayout.LayoutParams resultsSlot = new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1);
        resultsSlot.topMargin = dp(5);
        page.addView(scroll, resultsSlot);
        root.addView(searchPage, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        root.getChildAt(0).setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        applyInsets();
        searchInput.setOnEditorActionListener((widget, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH
                    && (event == null || event.getKeyCode() != android.view.KeyEvent.KEYCODE_ENTER
                    || event.getAction() != android.view.KeyEvent.ACTION_DOWN)) return false;
            searchOnline();
            return true;
        });
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                query = s.toString();
                searchVersion++;
                cancelBaiduSearch();
                renderSearch(null, null);
                queueOnlineSearch();
            }
            @Override public void afterTextChanged(Editable text) {}
        });
        renderSearch(null, null);
        queueOnlineSearch();
        EditText editing = searchInput;
        editing.requestFocus();
        editing.postDelayed(() -> {
            if (searchInput == editing) getSystemService(InputMethodManager.class).showSoftInput(editing, InputMethodManager.SHOW_IMPLICIT);
        }, 100);
    }

    private void closeSearch() {
        if (searchPage == null) return;
        hideKeyboard();
        root.removeView(searchPage);
        root.getChildAt(0).setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        searchPage = null;
        searchResults = null;
        searchInput = null;
        cityAction = null;
        searchVersion++;
        cancelBaiduSearch();
    }

    private void hideKeyboard() {
        View focused = getCurrentFocus();
        if (focused != null) getSystemService(InputMethodManager.class).hideSoftInputFromWindow(focused.getWindowToken(), 0);
    }

    private boolean looksLikeCoordinate(String text) {
        return text.matches("^[+\\-0-9.\\s,，;；]+$") && text.matches(".*[,，;； ].*");
    }

    private Geo.Point parseCoordinates(String text) {
        try {
            return Geo.parse(text, false);
        } catch (IllegalArgumentException e) {
            Geo.Point swapped = Geo.parse(text, true);
            if (swapped != null) return swapped;
            throw e;
        }
    }

    private void renderSearch(List<Geo.Place> online, String feedback) {
        if (searchResults == null) return;
        searchResults.removeAllViews();
        String keyword = query.trim();
        Geo.Point input = null;
        if (looksLikeCoordinate(keyword)) {
            try { input = parseCoordinates(keyword); }
            catch (IllegalArgumentException exception) { feedback = exception.getMessage(); }
        }
        if (input != null) {
            Geo.Place point = new Geo.Place("经纬度坐标", input.display() + " · WGS 84", input, 16);
            searchResults.addView(item(point.name(), point.detail(), Icon.TARGET, () -> chooseResult(point)));
            return;
        }
        if (feedback != null) addNote(searchResults, feedback, SAGE);
        if (online != null) {
            for (Geo.Place point : online) {
                searchResults.addView(item(point.name(), point.detail(), Icon.PIN, () -> chooseResult(point)));
            }
        }
        int matchedFavorites = 0;
        if (!keyword.isEmpty()) for (SavedPlan plan : saved) {
            Geo.Place point = plan.searchPlace();
            if (PlaceSearch.matches(point.name(), point.detail(), keyword)) {
                searchResults.addView(item(plan.name(), "收藏方案 · " + plan.type(), Icon.STAR, () -> {
                    closeSearch(); loadPlan(plan, false);
                }));
                if (++matchedFavorites == 8) break;
            }
        }
        List<PlaceHistory.Entry> recent = history.matching(keyword, keyword.isEmpty() ? 4 : 8);
        if (!recent.isEmpty()) {
            addNote(searchResults, keyword.isEmpty() ? "最近点位" : "匹配的历史点位", SAGE);
            for (PlaceHistory.Entry entry : recent) {
                Geo.Place point = entry.place();
                searchResults.addView(item(point.name(), point.point().display(), Icon.PIN, () -> chooseResult(point)));
            }
        }

        searchResults.addView(item("输入经纬度", "支持粘贴和调整经纬顺序", Icon.KEYBOARD, () -> {
            closeSearch();
            coordinateDialog();
        }));
    }

    private void chooseResult(Geo.Place point) {
        closeSearch();
        selectPlace(point);
    }

    private void searchOnline() {
        searchOnline(true);
    }

    private void queueOnlineSearch() {
        String keyword = query.trim();
        if (keyword.isEmpty() || looksLikeCoordinate(keyword)
                || !BuildConfig.BAIDU_CONFIGURED || !prefs.getBoolean("baidu_map_consent", false)) return;
        main.postDelayed(autoSearch, 450);
    }

    private void searchOnline(boolean manual) {
        main.removeCallbacks(autoSearch);
        if (searchPage == null || isDestroyed()) return;
        String keyword = query.trim();
        if (keyword.isEmpty()) return;
        if (looksLikeCoordinate(keyword)) {
            try {
                Geo.Point point = parseCoordinates(keyword);
                if (point != null) chooseResult(new Geo.Place("经纬度坐标", "WGS 84", point, 16));
                else renderSearch(null, "请输入一组纬度和经度");
            } catch (IllegalArgumentException exception) {
                renderSearch(null, "坐标超出范围，请检查纬度、经度顺序");
            }
            return;
        }
        if (!BuildConfig.BAIDU_CONFIGURED) {
            renderSearch(null, "此构建尚未配置百度地图 AK");
            return;
        }
        if (!prefs.getBoolean("baidu_map_consent", false)) {
            requestBaiduConsent(this::searchOnline);
            return;
        }
        if (map == null) return;
        if (!map.ready()) map.start();
        if (!map.ready()) {
            renderSearch(null, "百度地图暂时无法启动，请稍后重试");
            return;
        }
        int version = ++searchVersion;
        cancelBaiduSearch();
        renderSearch(null, "正在搜索百度地图…");
        if (manual) hideKeyboard();
        baiduSearch = new BaiduPlaceSearch(keyword, searchCity, (places, feedback) ->
                finishSearch(version, places, feedback));
        baiduSearch.start();
    }

    private void finishSearch(int version, List<Geo.Place> places, String feedback) {
        if (searchPage == null || searchVersion != version || isDestroyed()) return;
        searchVersion++;
        cancelBaiduSearch();
        renderSearch(places.isEmpty() ? null : places, feedback);
    }

    private void cancelBaiduSearch() {
        main.removeCallbacks(autoSearch);
        if (baiduSearch != null) baiduSearch.close();
        baiduSearch = null;
    }

    private void searchCityDialog() {
        LinearLayout panel = dialogBody();
        EditText city = editor("例如 天津、北京、迁西", searchCity);
        city.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(30)});
        panel.addView(city, lp(MATCH_PARENT, 52));
        showDialog(new AlertDialog.Builder(this).setTitle("百度搜索城市").setView(panel)
                .setNegativeButton("取消", null).setPositiveButton("确定", (dialog, button) -> {
                    String value = city.getText().toString().trim();
                    if (value.isEmpty()) return;
                    searchCity = value;
                    prefs.edit().putString("baidu_search_city", searchCity).apply();
                    if (cityAction != null) cityAction.setText("搜索城市 · " + searchCity);
                    searchVersion++;
                    cancelBaiduSearch();
                    renderSearch(null, null);
                    queueOnlineSearch();
                }).create(), city);
    }

    private void coordinateDialog() {
        LinearLayout panel = dialogBody();
        addNote(panel, "粘贴一组坐标，选择原始坐标系。模拟使用 WGS 84。", SAGE);
        EditText editor = editor("例如 39.12300, 117.19940", target.point().precise());
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        panel.addView(editor, lp(MATCH_PARENT, 54));
        android.widget.RadioGroup systems = new android.widget.RadioGroup(this);
        systems.setOrientation(LinearLayout.HORIZONTAL);
        String[] names = {"WGS 84", "GCJ‑02", "BD‑09"};
        int[] ids = new int[names.length];
        for (int i = 0; i < names.length; i++) {
            android.widget.RadioButton button = new android.widget.RadioButton(this);
            ids[i] = View.generateViewId();
            button.setId(ids[i]);
            button.setText(names[i]);
            button.setTextSize(13);
            systems.addView(button, new LinearLayout.LayoutParams(0, dp(48), 1));
        }
        systems.check(ids[0]);
        panel.addView(systems);
        android.widget.CheckBox reverse = new android.widget.CheckBox(this);
        reverse.setText("按经度、纬度读取");
        reverse.setMinHeight(dp(48));
        panel.addView(reverse);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("输入经纬度").setView(panel)
                .setNegativeButton("取消", null).setPositiveButton("在地图查看", null).create();
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                try {
                    Geo.Point point = Geo.parse(editor.getText().toString(), reverse.isChecked());
                    if (point == null) throw new IllegalArgumentException("请输入两项，用逗号或空格分隔");
                    int selectedSystem = chosenIndex(ids, systems.getCheckedRadioButtonId());
                    point = CoordinateInput.toWgs84(point, CoordinateInput.System.values()[selectedSystem]);
                    String detail = selectedSystem == 0 ? "WGS 84" : names[selectedSystem] + " → WGS 84（近似）";
                    selectPlace(new Geo.Place("经纬度坐标", detail, point, 16));
                    dialog.dismiss();
                } catch (IllegalArgumentException ex) { editor.setError(ex.getMessage()); }
            });
        });
        showDialog(dialog, editor);
    }

    private void requestBaiduConsent(Runnable afterConsent) {
        showDialog(new AlertDialog.Builder(this).setTitle("启用百度地图")
                .setMessage("百度地图由百度地图开放平台提供。启用后，百度 SDK 会处理设备及网络信息以加载底图；你主动搜索时，搜索词和所选城市会发送给百度。")
                .setNegativeButton("暂不启用", null)
                .setNeutralButton("百度隐私政策", (d, w) -> openUri(
                        Uri.parse("https://lbsyun.baidu.com/docs/pcsa?title=compliance/openprivacy"), null))
                .setPositiveButton("同意并启用", (d, w) -> {
                    prefs.edit().putBoolean("baidu_map_consent", true).apply();
                    boolean searching = searchPage != null;
                    if (searching) closeSearch();
                    showPage();
                    if (searching) openSearch();
                    if (afterConsent != null) afterConsent.run();
                }).create(), null);
    }

    private void mapTypeDialog() {
        if (!BuildConfig.BAIDU_CONFIGURED) { toast("此构建尚未配置百度地图 AK"); return; }
        if (!prefs.getBoolean("baidu_map_consent", false)) { requestBaiduConsent(null); return; }
        showDialog(new AlertDialog.Builder(this).setTitle("百度地图图层")
                .setSingleChoiceItems(new String[]{"普通地图", "卫星地图"}, satellite ? 1 : 0, (d, index) -> {
                    d.dismiss();
                    boolean changed = satellite != (index == 1);
                    satellite = index == 1;
                    prefs.edit().putBoolean("baidu_satellite", satellite).apply();
                    if (changed && map != null) {
                        map.satellite(satellite);
                        mapLayer.setText(satellite ? "百度卫星图" : "百度地图");
                    }
                }).setNegativeButton("返回", null).create(), null);
    }

    private AlertDialog currentDialog;

    private void dismissCurrent() {
        if (currentDialog != null) currentDialog.dismiss();
    }

    private void showDialog(AlertDialog dialog, EditText editor) {
        currentDialog = dialog;
        dialog.setOnDismissListener(v -> {
            if (currentDialog == dialog) currentDialog = null;
        });
        dialog.show();
        if (editor != null) {
            editor.requestFocus();
            if (dialog.getWindow() != null) dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
            editor.setSelection(editor.length());
        }
    }

    private void externalMap() {
        Geo.Point point = choosing && map != null ? map.center() : target.point();
        Uri link = Uri.parse("baidumap://map/marker").buildUpon()
                .appendQueryParameter("location", point.lat() + "," + point.lon())
                .appendQueryParameter("title", target.name()).appendQueryParameter("content", "LocationLab 测试位置")
                .appendQueryParameter("coord_type", "wgs84").appendQueryParameter("src", "andr.locationlab.LocationLab").build();
        Uri fallback = Uri.parse("https://api.map.baidu.com/marker").buildUpon()
                .appendQueryParameter("location", point.lat() + "," + point.lon())
                .appendQueryParameter("title", target.name()).appendQueryParameter("content", "LocationLab 测试位置")
                .appendQueryParameter("coord_type", "wgs84").appendQueryParameter("output", "html")
                .appendQueryParameter("src", "webapp.locationlab.LocationLab").build();
        if (!openUri(link, "com.baidu.BaiduMap")) openUri(fallback, null);
    }

    private boolean openUri(Uri uri, String targetPackage) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            if (targetPackage != null) intent.setPackage(targetPackage);
            startActivity(intent);
            return true;
        } catch (RuntimeException e) {
            if (targetPackage == null) toast("手机上没有可打开此链接的应用");
            return false;
        }
    }

    private View routePage() {
        LinearLayout content = page("场景回放", "用可分享的场景文件复现定位问题");
        LinearLayout summary = ui.vertical();
        summary.setBackground(ui.shape(DARK, 23, 0));
        summary.setPadding(dp(16), dp(16), dp(16), dp(14));
        summary.addView(single(ui.text(routeTitle, 22, WHITE_GREEN, true)));
        space(summary, 6);
        routeProgress = ui.text("", 13, SOFT_GREEN, false);
        summary.addView(routeProgress);
        space(summary, 12);
        LinearLayout controls = ui.horizontal();
        routeRun = ui.action("开始回放", Icon.PLAY, INK, MINT, 13, () -> {
            if (SimulationService.read().running()) SimulationService.stop(this);
            else playRoute();
            refreshStatus();
        });
        controls.addView(routeRun, new LinearLayout.LayoutParams(0, dp(48), 1));
        routePause = ui.icon(Icon.PAUSE, "暂停路线", WHITE_GREEN, 0xff2b5044, 13, () -> {
            SimulationService.togglePause();
            refreshStatus();
        });
        LinearLayout.LayoutParams pause = lp(48, 48);
        pause.leftMargin = dp(8);
        controls.addView(routePause, pause);
        summary.addView(controls);
        content.addView(summary, lp(MATCH_PARENT, WRAP_CONTENT));
        space(content, 12);
        content.addView(item("手动直连加点", "地图选点按顺序直线连接", Icon.PLUS, () -> {
            if (simulationBusy()) { toast("请先停止模拟，再编辑路线"); return; }
            changeTab(MAP);
            changeMode(Mode.ROUTE);
        }));
        content.addView(item("导入场景或路线", "LocationLab JSON、GPX 与 KML LineString", Icon.FOLDER, this::importTrack));
        content.addView(item("场景示例库", "围栏折返、隧道断流和原地漂移", Icon.TARGET, this::sampleDialog));
        if (track.size() >= 2) {
            content.addView(item("导出场景 JSON", "保存当前路线与时间轴，供他人重播", Icon.ARROW, this::exportScenario));
        }
        content.addView(item("在地图查看路线", "显示完整轨迹", Icon.LAYERS, () -> {
            if (track.size() < 2) { toast("请先添加至少两个路线点"); return; }
            changeTab(MAP);
            changeMode(Mode.ROUTE);
            LabMap visible = map;
            visible.post(() -> { if (visible == map) visible.fitRoute(track); });
        }));
        content.addView(item("播放设置", routeSpeedLabel() + " · " + styleLabel(), Icon.TARGET, this::playbackDialog));
        if (!track.isEmpty()) {
            space(content, 14);
            addNote(content, "路线点 · 共 " + track.size() + " 个", SAGE);
            int preview = Math.min(12, track.size());
            for (int i = 0; i < preview; i++) {
                int index = i;
                Geo.Point point = track.get(i).point();
                content.addView(item("路线点 " + (i + 1), point.display(), Icon.PIN, () -> routePointDialog(index)));
            }
            if (track.size() > preview) addNote(content, "路线列表展示前 12 个点，完整轨迹可在地图查看。", SAGE);
            content.addView(ui.action("清空路线", Icon.CLOSE, GREEN, LIGHT, 13, () -> showDialog(
                    new AlertDialog.Builder(this).setTitle("清空当前路线？").setNegativeButton("取消", null)
                            .setPositiveButton("清空", (d, w) -> {
                                track.clear();
                                scenario = null;
                                routeTitle = "测试路线";
                                saveState();
                                showPage();
                            }).create(), null)), lp(MATCH_PARENT, 48));
        }
        return wrap(content);
    }

    private void routePointDialog(int index) {
        if (simulationBusy()) { toast("请先停止当前模拟"); return; }
        pointActions(index);
    }

    private void insertPoint(Geo.Point point) {
        if (track.size() >= MAX_MANUAL_POINTS) { toast("手动路线最多 200 个点"); return; }
        track.add(new Geo.RoutePoint(point, 0));
        markRouteEdited();
        updateMapPoints();
        saveState();
        toast("已加入路线");
    }

    private void playbackDialog() {
        if (simulationBusy()) { toast("请先停止当前模拟，再修改路线"); return; }
        LinearLayout rows = dialogBody();
        EditText speed = formNumber(rows, "移动速度（公里/小时）", speedText(), true);
        if (scenario != null || importedTiming) addNote(rows, "改动速度后，以当前点位重新计算路线时间。", SAGE);
        android.widget.RadioGroup styles = new android.widget.RadioGroup(this);
        styles.setOrientation(LinearLayout.HORIZONTAL);
        String[] labels = {"单次", "循环", "往返"};
        int[] ids = new int[labels.length];
        for (int i = 0; i < labels.length; i++) {
            android.widget.RadioButton button = new android.widget.RadioButton(this);
            ids[i] = View.generateViewId();
            button.setId(ids[i]);
            button.setText(labels[i]);
            styles.addView(button, new LinearLayout.LayoutParams(0, dp(48), 1));
        }
        styles.check(ids[runStyle]);
        rows.addView(styles);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("路线运行设置").setView(rows)
                .setNegativeButton("取消", null).setPositiveButton("保存", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                double value = Double.parseDouble(speed.getText().toString().trim());
                if (!Double.isFinite(value) || value < .1 || value > 300) throw new NumberFormatException();
                if (value != routeSpeed) markRouteEdited();
                routeSpeed = value;
                runStyle = chosenIndex(ids, styles.getCheckedRadioButtonId());
                dialog.dismiss();
                redrawEdits();
                if (tab == ROUTE) showPage();
            } catch (NumberFormatException e) { speed.setError("请输入 0.1–300 公里/小时"); }
        }));
        showDialog(dialog, null);
    }

    private void liveSpeedDialog() {
        if (!SimulationService.read().running() || !SimulationService.read().route()) return;
        LinearLayout panel = dialogBody();
        EditText factor = formNumber(panel, "速度倍率（0.1–20）", Double.toString(SimulationService.liveMultiplier()), true);
        addNote(panel, "倍率只作用于移动，点位的停留秒数保持原设定。", SAGE);
        AlertDialog d = new AlertDialog.Builder(this).setTitle("实时路线速度").setView(panel)
                .setNegativeButton("取消", null).setPositiveButton("应用", null).create();
        d.setOnShowListener(dialog -> d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                double multiplier = Double.parseDouble(factor.getText().toString().trim());
                if (!Double.isFinite(multiplier) || multiplier < .1 || multiplier > 20) throw new NumberFormatException();
                SimulationService.changeSpeed(multiplier);
                d.dismiss();
                refreshStatus();
            } catch (NumberFormatException e) { factor.setError("请输入 0.1–20"); }
        }));
        showDialog(d, null);
    }

    private static int chosenIndex(int[] ids, int selected) {
        for (int i = 0; i < ids.length; i++) if (ids[i] == selected) return i;
        return 0;
    }

    private void runOptionsDialog() {
        if (simulationBusy()) { toast("请先停止模拟，再调整下次任务的参数"); return; }
        LinearLayout panel = dialogBody();
        EditText accuracy = formNumber(panel, "定位精度（米）", Float.toString(runOptions.accuracy()), true);
        EditText altitude = formNumber(panel, "海拔（米）", Double.toString(runOptions.altitude()), true);
        altitude.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        EditText interval = formNumber(panel, "刷新间隔（250–5000 毫秒）", Integer.toString(runOptions.interval()), false);
        EditText duration = formNumber(panel, "持续秒数（0 不限时）", Integer.toString(runOptions.duration()), false);
        android.widget.CheckBox keep = new android.widget.CheckBox(this);
        keep.setText("任务结束时保持最终位置");
        keep.setChecked(runOptions.keepLast());
        panel.addView(keep, lp(MATCH_PARENT, 48));
        EditText seed = null;
        if (mode == Mode.SINGLE && singleMode != SingleMode.FIXED) {
            seed = formNumber(panel, "随机种子（选填，留空每次独立抽样）", runOptions.seed(), false);
            seed.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
        }
        EditText seedEditor = seed;
        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        AlertDialog d = new AlertDialog.Builder(this).setTitle("模拟参数").setView(scroll)
                .setNegativeButton("取消", null).setNeutralButton("恢复默认", (dialog, option) -> {
                    runOptions = RunOptions.DEFAULT; saveState(); runOptionsDialog();
                }).setPositiveButton("保存", null).create();
        d.setOnShowListener(dialog -> d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                runOptions = new RunOptions(Float.parseFloat(accuracy.getText().toString().trim()),
                        Double.parseDouble(altitude.getText().toString().trim()), Integer.parseInt(interval.getText().toString().trim()),
                        Integer.parseInt(duration.getText().toString().trim()), keep.isChecked(),
                        seedEditor == null ? runOptions.seed() : seedEditor.getText().toString().trim());
                saveState();
                d.dismiss();
            } catch (IllegalArgumentException e) {
                toast("请检查精度 1–1000 米、海拔 −500–100000 米、刷新间隔和时长");
            }
        }));
        showDialog(d, null);
    }

    private void statusMenu() {
        if (!SimulationService.read().running()) {
            showDialog(new AlertDialog.Builder(this).setTitle("定位模拟")
                    .setItems(new String[]{"模拟参数", "高级测试", "系统回调记录"}, (d, i) -> {
                        if (i == 0) runOptionsDialog();
                        else if (i == 1) advancedTests();
                        else changeTab(PROBE);
                    }).setNegativeButton("返回", null).create(), null);
            return;
        }
        showDialog(new AlertDialog.Builder(this).setTitle("当前模拟")
                .setItems(new String[]{SimulationService.outputPaused() ? "恢复定位输出" : "暂停定位输出",
                        "系统回调记录"}, (d, i) -> {
                    if (i == 0) { SimulationService.toggleOutput(); refreshStatus(); }
                    else changeTab(PROBE);
                }).setNegativeButton("返回", null).create(), null);
    }

    private void advancedTests() {
        if (simulationBusy()) return;
        showDialog(new AlertDialog.Builder(this).setTitle("高级测试")
                .setItems(new String[]{"低精度单点（300 米）", "异常坐标跳变", "刷新间隔与输出参数"}, (d, i) -> {
                    RunOptions previous = runOptions;
                    if (i == 0) {
                        RunOptions low = new RunOptions(300, previous.altitude(), previous.interval(), previous.duration(),
                                previous.keepLast(), "");
                        startSimulation(Collections.singletonList(new Geo.RoutePoint(target.point(), 0)), null, low, "低精度测试");
                    } else if (i == 1) jumpDialog();
                    else runOptionsDialog();
                }).setNegativeButton("返回", null).create(), null);
    }

    private void jumpDialog() {
        LinearLayout panel = dialogBody();
        EditText distance = formNumber(panel, "向东跳变距离（1–10000 米）", "500", false);
        AlertDialog d = new AlertDialog.Builder(this).setTitle("独立跳变测试").setView(panel)
                .setMessage("在当前选中点停两秒，跳到指定距离后结束。")
                .setNegativeButton("取消", null).setPositiveButton("启动测试", null).create();
        d.setOnShowListener(dialog -> d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                int meters = Integer.parseInt(distance.getText().toString().trim());
                if (meters < 1 || meters > 10000) throw new NumberFormatException();
                Scenario test = Scenario.jumpTest(target.point(), Geo.shift(target.point(), meters, 0), runOptions.accuracy(), runOptions.interval());
                d.dismiss();
                startSimulation(test.route(), test, new RunOptions(runOptions.accuracy(), runOptions.altitude(), runOptions.interval(), 0, false, ""),
                        "异常跳变测试");
            } catch (NumberFormatException e) { distance.setError("请输入 1–10000 米"); }
        }));
        showDialog(d, null);
    }

    private void importTrack() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try { startActivityForResult(intent, IMPORT); }
        catch (RuntimeException e) { toast("当前系统没有可用的文件选择器"); }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == EXPORT && result != RESULT_OK) { exportText = null; return; }
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (request == EXPORT) {
            String payload = exportText;
            exportText = null;
            if (payload != null) IO.execute(() -> {
                try (java.io.OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                    if (out == null) throw new java.io.IOException();
                    out.write(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    main.post(() -> toast("文件已保存"));
                } catch (Exception error) { main.post(() -> toast("保存失败，请重试")); }
            });
            return;
        }
        if (request != IMPORT) return;
        IO.execute(() -> {
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                byte[] bytes = readInput(input);
                String raw = new String(bytes, java.nio.charset.StandardCharsets.UTF_8).trim();
                if (raw.startsWith("\uFEFF")) raw = raw.substring(1).trim();
                Scenario loaded = raw.startsWith("{") ? Scenario.read(raw) : null;
                List<Geo.RoutePoint> points = loaded == null
                        ? Tracks.read(new java.io.ByteArrayInputStream(bytes)) : loaded.route();
                main.post(() -> {
                    if (!isDestroyed()) applyScenario(loaded, points);
                });
            } catch (Exception error) {
                main.post(() -> toast(error instanceof IllegalArgumentException ? error.getMessage() : "无法读取此场景或路线"));
            }
        });
    }

    private byte[] readInput(InputStream input) throws java.io.IOException {
        if (input == null) throw new java.io.IOException();
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int count; (count = input.read(buffer)) != -1;) {
            if (bytes.size() + count > 3 * 1024 * 1024) throw new IllegalArgumentException("文件需小于 3 MB");
            bytes.write(buffer, 0, count);
        }
        return bytes.toByteArray();
    }

    private void applyScenario(Scenario loaded, List<Geo.RoutePoint> points) {
        if (SimulationService.read().running()) { toast("请先停止当前模拟"); return; }
        track.clear();
        track.addAll(points);
        scenario = loaded;
        importedTiming = loaded == null && points.stream().anyMatch(point -> point.timeMillis() > 0);
        routeTitle = loaded == null ? "已导入路线" : loaded.name;
        saveState();
        if (tab == ROUTE || tab == MAP) showPage();
        toast("已载入 " + points.size() + " 个路线事件");
    }

    private void sampleDialog() {
        String[] names = {"天津 · 围栏折返", "隧道失锁与重定位", "原地漂移与末段跳点"};
        String[] files = {"geofence-reentry.json", "tunnel-recovery.json", "urban-drift.json"};
        showDialog(new AlertDialog.Builder(this).setTitle("场景示例库")
                .setItems(names, (dialog, index) -> loadSample(files[index]))
                .setNegativeButton("取消", null).create(), null);
    }

    private void loadSample(String asset) {
        try (InputStream input = getAssets().open(asset)) {
            Scenario example = Scenario.read(new String(readInput(input), java.nio.charset.StandardCharsets.UTF_8));
            applyScenario(example, example.route());
        } catch (Exception error) { toast("无法读取内置示例"); }
    }

    private void exportScenario() {
        try {
            Scenario current = routePlan();
            exportJson("locationlab-scenario.json", current.json());
        } catch (IllegalArgumentException error) { toast(error.getMessage()); }
        catch (org.json.JSONException error) { toast("无法导出场景"); }
    }

    private void exportJson(String filename, JSONObject payload) throws org.json.JSONException {
        exportDocument(filename, "application/json", payload.toString(2) + "\n");
    }

    private void exportDocument(String filename, String mime, String payload) {
        exportText = payload;
        try {
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(mime).putExtra(Intent.EXTRA_TITLE, filename);
            startActivityForResult(intent, EXPORT);
        } catch (RuntimeException error) { exportText = null; toast("系统无法保存此文件"); }
    }

    private View savedPage() {
        LinearLayout content = page("点位库", "回看已选位置，或收藏常用点位");
        LinearLayout filters = ui.horizontal();
        filters.addView(ui.action("历史点位", null, INK, favorites ? LIGHT : MINT, 13, () -> {
            favorites = false;
            showPage();
        }), new LinearLayout.LayoutParams(0, dp(48), 1));
        LinearLayout.LayoutParams paired = new LinearLayout.LayoutParams(0, dp(48), 1);
        paired.leftMargin = dp(8);
        filters.addView(ui.action("收藏点位", null, INK, favorites ? MINT : LIGHT, 13, () -> {
            favorites = true;
            showPage();
        }), paired);
        content.addView(filters);
        space(content, 12);
        if (!favorites) {
            renderHistory(content);
            return wrap(content);
        }
        content.addView(ui.action("收藏当前方案", Icon.STAR, INK, MINT, 14, this::saveTarget), lp(MATCH_PARENT, 48));
        space(content, 7);
        if (saved.isEmpty()) {
            emptyCard(content, "还没有收藏", "地图里选择位置或配置路线后即可收藏。", Icon.STAR);
            return wrap(content);
        }
        EditText filter = editor("搜索收藏名称", "");
        content.addView(filter, lp(MATCH_PARENT, 48));
        LinearLayout rows = ui.vertical();
        content.addView(rows);
        renderFavorites(rows, "");
        watch(filter, () -> renderFavorites(rows, filter.getText().toString().trim()));
        content.setFocusableInTouchMode(true);
        content.requestFocus();
        return wrap(content);
    }

    private void renderFavorites(LinearLayout rows, String query) {
        rows.removeAllViews();
        for (SavedPlan plan : saved) {
            if (!query.isEmpty() && !PlaceSearch.matches(plan.name(), plan.type(), query)) continue;
            String detail = plan.type() + " · " + switch (plan.mode()) {
                case ROUTE -> plan.track().size() + " 个点";
                case SINGLE -> plan.single() == SingleMode.CIRCLE ? "半径 " + plan.radius() + " 米"
                        : plan.single() == SingleMode.POLYGON ? plan.vertices().size() + " 个顶点" : plan.center().point().display();
            };
            Icon icon = plan.mode() == Mode.ROUTE ? Icon.ARROW : plan.single() == SingleMode.FIXED
                    ? Icon.PIN : plan.single() == SingleMode.CIRCLE ? Icon.TARGET : Icon.LAYERS;
            LinearLayout row = ui.horizontal();
            row.addView(item(plan.name(), detail, icon, () -> loadPlan(plan, false)), new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
            row.addView(ui.icon(Icon.MORE, "收藏方案选项", GREEN, PAPER, 13, () -> favoriteActions(plan)), lp(48,48));
            rows.addView(row);
        }
        if (rows.getChildCount() == 0) addNote(rows, "没有匹配的收藏", SAGE);
    }

    private void favoriteActions(SavedPlan plan) {
        showDialog(new AlertDialog.Builder(this).setTitle(plan.name()).setItems(new String[]{"编辑方案", "重命名", "删除"}, (d,i) -> {
            if (i == 0) loadPlan(plan, true);
            else if (i == 1) writeFavorite(plan, plan, "重命名收藏");
            else showDialog(new AlertDialog.Builder(this).setTitle("删除这个收藏？")
                    .setNegativeButton("取消", null).setPositiveButton("删除", (dialog, button) -> {
                        saved.remove(plan);
                        if (editingPlan == plan) editingPlan = null;
                        saveState(); showPage();
                    }).create(), null);
        }).setNegativeButton("返回", null).create(), null);
    }

    private void loadPlan(SavedPlan plan, boolean edit) {
        if (simulationBusy()) { toast("请先停止当前模拟，再加载收藏"); return; }
        hideKeyboard();
        if (searchPage != null) closeSearch();
        mode = plan.mode();
        if (mode == Mode.ROUTE) {
            track.clear(); track.addAll(plan.track());
            routeSpeed = plan.speed();
            runStyle = plan.style();
            rate = plan.rate();
            scenario = plan.scenario();
            importedTiming = plan.imported();
            routeTitle = plan.name();
        } else {
            singleMode = plan.single();
            target = plan.center();
            radius = plan.radius();
            vertices.clear(); vertices.addAll(plan.vertices());
        }
        runOptions = plan.options();
        editingPlan = edit ? plan : null;
        choosing = false; candidate = null; insertAt = -1;
        Geo.Place anchor = plan.searchPlace();
        camera = anchor.point(); cameraZoom = anchor.zoom();
        tab = MAP;
        saveState(); showPage();
        if (edit) toast("编辑完成后，从底部菜单保存修改");
    }

    private void renderHistory(LinearLayout content) {
        if (history.entries().stream().noneMatch(entry -> entry.simulatedAt() > 0)) {
            emptyCard(content, "还没有模拟记录", "启动一次模拟后会记录实际使用的位置。", Icon.PIN);
            return;
        }
        EditText filter = editor("筛选名称或经纬度", "");
        filter.setImeOptions(EditorInfo.IME_ACTION_DONE);
        content.addView(filter, lp(MATCH_PARENT, 48));
        LinearLayout rows = ui.vertical();
        content.addView(rows);
        showHistoryRows(rows, "");
        filter.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                showHistoryRows(rows, value.toString());
            }
            @Override public void afterTextChanged(Editable value) {}
        });
        content.setFocusableInTouchMode(true);
        content.requestFocus();
        content.addView(ui.action("清空点位历史", null, GREEN, LIGHT, 14, () -> showDialog(
                new AlertDialog.Builder(this).setTitle("清空点位历史？").setMessage("收藏的点位会保留。")
                        .setNegativeButton("取消", null).setPositiveButton("清空", (dialog, button) -> {
                            history.clear();
                            saveState();
                            showPage();
                        }).create(), null)), lp(MATCH_PARENT, 48));
    }

    private void showHistoryRows(LinearLayout rows, String filter) {
        rows.removeAllViews();
        List<PlaceHistory.Entry> found = history.matching(filter, PlaceHistory.LIMIT);
        for (PlaceHistory.Entry entry : found) {
            if (entry.simulatedAt() <= 0) continue;
            Geo.Place place = entry.place();
            String time = android.text.format.DateUtils.formatDateTime(this, entry.lastUsed(),
                    android.text.format.DateUtils.FORMAT_SHOW_DATE | android.text.format.DateUtils.FORMAT_SHOW_TIME);
            String state = place.detail().startsWith("模拟｜") ? place.detail().substring(3) : "曾模拟";
            LinearLayout row = ui.horizontal();
            row.addView(item(place.name(), place.point().display() + " · " + state + " · " + time, Icon.PIN,
                    () -> historyActions(entry)), new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
            row.addView(ui.icon(Icon.MORE, "历史点位操作", GREEN, PAPER, 12, () -> historyActions(entry)), lp(48, 48));
            rows.addView(row);
        }
        if (rows.getChildCount() == 0) addNote(rows, "没有匹配的模拟记录", SAGE);
    }

    private void historyActions(PlaceHistory.Entry entry) {
        Geo.Place place = entry.place();
        String[] actions = {"复制实际坐标", "删除记录"};
        showDialog(new AlertDialog.Builder(this).setTitle(place.name()).setItems(actions, (dialog, index) -> {
            if (index == 0) {
                getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("WGS 84", place.point().precise()));
                toast("坐标已复制");
            } else {
                history.remove(entry);
                saveState();
                showPage();
            }
        }).setNegativeButton("取消", null).create(), null);
    }

    private void saveTarget() {
        if (mode == Mode.ROUTE && track.size() < 2) { toast("请先添加至少两个路线点"); return; }
        if (mode == Mode.SINGLE && singleMode == SingleMode.POLYGON) {
            try { new RandomArea.Polygon(vertices); }
            catch (IllegalArgumentException e) { toast(e.getMessage()); return; }
        }
        String name = editingPlan == null ? mode == Mode.ROUTE ? routeTitle
                : singleMode == SingleMode.POLYGON ? "随机区域" : target.name() : editingPlan.name();
        SavedPlan plan = new SavedPlan(name, mode, singleMode, target, radius,
                mode == Mode.SINGLE && singleMode == SingleMode.POLYGON ? new ArrayList<>(vertices) : Collections.emptyList(),
                mode == Mode.ROUTE ? new ArrayList<>(track) : Collections.emptyList(), routeSpeed, runStyle,
                runOptions, rate, mode == Mode.ROUTE && importedTiming, mode == Mode.ROUTE ? scenario : null);
        writeFavorite(plan, editingPlan, editingPlan == null ? "收藏方案" : "保存对收藏的修改");
    }

    private void writeFavorite(SavedPlan plan, SavedPlan previous, String title) {
        if (previous == null && saved.size() >= 150) { toast("收藏已达 150 个"); return; }
        LinearLayout panel = dialogBody();
        EditText name = editor("方案名称", plan.name());
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(60)});
        panel.addView(name, lp(MATCH_PARENT, 52));
        showDialog(new AlertDialog.Builder(this).setTitle(title).setView(panel)
                .setNegativeButton("取消", null).setPositiveButton("保存", (d,b) -> {
                    String label = name.getText().toString().trim();
                    SavedPlan next = plan.renamed(label.isEmpty() ? plan.name() : label);
                    int index = saved.indexOf(previous);
                    if (index >= 0) saved.set(index, next);
                    else saved.add(0, next);
                    if (editingPlan == previous) editingPlan = null;
                    saveState();
                    if (tab == SAVED) showPage();
                    else refreshStatus();
                    toast("方案已保存");
                }).create(), name);
    }

    private void targetMenu() {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        SimulationService.Status state = SimulationService.read();
        if (state.running() && !SimulationService.outputPaused() && !"保持最终位置".equals(state.message())) {
            labels.add(state.paused() ? "继续模拟" : "暂停模拟");
            actions.add(() -> { SimulationService.togglePause(); refreshStatus(); });
        }
        labels.add(editingPlan == null ? "收藏当前方案" : "保存修改到收藏"); actions.add(this::saveTarget);
        labels.add("模拟参数"); actions.add(this::runOptionsDialog);
        labels.add("高级测试"); actions.add(this::advancedTests);
        if (mode == Mode.SINGLE && singleMode != SingleMode.POLYGON) {
            labels.add("复制选中坐标"); actions.add(() -> {
                getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("WGS 84", target.point().precise()));
                toast("坐标已复制");
            });
            labels.add("在百度地图查看"); actions.add(this::externalMap);
        }
        if (!simulationBusy() && mode == Mode.SINGLE && singleMode == SingleMode.POLYGON && !vertices.isEmpty()) {
            labels.add("管理顶点"); actions.add(this::vertexList);
        }
        showDialog(new AlertDialog.Builder(this).setTitle("地图操作")
                .setItems(labels.toArray(new String[0]), (d,index) -> actions.get(index).run())
                .setNegativeButton("返回", null).create(), null);
    }

    private View probePage() {
        LinearLayout content = page("定位诊断", "查看 LocationLab 发送的数据与系统 GPS 回调");
        probeSetup = metricCard(content, "设备设置", Icon.TARGET);
        space(content, 10);
        probeSender = metricCard(content, "发送记录", Icon.ARROW);
        space(content, 10);
        probeReceiver = metricCard(content, "本应用的 GPS 回调", Icon.PULSE);
        space(content, 10);
        probeEvidence = metricCard(content, "系统接收核对", Icon.PULSE);
        space(content, 11);
        content.addView(item("查看回调时间线", "最近的发送、接收和围栏事件", Icon.PULSE, this::timelineDialog));
        content.addView(item("导出诊断报告", "保存接收状态、围栏断言与时间线", Icon.FOLDER, this::reportDialog));
        content.addView(item("打开开发者选项", "将 LocationLab 设为模拟位置信息应用", Icon.TARGET, this::developerSettings));
        content.addView(item("授权接收 GPS", "需要 Android 的精确位置权限", Icon.PIN, this::ensureLocation));
        content.addView(item("模拟参数", "调整精度、海拔和刷新间隔", Icon.MORE, this::runOptionsDialog));
        return wrap(content);
    }

    private void timelineDialog() {
        RunReport report = SimulationService.report();
        if (report == null) { toast("请先运行一次模拟"); return; }
        LinearLayout panel = dialogBody();
        for (String event : report.recentEvents()) addNote(panel, event, INK);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        showDialog(new AlertDialog.Builder(this).setTitle("回调时间线").setView(scroll)
                .setNegativeButton("关闭", null).create(), null);
    }

    private void reportDialog() {
        RunReport report = SimulationService.report();
        if (report == null) { toast("请先运行一次模拟"); return; }
        LinearLayout panel = dialogBody();
        android.widget.CheckBox redact = new android.widget.CheckBox(this);
        redact.setText("隐藏坐标与场景名称");
        redact.setChecked(true);
        redact.setMinHeight(dp(48));
        panel.addView(redact);
        showDialog(new AlertDialog.Builder(this).setTitle("导出诊断报告").setView(panel)
                .setNegativeButton("取消", null)
                .setNeutralButton("CSV 时间线", (d, w) -> exportDocument("locationlab-timeline.csv", "text/csv", report.csv(redact.isChecked())))
                .setPositiveButton("JSON 全报告", (d, w) -> {
                    try { exportJson("locationlab-report.json", report.json(redact.isChecked())); }
                    catch (org.json.JSONException error) { toast("无法导出诊断"); }
                }).create(), null);
    }

    private TextView metricCard(LinearLayout content, String name, Icon mark) {
        LinearLayout panel = ui.vertical();
        panel.setPadding(dp(15), dp(14), dp(15), dp(15));
        panel.setBackground(ui.shape(WHITE, 18, LINE));
        TextView heading = ui.text(name, 15, INK, true);
        heading.setCompoundDrawables(ui.drawable(mark, GREEN, 18), null, null, null);
        heading.setCompoundDrawablePadding(dp(9));
        panel.addView(heading);
        space(panel, 10);
        TextView detail = ui.text("", 13, SAGE, false);
        panel.addView(detail);
        content.addView(panel, lp(MATCH_PARENT, WRAP_CONTENT));
        return detail;
    }

    private LinearLayout page(String name, String label) {
        LinearLayout content = ui.vertical();
        content.setPadding(dp(17), dp(14), dp(17), dp(16));
        TextView title = ui.text(name, 29, INK, true);
        title.setLetterSpacing(-.045f);
        content.addView(title);
        space(content, 6);
        content.addView(ui.text(label, 13, SAGE, false));
        space(content, 18);
        return content;
    }

    private ScrollView wrap(LinearLayout content) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(content, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        return scroll;
    }

    private View item(String title, String detail, Icon icon, Runnable action) {
        LinearLayout row = ui.horizontal();
        row.setMinimumHeight(dp(58));
        row.setPadding(dp(9), dp(8), dp(9), dp(8));
        row.setBackground(ui.ripple(PAPER, 13, 0));
        row.setOnClickListener(v -> action.run());
        TextView glyph = ui.text("", 13, GREEN, true);
        glyph.setGravity(Gravity.CENTER);
        glyph.setPadding(dp(10), 0, 0, 0);
        glyph.setBackground(ui.shape(LIGHT, 13, 0));
        glyph.setCompoundDrawables(ui.drawable(icon, GREEN, 18), null, null, null);
        row.addView(glyph, lp(38, 38));
        LinearLayout labels = ui.vertical();
        labels.setPadding(dp(11), 0, dp(4), 0);
        labels.addView(single(ui.text(title, 15, INK, true)));
        space(labels, 4);
        labels.addView(single(ui.text(detail, 12, SAGE, false)));
        row.addView(labels, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        TextView arrow = ui.text("", 12, GREEN, false);
        arrow.setCompoundDrawables(ui.drawable(Icon.ARROW, SAGE, 15), null, null, null);
        row.addView(arrow, lp(18, 20));
        return row;
    }

    private void emptyCard(LinearLayout content, String title, String text, Icon icon) {
        LinearLayout card = ui.vertical();
        card.setPadding(dp(16), dp(20), dp(16), dp(20));
        card.setBackground(ui.shape(WHITE, 18, LINE));
        TextView label = ui.text(title, 18, INK, true);
        label.setCompoundDrawables(ui.drawable(icon, GREEN, 20), null, null, null);
        label.setCompoundDrawablePadding(dp(8));
        card.addView(label);
        space(card, 7);
        card.addView(ui.text(text, 13, SAGE, false));
        content.addView(card);
    }

    private void addNote(LinearLayout content, String text, int color) {
        TextView note = ui.text(text, 12, color, false);
        note.setPadding(dp(5), dp(7), dp(5), dp(7));
        content.addView(note, lp(MATCH_PARENT, WRAP_CONTENT));
    }

    private LinearLayout dialogBody() {
        LinearLayout panel = ui.vertical();
        panel.setPadding(dp(18), dp(10), dp(18), dp(4));
        return panel;
    }

    private EditText editor(String placeholder, String value) {
        EditText edit = new EditText(this);
        edit.setSingleLine(true);
        edit.setTextColor(INK);
        edit.setHint(placeholder);
        edit.setText(value);
        edit.setTextSize(15);
        return edit;
    }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }

    private boolean notificationAsked;
    private long startRequestedAt;
    private boolean previousRunning;
    private boolean mockAllowed() {
        AppOpsManager ops = getSystemService(AppOpsManager.class);
        try {
            int state = Build.VERSION.SDK_INT >= 29
                    ? ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_MOCK_LOCATION, android.os.Process.myUid(), getPackageName())
                    : ops.checkOpNoThrow(AppOpsManager.OPSTR_MOCK_LOCATION, android.os.Process.myUid(), getPackageName());
            return state == AppOpsManager.MODE_ALLOWED;
        } catch (RuntimeException exception) {
            // Let the system test-provider operation report the actual failure.
            return true;
        }
    }

    private boolean locationEnabled() {
        if (Build.VERSION.SDK_INT >= 28) return locations.isLocationEnabled();
        return locations.isProviderEnabled(LocationManager.GPS_PROVIDER)
                || locations.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
    }

    private void showMockSetup() {
        CharSequence appName = getApplicationInfo().loadLabel(getPackageManager());
        showDialog(new AlertDialog.Builder(this).setTitle("选择模拟位置应用")
                .setMessage("在系统「开发者选项 → 选择模拟位置信息应用」选择「" + appName + "」，再返回启动。")
                .setNegativeButton("取消", null)
                .setPositiveButton("开发者选项", (d, w) -> developerSettings()).create(), null);
    }

    private void startSimulation(List<Geo.RoutePoint> points, Scenario plan) {
        String label = plan != null ? "路线模拟" : singleModeLabel();
        startSimulation(points, plan, runOptions, label);
    }

    private void startSimulation(List<Geo.RoutePoint> points, Scenario plan, RunOptions options, String label) {
        if (simulationBusy()) return;
        if (!mockAllowed()) { showMockSetup(); return; }
        if (!locationEnabled()) {
            showDialog(new AlertDialog.Builder(this).setTitle("打开系统定位")
                    .setMessage("开启设备定位后，测试应用才能接收系统 GPS 回调。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("位置设置", (d, w) -> {
                        try { startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)); }
                        catch (RuntimeException e) { toast("请从手机设置打开定位"); }
                    }).create(), null);
            return;
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                && !prefs.getBoolean("monitor_permission_prompt", false)) {
            prefs.edit().putBoolean("monitor_permission_prompt", true).apply();
            pendingPermission = new ArrayList<>(points);
            pendingScenario = plan;
            pendingOptions = options;
            pendingLabel = label;
            ensureLocation();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && !notificationAsked
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !prefs.getBoolean("notification_prompt", false)) {
            notificationAsked = true;
            prefs.edit().putBoolean("notification_prompt", true).apply();
            pendingPermission = new ArrayList<>(points);
            pendingScenario = plan;
            pendingOptions = options;
            pendingLabel = label;
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATIONS);
            return;
        }
        Geo.Point first = points.get(0).point();
        Geo.Place historyEntry = new Geo.Place(plan == null ? target.name() : routeTitle,
                "模拟｜" + label + (plan == null ? "" : " · " + points.size() + " 个点"), first, target.zoom());
        startRequestedAt = SystemClock.uptimeMillis();
        lastMessage = null;
        cancelCurrentLocation();
        boolean timed = plan != null && (scenario == plan || importedTiming && runStyle != 2);
        boolean routeLoop = plan != null && runStyle == 1 && !"jump-test".equals(plan.id);
        SimulationService.start(this, points, plan, timed ? rate : 1, options, routeLoop, historyEntry);
        refreshStatus();
    }

    private List<Geo.RoutePoint> pendingPermission;
    private RunOptions pendingOptions;
    private String pendingLabel;

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == CURRENT_LOCATION) {
            if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) useCurrentLocation();
            else toast("请允许位置权限后重试");
            return;
        }
        if (code == LOCATION) { attachReceiver(); SimulationService.retryMonitor(); refreshStatus(); }
        if ((code == NOTIFICATIONS || code == LOCATION) && pendingPermission != null) {
            List<Geo.RoutePoint> points = pendingPermission;
            pendingPermission = null;
            Scenario selected = pendingScenario;
            pendingScenario = null;
            startSimulation(points, selected, pendingOptions, pendingLabel);
        }
    }

    private void ensureLocation() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, LOCATION);
        } else { attachReceiver(); refreshStatus(); }
    }

    private void attachReceiver() {
        if (listening || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return;
        try {
            locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0L, 0f, receiver, Looper.getMainLooper());
            listening = true;
        } catch (RuntimeException ignored) { /* The diagnostics page keeps showing permission and provider status. */ }
    }

    private void developerSettings() {
        try { startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)); }
        catch (RuntimeException exception) { toast("请从手机设置打开开发者选项"); }
    }

    private void refreshStatus() {
        if (headerStatus == null) return;
        SimulationService.Status current = SimulationService.read();
        boolean running = current.running();
        boolean pending = "正在启动…".equals(current.message());
        if (prefs.contains("unread_runs")) mergeRunHistory();
        if (running != previousRunning) {
            previousRunning = running;
            if (mapAction != null) refreshMap();
        }
        String header = pending ? "启动中" : running ? current.paused() ? "● 已暂停" : "● 模拟中" : "○ 待机";
        if (!header.contentEquals(headerStatus.getText())) {
            headerStatus.setText(header);
            headerStatus.setBackground(ui.ripple(running ? MINT : LIGHT, 15, 0));
        }
        if (map != null) {
            map.markersEditable(!running && !pending);
            map.active(running ? current.point() : null);
            if (running && !choosing && current.point() != null) {
                String text = current.point().display();
                if (!text.contentEquals(coordinate.getText())) coordinate.setText(text);
                String title = current.route() ? "路线模拟中" : singleModeLabel() + " · 模拟中";
                if (!title.contentEquals(headline.getText())) headline.setText(title);
                boolean holding = "保持最终位置".equals(current.message());
                planOption.setEnabled(true);
                mapOption.setEnabled(current.route() && !holding);
                if (current.route()) {
                    mapOption.setText("实时速度");
                    mapOption.setOnClickListener(v -> liveSpeedDialog());
                    if (shownElapsed != current.elapsed()) {
                        shownElapsed = current.elapsed();
                        PlaybackTimeline.Progress progress = SimulationService.progress(true);
                        if (progress != null) map.completed(progress.completed());
                    }
                } else mapOption.setText("精确选点");
            } else {
                shownElapsed = -1;
                map.completed(Collections.emptyList());
            }
        }
        if (mapAction != null && !choosing) mapAction.setEnabled(!pending);
        if (current.message() != null && !current.message().equals(lastMessage)) {
            lastMessage = current.message();
            if (!pending && !current.message().equals("已停止") && !current.message().equals("路线回放完成")
                    && startRequestedAt != 0 && SystemClock.uptimeMillis() - startRequestedAt < 5000
                    && current.message().contains("开发者选项") && hasWindowFocus()) {
                showMockSetup();
            }
        }
        if (footerNote != null) {
            boolean explain = !running && !pending && current.message() != null && !current.message().equals("已停止");
            RunReport snapshot = SimulationService.report();
            PlaybackTimeline.Progress progress = running ? SimulationService.progress(false) : null;
            String activity = "";
            if (progress != null) {
                String dwell = progress.dwellMs() > 0
                        ? " · 点 " + progress.point() + " 停 " + ((progress.dwellMs() + 999) / 1000) + " 秒" : "";
                activity = "已移 " + distanceText(progress.moved()) + " · 剩 " + distanceText(progress.remaining())
                        + " · " + formatTime(progress.remainingMs()) + dwell
                        + (runStyle == 1 ? " · 第 " + SimulationService.cycle() + " 圈" : "");
                if (!detailsExpanded) activity = "第 " + progress.point() + " 点 · 剩 " + formatTime(progress.remainingMs());
            } else if (running && current.message() != null) activity = current.message();
            String message = explain ? current.message() : activity;
            if (!message.contentEquals(footerNote.getText())) footerNote.setText(message);
            footerNote.setTextColor(explain && !current.message().endsWith("完成") ? ORANGE : SOFT_GREEN);
            footerNote.setVisibility(!message.isEmpty() ? View.VISIBLE : View.GONE);
        }
        if (routeRun != null) {
            routeRun.setText(running ? "停止模拟" : pending ? "正在启动…" : "开始回放");
            routeRun.setEnabled(!pending);
            routeRun.setCompoundDrawables(ui.drawable(running ? Icon.STOP : Icon.PLAY, INK, 18), null, null, null);
            routePause.setVisibility(running && current.route() ? View.VISIBLE : View.GONE);
            if (current.route() && running) {
                routePause.setContentDescription(current.paused() ? "继续路线" : "暂停路线");
                routePause.setCompoundDrawables(ui.drawable(current.paused() ? Icon.PLAY : Icon.PAUSE, WHITE_GREEN, 22), null, null, null);
                routeProgress.setText(formatTime(current.elapsed()) + " / " + formatTime(current.duration())
                        + (current.paused() ? "  ·  已暂停" : "场景断流".equals(current.message()) ? "  ·  场景断流" : "  ·  回放中"));
            } else {
                routeProgress.setText(track.size() + " 个路线点  ·  " + routeSpeedLabel()
                        + ("路线回放完成".equals(current.message()) ? "  ·  已完成" : ""));
            }
        }
        if (probeSender != null) {
            String setup = "系统定位 " + (locationEnabled() ? "已打开" : "已关闭")
                    + "  ·  模拟位置 " + (mockAllowed() ? "已授权" : "未授权");
            if (!setup.contentEquals(probeSetup.getText())) probeSetup.setText(setup);
            RunReport report = SimulationService.report();
            String evidence = report == null ? SimulationService.monitorStatus()
                    : SimulationService.monitorStatus() + "\n" + report.summary();
            if (!evidence.contentEquals(probeEvidence.getText())) probeEvidence.setText(evidence);
            probeSender.setText(current.point() == null ? "尚未发送位置" : current.point().display() + "\n" + current.sent() + " 次发送");
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                probeReceiver.setText("授权精确位置后可查看系统回调");
            } else if (received == null) {
                probeReceiver.setText(listening ? "等待 GPS 回调…" : "GPS 暂不可用");
            } else {
                boolean mock = Build.VERSION.SDK_INT >= 31 ? received.isMock() : received.isFromMockProvider();
                long age = (SystemClock.elapsedRealtimeNanos() - received.getElapsedRealtimeNanos()) / 1_000_000;
                probeReceiver.setText(String.format(Locale.US, "%.5f, %.5f\n精度 %.1f m · %s · %d 个采样\n上次更新 %.1f 秒前",
                        received.getLatitude(), received.getLongitude(), received.getAccuracy(),
                        mock ? "模拟位置" : "系统位置", receivedCount, Math.max(0, age) / 1000.0));
            }
        }
    }

    private String distanceText(double meters) {
        return meters < 1000 ? Math.round(meters) + "米" : String.format(Locale.US, "%.1f公里", meters / 1000);
    }

    private void mergeRunHistory() {
        try {
            JSONArray entries = new JSONArray(prefs.getString("unread_runs", "[]"));
            for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.getJSONObject(i);
                history.recordRun(readPlace(entry), entry.getLong("time"));
            }
            saveState();
        } catch (Exception error) {
            android.util.Log.w("LocationLab", "Could not load the session history", error);
        }
        prefs.edit().remove("unread_runs").apply();
    }

    private String formatTime(long milliseconds) {
        long seconds = TimeUnit.MILLISECONDS.toSeconds(milliseconds);
        return String.format(Locale.US, "%02d:%02d", seconds / 60, seconds % 60);
    }

    private void readState() {
        camera = target.point();
        try {
            String encoded = prefs.getString("state", "");
            if (encoded.isEmpty()) return;
            JSONObject stored = new JSONObject(encoded);
            JSONObject selected = stored.optJSONObject("target");
            if (selected != null) target = readPlace(selected);
            camera = target.point();
            cameraZoom = target.zoom();
            JSONArray plans = stored.optJSONArray("plans");
            if (plans != null) for (int i = 0; i < plans.length(); i++) {
                try { saved.add(readPlan(plans.getJSONObject(i))); } catch (Exception ignored) { }
            } else {
                JSONArray visits = stored.optJSONArray("saved");
                if (visits != null) for (int i = 0; i < visits.length(); i++) {
                    try {
                        Geo.Place point = readPlace(visits.getJSONObject(i));
                        saved.add(new SavedPlan(point.name(), Mode.SINGLE, SingleMode.FIXED, point, 100,
                                Collections.emptyList(), Collections.emptyList(), 5, 0, RunOptions.DEFAULT, 1, false, null));
                    } catch (Exception ignored) { }
                }
            }
            JSONArray route = stored.optJSONArray("track");
            if (route != null) for (int i = 0; i < route.length(); i++) {
                JSONArray entry = route.getJSONArray(i);
                track.add(readRoutePoint(entry));
            }
            JSONArray recent = stored.optJSONArray("history");
            if (recent != null) for (int index = 0; index < recent.length(); index++) {
                try {
                    JSONObject entry = recent.getJSONObject(index);
                    history.restore(new PlaceHistory.Entry(readPlace(entry.getJSONObject("place")),
                            entry.optLong("selectedAt"), entry.optLong("simulatedAt")));
                } catch (Exception ignored) { /* Keep valid records. */ }
            }
            routeTitle = stored.optString("routeTitle", routeTitle);
            runStyle = Math.max(0, Math.min(2, stored.optInt("runStyle", stored.optBoolean("loop") ? 1 : 0)));
            JSONObject savedScenario = stored.optJSONObject("scenario");
            if (savedScenario != null) {
                try { scenario = Scenario.read(savedScenario.toString()); }
                catch (Exception ignored) { /* Retain the route if scene metadata cannot be loaded. */ }
            }
            rate = stored.optInt("rate", 1);
            runOptions = readRunOptions(stored.optJSONObject("runOptions"), (float) stored.optDouble("accuracy", 5));
            mode = "SINGLE".equals(stored.optString("mode", "SINGLE")) ? Mode.SINGLE : Mode.ROUTE;
            try { singleMode = SingleMode.valueOf(stored.optString("singleMode", "FIXED")); }
            catch (IllegalArgumentException ignored) { singleMode = SingleMode.FIXED; }
            radius = Math.max(1, Math.min(RandomArea.MAX_METERS, stored.optInt("radius", 100)));
            double velocity = stored.optDouble("routeSpeed", 5);
            if (Double.isFinite(velocity) && velocity >= .1 && velocity <= 300) routeSpeed = velocity;
            importedTiming = stored.optBoolean("importedTiming", scenario == null && track.stream().anyMatch(point -> point.timeMillis() > 0));
            vertices.addAll(readVertices(stored.optJSONArray("vertices")));
            legacyLoop = stored.optBoolean("multiLoop");
            JSONArray list = stored.optJSONArray("multiStops");
            if (list != null) for (int i = 0; i < list.length() && i < SimulationStop.LIMIT; i++) {
                try {
                    JSONObject stop = list.getJSONObject(i);
                    legacyStops.add(new SimulationStop(readPlace(stop.getJSONObject("place")), stop.getInt("seconds")));
                } catch (Exception ignored) { /* Keep valid points in the sequence. */ }
            }
            if (track.isEmpty() && !legacyStops.isEmpty()) {
                runStyle = legacyLoop ? 1 : 0;
                appendLegacyStops();
            }
        } catch (Exception ignored) { /* Keep defaults if an older preference snapshot is damaged. */ }
    }

    private Geo.Place readPlace(JSONObject object) throws Exception {
        return place(object.getString("name"), object.optString("detail"),
                object.getDouble("lat"), object.getDouble("lon"), object.optDouble("zoom", 16));
    }

    private JSONObject writePlace(Geo.Place point) throws Exception {
        return new JSONObject().put("name", point.name()).put("detail", point.detail())
                .put("lat", point.point().lat()).put("lon", point.point().lon()).put("zoom", point.zoom());
    }

    private Geo.RoutePoint readRoutePoint(JSONArray entry) throws org.json.JSONException {
        return new Geo.RoutePoint(new Geo.Point(entry.getDouble(0), entry.getDouble(1)), entry.optLong(2), entry.optBoolean(3),
                Math.max(0, Math.min(3600, entry.optInt(4))), entry.optDouble(5, 0), entry.optString(6));
    }

    private JSONArray writeRoutePoint(Geo.RoutePoint point) throws org.json.JSONException {
        return new JSONArray().put(point.point().lat()).put(point.point().lon()).put(point.timeMillis())
                .put(point.breakBefore()).put(point.dwell()).put(point.speed()).put(point.label());
    }

    private List<Geo.Point> readVertices(JSONArray source) {
        List<Geo.Point> points = new ArrayList<>();
        if (source != null) for (int i = 0; i < Math.min(RandomArea.MAX_VERTICES, source.length()); i++) {
            try {
                JSONArray point = source.getJSONArray(i);
                points.add(new Geo.Point(point.getDouble(0), point.getDouble(1)));
            } catch (Exception ignored) { }
        }
        return points;
    }

    private JSONArray writeVertices(List<Geo.Point> points) throws org.json.JSONException {
        JSONArray result = new JSONArray();
        for (Geo.Point point : points) result.put(new JSONArray().put(point.lat()).put(point.lon()));
        return result;
    }

    private RunOptions readRunOptions(JSONObject source, float accuracy) {
        try {
            return source == null ? new RunOptions(accuracy, 0, 500, 0, false, "")
                    : new RunOptions((float) source.optDouble("accuracy", 5), source.optDouble("altitude"),
                        source.optInt("interval", 500), source.optInt("duration"), source.optBoolean("keepLast"), source.optString("seed"));
        } catch (IllegalArgumentException error) { return RunOptions.DEFAULT; }
    }

    private JSONObject writeRunOptions(RunOptions value) throws org.json.JSONException {
        return new JSONObject().put("accuracy", value.accuracy()).put("altitude", value.altitude())
                .put("interval", value.interval()).put("duration", value.duration())
                .put("keepLast", value.keepLast()).put("seed", value.seed());
    }

    private SavedPlan readPlan(JSONObject object) throws Exception {
        List<Geo.RoutePoint> points = new ArrayList<>();
        JSONArray route = object.optJSONArray("track");
        if (route != null) for (int i = 0; i < route.length(); i++) points.add(readRoutePoint(route.getJSONArray(i)));
        JSONObject rawScenario = object.optJSONObject("scenario");
        return new SavedPlan(object.getString("name"), Mode.valueOf(object.getString("mode")), SingleMode.valueOf(object.getString("single")),
                readPlace(object.getJSONObject("center")), object.getInt("radius"), readVertices(object.optJSONArray("vertices")), points,
                object.getDouble("speed"), object.getInt("style"), readRunOptions(object.optJSONObject("options"), 5),
                object.optInt("rate", 1), object.optBoolean("imported"), rawScenario == null ? null : Scenario.read(rawScenario.toString()));
    }

    private JSONObject writePlan(SavedPlan plan) throws Exception {
        JSONArray route = new JSONArray();
        for (Geo.RoutePoint point : plan.track()) route.put(writeRoutePoint(point));
        JSONObject object = new JSONObject().put("name", plan.name()).put("mode", plan.mode().name()).put("single", plan.single().name())
                .put("center", writePlace(plan.center())).put("radius", plan.radius()).put("vertices", writeVertices(plan.vertices()))
                .put("track", route).put("speed", plan.speed()).put("style", plan.style()).put("options", writeRunOptions(plan.options()))
                .put("rate", plan.rate()).put("imported", plan.imported());
        if (plan.scenario() != null) object.put("scenario", plan.scenario().json());
        return object;
    }

    private void saveState() {
        try {
            JSONObject state = new JSONObject().put("target", writePlace(target))
                    .put("routeTitle", routeTitle).put("rate", rate).put("runStyle", runStyle).put("routeSpeed", routeSpeed)
                    .put("runOptions", writeRunOptions(runOptions)).put("importedTiming", importedTiming)
                    .put("singleMode", singleMode.name()).put("radius", radius).put("vertices", writeVertices(vertices));
            if (scenario != null) state.put("scenario", scenario.json());
            JSONArray list = new JSONArray();
            for (SimulationStop stop : legacyStops) {
                list.put(new JSONObject().put("place", writePlace(stop.place())).put("seconds", stop.seconds()));
            }
            state.put("mode", mode.name()).put("multiStops", list).put("multiLoop", legacyLoop);
            JSONArray visits = new JSONArray();
            for (SavedPlan plan : saved) visits.put(writePlan(plan));
            JSONArray route = new JSONArray();
            for (Geo.RoutePoint entry : track) {
                route.put(writeRoutePoint(entry));
            }
            JSONArray recent = new JSONArray();
            for (PlaceHistory.Entry entry : history.entries()) {
                recent.put(new JSONObject().put("place", writePlace(entry.place()))
                        .put("selectedAt", entry.selectedAt()).put("simulatedAt", entry.simulatedAt()));
            }
            state.put("plans", visits).put("track", route).put("history", recent);
            prefs.edit().putString("state", state.toString()).apply();
        } catch (Exception ignored) { /* All in-memory values have already passed validation. */ }
    }
}
