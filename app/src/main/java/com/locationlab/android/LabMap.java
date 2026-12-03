package com.locationlab.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.baidu.mapapi.CoordType;
import com.baidu.mapapi.RequestAuthResultListener;
import com.baidu.mapapi.SDKInitializer;
import com.baidu.mapapi.map.BaiduMap;
import com.baidu.mapapi.map.BaiduMapOptions;
import com.baidu.mapapi.map.BitmapDescriptor;
import com.baidu.mapapi.map.BitmapDescriptorFactory;
import com.baidu.mapapi.map.CircleOptions;
import com.baidu.mapapi.map.MapPoi;
import com.baidu.mapapi.map.MapStatus;
import com.baidu.mapapi.map.MapStatusUpdateFactory;
import com.baidu.mapapi.map.Marker;
import com.baidu.mapapi.map.MarkerOptions;
import com.baidu.mapapi.map.Overlay;
import com.baidu.mapapi.map.PolylineOptions;
import com.baidu.mapapi.map.PolygonOptions;
import com.baidu.mapapi.map.Stroke;
import com.baidu.mapapi.map.TextureMapView;
import com.baidu.mapapi.model.LatLng;
import com.baidu.mapapi.model.LatLngBounds;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

final class LabMap extends FrameLayout {
    interface Listener {
        void picked(Geo.Point point);
        void cameraChanged();
        boolean markerPicked(int index);
        void markerDragged(int index, Geo.Point point, boolean done);
    }

    private static final int GREEN = 0xff185746, REMAINING = 0xff8b9a95, REAL = 0xff7d50b3;
    private final List<Overlay> lines = new ArrayList<>(), finishedLines = new ArrayList<>(), pins = new ArrayList<>();
    private final List<BitmapDescriptor> numbered = new ArrayList<>();
    private List<Geo.Point> vertices = Collections.emptyList();
    private List<Geo.RoutePoint> finished = Collections.emptyList();
    private boolean editable;
    private Geo.Point actual;
    private final Listener listener;
    private final TextView status;
    private final View reticle;
    private List<Geo.RoutePoint> route = Collections.emptyList();
    private TextureMapView surface;
    private BaiduMap baidu;
    private BitmapDescriptor selectedIcon, activeIcon, stopIcon, realIcon;
    private Marker selectedMarker, activeMarker, realMarker;
    private Overlay fenceOverlay;
    private Scenario.Fence fence;
    private Geo.Point center, selected, active;
    private double zoom;
    private boolean satellite, resumed, disposed, userGesture, fittingRoute, tilesLoaded, authRegistered;
    private final RequestAuthResultListener authListener = (code, message) -> post(() -> {
        if (disposed || baidu == null) return;
        if (code != 0 && code != RequestAuthResultListener.STATUS_AUTH_RESULT_NULL && !tilesLoaded) {
            showStatus("百度地图暂不可用（" + code + "）");
        }
    });

    LabMap(Context context, Geo.Point center, double zoom, boolean satellite, Listener listener) {
        super(context);
        this.center = center;
        this.zoom = boundedZoom(zoom);
        this.satellite = satellite;
        this.listener = listener;
        setBackgroundColor(0xffe8eee2);
        LabUi ui = new LabUi(context);
        status = ui.text("", 13, LabUi.SAGE, true);
        status.setGravity(Gravity.CENTER);
        status.setBackground(ui.shape(LabUi.WHITE, 14, LabUi.LINE));
        status.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
        status.setVisibility(GONE);
        addView(status, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        reticle = new View(context) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas canvas) {
                float x = getWidth() / 2f, y = getHeight() / 2f, unit = getResources().getDisplayMetrics().density;
                paint.setStyle(Paint.Style.STROKE);
                for (int pass = 0; pass < 2; pass++) {
                    paint.setColor(pass == 0 ? Color.WHITE : GREEN);
                    paint.setStrokeWidth((pass == 0 ? 4 : 1.8f) * unit);
                    canvas.drawCircle(x, y, 10 * unit, paint);
                    canvas.drawLine(x - 17 * unit, y, x + 17 * unit, y, paint);
                    canvas.drawLine(x, y - 17 * unit, x, y + 17 * unit, paint);
                }
            }
        };
        reticle.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        reticle.setVisibility(GONE);
        addView(reticle, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    void showStatus(String text) {
        status.setText(text);
        status.setVisibility(VISIBLE);
    }

    boolean ready() { return baidu != null; }

    void start() {
        if (disposed || baidu != null) return;
        showStatus("正在加载百度地图…");
        try {
            Context app = getContext().getApplicationContext();
            SDKInitializer.setAgreePrivacy(app, true);
            SDKInitializer.addAuthResultListener(authListener);
            authRegistered = true;
            if (!SDKInitializer.isInitialized()) {
                SDKInitializer.setHttpsEnable(true);
                SDKInitializer.initialize(app);
                SDKInitializer.setCoordType(CoordType.BD09LL);
            }
            MapStatus position = new MapStatus.Builder().target(toMap(center)).zoom((float) zoom).build();
            BaiduMapOptions options = new BaiduMapOptions().mapStatus(position).mapType(mapType())
                    .compassEnabled(false).overlookingGesturesEnabled(false).rotateGesturesEnabled(false)
                    .zoomControlsEnabled(false).scaleControlEnabled(true);
            surface = new TextureMapView(getContext(), options);
            baidu = surface.getMap();
            baidu.setOnMapTileLoadedCallback(() -> post(() -> {
                if (disposed) return;
                tilesLoaded = true;
                status.setVisibility(GONE);
            }));
            baidu.setOnMapClickListener(new BaiduMap.OnMapClickListener() {
                @Override public void onMapClick(LatLng point) { pick(point); }
                @Override public void onMapPoiClick(MapPoi point) { pick(point.getPosition()); }
            });
            baidu.setOnMarkerClickListener(marker -> marker.getExtraInfo() != null
                    && listener.markerPicked(marker.getExtraInfo().getInt("pointIndex", -1)));
            baidu.setOnMarkerDragListener(new BaiduMap.OnMarkerDragListener() {
                @Override public void onMarkerDragStart(Marker marker) { }
                @Override public void onMarkerDrag(Marker marker) { updateDrag(marker, false); }
                @Override public void onMarkerDragEnd(Marker marker) { updateDrag(marker, true); }
            });
            baidu.setOnMapStatusChangeListener(new BaiduMap.OnMapStatusChangeListener() {
                @Override public void onMapStatusChangeStart(MapStatus state) { }
                @Override public void onMapStatusChangeStart(MapStatus state, int cause) {
                    userGesture = cause == BaiduMap.OnMapStatusChangeListener.REASON_GESTURE;
                }
                @Override public void onMapStatusChange(MapStatus state) {
                    if (userGesture) updateCamera(state);
                }
                @Override public void onMapStatusChangeFinish(MapStatus state) {
                    if (userGesture || fittingRoute) updateCamera(state);
                    userGesture = fittingRoute = false;
                }
            });
            selectedIcon = dot(25, GREEN);
            realIcon = dot(16, REAL);
            activeIcon = dot(18, 0xff1676db);
            stopIcon = dot(9, GREEN);
            addView(surface, 0, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            if (resumed) surface.onResume();
            selectedMarker = marker(null, selected, selectedIcon, 2);
            activeMarker = marker(null, active, activeIcon, 3);
            realMarker = marker(null, actual, realIcon, 2);
            renderGeometry(false);
            lineSegments(finished, finishedLines, GREEN, 7, 1);
            postDelayed(() -> {
                if (!disposed && !tilesLoaded && "正在加载百度地图…".contentEquals(status.getText())) {
                    showStatus("百度底图尚未加载，请检查网络");
                }
            }, 12_000);
        } catch (RuntimeException | LinkageError error) {
            android.util.Log.w("LocationLab", "Baidu map initialization failed: " + error.getClass().getSimpleName());
            releaseSdk();
            showStatus("百度地图暂无法打开");
        }
    }

    void foreground(boolean value) {
        if (resumed == value) return;
        resumed = value;
        if (surface != null) {
            if (value) surface.onResume();
            else surface.onPause();
        }
    }

    void dispose() {
        disposed = true;
        releaseSdk();
    }

    private void releaseSdk() {
        if (authRegistered) SDKInitializer.removeAuthResultListener(authListener);
        authRegistered = false;
        if (surface != null) {
            TextureMapView old = surface;
            surface = null;
            try { old.onDestroy(); }
            catch (RuntimeException | LinkageError ignored) { }
            removeView(old);
        }
        baidu = null;
        lines.clear();
        finishedLines.clear();
        pins.clear();
        selectedMarker = activeMarker = realMarker = null;
        fenceOverlay = null;
        if (selectedIcon != null) selectedIcon.recycle();
        if (activeIcon != null) activeIcon.recycle();
        if (stopIcon != null) stopIcon.recycle();
        if (realIcon != null) realIcon.recycle();
        for (BitmapDescriptor icon : numbered) icon.recycle();
        numbered.clear();
        selectedIcon = activeIcon = stopIcon = realIcon = null;
    }

    static LatLng toMap(Geo.Point point) {
        Geo.Point nativePoint = CoordinateInput.toBaiduMap(point);
        return new LatLng(Math.max(-Geo.MAP_LAT, Math.min(Geo.MAP_LAT, nativePoint.lat())), nativePoint.lon());
    }

    static Geo.Point fromMap(LatLng point) {
        return CoordinateInput.fromBaiduMap(new Geo.Point(point.latitude, point.longitude));
    }

    private void pick(LatLng point) {
        if (disposed || point == null) return;
        listener.picked(fromMap(point));
    }

    private void updateCamera(MapStatus state) {
        if (disposed || state == null || state.target == null) return;
        center = fromMap(state.target);
        zoom = state.zoom;
        listener.cameraChanged();
    }

    void center(Geo.Point point, double level) {
        center = point;
        zoom = boundedZoom(level);
        userGesture = fittingRoute = false;
        if (baidu != null) baidu.setMapStatus(MapStatusUpdateFactory.newLatLngZoom(toMap(point), (float) zoom));
        listener.cameraChanged();
    }

    Geo.Point center() { return center; }
    double zoom() { return zoom; }
    void zoomBy(double change) { center(center, zoom + change); }

    void satellite(boolean enabled) {
        satellite = enabled;
        if (baidu != null) baidu.setMapType(mapType());
    }

    private int mapType() { return satellite ? BaiduMap.MAP_TYPE_SATELLITE : BaiduMap.MAP_TYPE_NORMAL; }
    private double boundedZoom(double level) { return Math.max(4, Math.min(satellite ? 20 : 21, level)); }

    void fitRoute(List<Geo.RoutePoint> points) {
        if (points.isEmpty()) return;
        Geo.Point first = points.get(0).point();
        if (baidu == null || points.stream().allMatch(point -> point.point().equals(first))) {
            center(first, 16);
            return;
        }
        LatLngBounds.Builder bounds = new LatLngBounds.Builder();
        for (Geo.RoutePoint point : points) bounds.include(toMap(point.point()));
        fittingRoute = true;
        baidu.setMapStatus(MapStatusUpdateFactory.newLatLngBounds(bounds.build()));
    }

    void selecting(boolean value) {
        reticle.setVisibility(value ? VISIBLE : GONE);
    }

    void selected(Geo.Point value) {
        selected = value;
        if (baidu != null) selectedMarker = marker(selectedMarker, value, selectedIcon, 2);
    }

    void active(Geo.Point value) {
        if (Objects.equals(active, value)) return;
        active = value;
        if (baidu != null) activeMarker = marker(activeMarker, value, activeIcon, 3);
    }

    private Marker marker(Marker old, Geo.Point value, BitmapDescriptor icon, int z) {
        if (value == null) {
            if (old != null) old.remove();
            return null;
        }
        LatLng nativePoint = toMap(value);
        if (old != null) {
            old.setPosition(nativePoint);
            return old;
        }
        return (Marker) baidu.addOverlay(new MarkerOptions().position(nativePoint).anchor(.5f, .5f).icon(icon).zIndex(z));
    }

    void setGeometry(List<Geo.RoutePoint> points, List<Geo.Point> polygon, Geo.Point point, Scenario.Fence circle,
                     boolean dragging, boolean canEdit) {
        route = new ArrayList<>(points);
        vertices = new ArrayList<>(polygon);
        editable = canEdit;
        if (!dragging) selected(point);
        fence = circle;
        if (baidu != null) renderGeometry(dragging);
    }

    void realPosition(Geo.Point point) {
        actual = point;
        if (baidu != null) realMarker = marker(realMarker, point, realIcon, 2);
    }

    void completed(List<Geo.RoutePoint> points) {
        if (finished.equals(points)) return;
        finished = new ArrayList<>(points);
        if (baidu != null) {
            if (finished.isEmpty() || finishedLines.isEmpty()) {
                clear(lines);
                lineSegments(route, lines, finished.isEmpty() ? GREEN : REMAINING, 8, 0);
            }
            clear(finishedLines);
            lineSegments(finished, finishedLines, GREEN, 7, 1);
        }
    }

    void markersEditable(boolean enabled) {
        if (editable == enabled) return;
        editable = enabled;
        for (Overlay pin : pins) ((Marker) pin).setDraggable(enabled);
    }

    private void updateDrag(Marker marker, boolean done) {
        if (marker.getExtraInfo() == null || !editable) return;
        int index = marker.getExtraInfo().getInt("pointIndex", -1);
        if (index < 0) return;
        Geo.Point point = fromMap(marker.getPosition());
        if (done) post(() -> { if (!disposed) listener.markerDragged(index, point, true); });
        else listener.markerDragged(index, point, false);
    }

    private void renderGeometry(boolean dragging) {
        clear(lines);
        lineSegments(route, lines, finished.isEmpty() ? GREEN : REMAINING, 8, 0);
        List<LatLng> border = new ArrayList<>();
        for (Geo.Point p : vertices) border.add(toMap(p));
        if (border.size() == 2) drawLine(border, lines, GREEN, 6, 0);
        if (border.size() >= 3) {
            try {
                new RandomArea.Polygon(vertices);
                lines.add(baidu.addOverlay(new PolygonOptions().points(border).fillColor(0x33185746)
                        .stroke(new Stroke(4, GREEN)).zIndex(0)));
            } catch (IllegalArgumentException invalid) {
                border.add(border.get(0));
                drawLine(border, lines, LabUi.ORANGE, 5, 0);
            }
        }
        if (dragging) return;
        renderFence();
        clear(pins);
        int count = vertices.isEmpty() ? route.size() : vertices.size();
        int stride = count <= 200 ? 1 : (count + 79) / 80;
        for (int i = 0; i < count; i++) {
            if (i % stride != 0 && i != count - 1) continue;
            Geo.Point location = vertices.isEmpty() ? route.get(i).point() : vertices.get(i);
            Marker pin = marker(null, location, count <= 200 ? number(i) : stopIcon, 2);
            android.os.Bundle index = new android.os.Bundle();
            index.putInt("pointIndex", i);
            pin.setExtraInfo(index);
            pin.setDraggable(editable);
            pins.add(pin);
        }
    }

    private static void clear(List<Overlay> layers) {
        for (Overlay overlay : layers) overlay.remove();
        layers.clear();
    }

    private void lineSegments(List<Geo.RoutePoint> geometry, List<Overlay> overlays, int color, int width, int z) {
        List<LatLng> segment = new ArrayList<>();
        for (Geo.RoutePoint point : geometry) {
            if (point.breakBefore()) {
                drawLine(segment, overlays, color, width, z);
                segment = new ArrayList<>();
            }
            LatLng position = toMap(point.point());
            if (segment.isEmpty() || !segment.get(segment.size() - 1).equals(position)) segment.add(position);
        }
        drawLine(segment, overlays, color, width, z);
    }

    private void drawLine(List<LatLng> points, List<Overlay> overlays, int color, int width, int z) {
        if (points.size() >= 2) overlays.add(baidu.addOverlay(new PolylineOptions().points(points).width(width).color(color).zIndex(z)));
    }

    private BitmapDescriptor number(int index) {
        while (numbered.size() <= index) numbered.add(dot(24, GREEN, Integer.toString(numbered.size() + 1)));
        return numbered.get(index);
    }

    void fence(Scenario.Fence value) {
        fence = value;
        if (baidu != null) renderFence();
    }

    private void renderFence() {
        if (fenceOverlay != null) fenceOverlay.remove();
        fenceOverlay = fence == null ? null : baidu.addOverlay(new CircleOptions().center(toMap(fence.center()))
                .radius((int) Math.max(1, Math.round(fence.radius()))).fillColor(0x33185746)
                .stroke(new Stroke(4, GREEN)));
    }

    private BitmapDescriptor dot(int dp, int color) { return dot(dp, color, null); }

    private BitmapDescriptor dot(int dp, int color, String label) {
        int size = Math.round(dp * getResources().getDisplayMetrics().density);
        Bitmap image = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(image);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.WHITE);
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint);
        paint.setColor(color);
        canvas.drawCircle(size / 2f, size / 2f, size * .42f, paint);
        if (label != null) {
            paint.setColor(Color.WHITE);
            paint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            paint.setTextSize(size * (label.length() > 2 ? .37f : .5f));
            paint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(label, size / 2f, size / 2f - (paint.ascent() + paint.descent()) / 2f, paint);
        }
        BitmapDescriptor icon = BitmapDescriptorFactory.fromBitmap(image);
        image.recycle();
        return icon;
    }
}
