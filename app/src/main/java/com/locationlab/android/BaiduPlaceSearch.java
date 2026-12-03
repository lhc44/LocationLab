package com.locationlab.android;

import android.os.Handler;
import android.os.Looper;

import com.baidu.mapapi.RequestAuthResultListener;
import com.baidu.mapapi.SDKInitializer;
import com.baidu.mapapi.model.LatLng;
import com.baidu.mapapi.search.core.PoiInfo;
import com.baidu.mapapi.search.core.SearchResult.ERRORNO;
import com.baidu.mapapi.search.poi.OnGetPoiSearchResultListener;
import com.baidu.mapapi.search.poi.PoiCitySearchOption;
import com.baidu.mapapi.search.poi.PoiDetailResult;
import com.baidu.mapapi.search.poi.PoiDetailSearchResult;
import com.baidu.mapapi.search.poi.PoiIndoorResult;
import com.baidu.mapapi.search.poi.PoiResult;
import com.baidu.mapapi.search.poi.PoiSearch;
import com.baidu.mapapi.search.sug.SuggestionResult;
import com.baidu.mapapi.search.sug.SuggestionSearch;
import com.baidu.mapapi.search.sug.SuggestionSearchOption;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class BaiduPlaceSearch {
    interface Callback {
        void finished(List<Geo.Place> places, String feedback);
    }

    private static final long[] RETRY_DELAYS_MS = {400, 1200, 2400, 3800};
    private static final int SECURITY_CODE_MISMATCH = 230;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final String keyword, city;
    private final Callback callback;
    private final Runnable retry = this::requestPlaces;
    private final RequestAuthResultListener authListener = (code, ignored) -> main.post(() -> onAuthorization(code));
    private PoiSearch poi;
    private SuggestionSearch suggestion;
    private int attempts;
    private int authCode = RequestAuthResultListener.STATUS_AUTH_RESULT_NULL;
    private boolean closed, waitingForAuth, authListenerRegistered;

    BaiduPlaceSearch(String keyword, String city, Callback callback) {
        this.keyword = keyword;
        this.city = city;
        this.callback = callback;
    }

    void start() {
        try {
            SDKInitializer.addAuthResultListener(authListener);
            authListenerRegistered = true;
            poi = PoiSearch.newInstance();
            main.postDelayed(this::onTimeout, 15_000);
            requestPlaces();
        } catch (RuntimeException | LinkageError error) {
            unavailable(error);
        }
    }

    private void requestPlaces() {
        if (closed) return;
        main.removeCallbacks(retry);
        waitingForAuth = false;
        int currentAttempt = ++attempts;
        try {
            poi.setOnGetPoiSearchResultListener(new OnGetPoiSearchResultListener() {
                @Override public void onGetPoiResult(PoiResult result) {
                    main.post(() -> {
                        if (!closed && !waitingForAuth && attempts == currentAttempt) acceptPlaces(result);
                    });
                }
                @Override public void onGetPoiDetailResult(PoiDetailResult result) { }
                @Override public void onGetPoiDetailResult(PoiDetailSearchResult result) { }
                @Override public void onGetPoiIndoorResult(PoiIndoorResult result) { }
            });
            if (!poi.searchInCity(new PoiCitySearchOption().city(city).keyword(keyword)
                    .cityLimit(false).pageNum(0).pageCapacity(15))) waitForAuthorization();
        } catch (RuntimeException | LinkageError error) {
            unavailable(error);
        }
    }

    private void waitForAuthorization() {
        // A rejected dispatch may arrive before the SDK's asynchronous authorization result.
        if (attempts > RETRY_DELAYS_MS.length) {
            finish(Collections.emptyList(), authorizationMessage());
            return;
        }
        waitingForAuth = true;
        main.postDelayed(retry, RETRY_DELAYS_MS[attempts - 1]);
    }

    private void onAuthorization(int code) {
        if (closed) return;
        boolean becameAuthorized = authCode != 0 && code == 0;
        authCode = code;
        if (code == SECURITY_CODE_MISMATCH) finish(Collections.emptyList(), authorizationMessage());
        else if (becameAuthorized && waitingForAuth) requestPlaces();
    }

    private void acceptPlaces(PoiResult result) {
        ERRORNO code = result == null ? ERRORNO.RESULT_NOT_FOUND : result.error;
        if (code == ERRORNO.PERMISSION_UNFINISHED) {
            waitForAuthorization();
            return;
        }
        if (code != ERRORNO.NO_ERROR && code != ERRORNO.RESULT_NOT_FOUND && code != ERRORNO.AMBIGUOUS_KEYWORD) {
            finish(Collections.emptyList(), code == ERRORNO.KEY_ERROR && authCode != 0 ? authorizationMessage() : message(code));
            return;
        }
        List<Geo.Place> matches = new ArrayList<>();
        if (result != null && result.getAllPoi() != null) {
            for (PoiInfo place : result.getAllPoi()) add(matches, place.name, place.address, place.location);
        }
        if (matches.isEmpty()) requestSuggestions();
        else finish(matches, "百度地图搜索结果");
    }

    private void requestSuggestions() {
        try {
            main.removeCallbacks(retry);
            suggestion = SuggestionSearch.newInstance();
            suggestion.setOnGetSuggestionResultListener(result -> main.post(() -> acceptSuggestions(result)));
            if (!suggestion.requestSuggestion(new SuggestionSearchOption().city(city).keyword(keyword).citylimit(false))) {
                finish(Collections.emptyList(), authCode == 0
                        ? "未查询到地点，可缩短关键词或更换城市" : authorizationMessage());
            }
        } catch (RuntimeException | LinkageError error) {
            unavailable(error);
        }
    }

    private void acceptSuggestions(SuggestionResult result) {
        if (closed) return;
        List<Geo.Place> matches = new ArrayList<>();
        if (result != null && result.error == ERRORNO.NO_ERROR && result.getAllSuggestions() != null) {
            for (SuggestionResult.SuggestionInfo place : result.getAllSuggestions()) {
                String address = place.address == null ? firstNonempty(place.city, place.district) : place.address;
                add(matches, place.key, address, place.pt);
            }
        }
        String feedback = matches.isEmpty() ? message(result == null ? null : result.error) : "百度地图相关地点";
        finish(matches, feedback);
    }

    private static void add(List<Geo.Place> places, String name, String address, LatLng position) {
        if (name == null || name.trim().isEmpty() || position == null) return;
        try {
            Geo.Point point = LabMap.fromMap(position);
            if (places.stream().noneMatch(previous -> previous.name().equals(name) && previous.point().equals(point))) {
                places.add(new Geo.Place(name, firstNonempty(address, "百度地图"), point, 17));
            }
        } catch (IllegalArgumentException ignored) { /* Ignore malformed coordinates from the service. */ }
    }

    private static String firstNonempty(String first, String second) {
        return first == null || first.trim().isEmpty() ? (second == null ? "" : second) : first;
    }

    private static String message(ERRORNO code) {
        if (code == ERRORNO.KEY_ERROR || code == ERRORNO.PERMISSION_UNFINISHED || code == ERRORNO.NO_ADVANCED_PERMISSION) {
            return "百度地点搜索鉴权失败，请检查 AK 和服务权限";
        }
        if (code == ERRORNO.NETWORK_ERROR || code == ERRORNO.NETWORK_TIME_OUT || code == ERRORNO.REQUEST_ERROR) {
            return "百度地点搜索连接失败，请检查网络后重试";
        }
        if (code == null || code == ERRORNO.RESULT_NOT_FOUND || code == ERRORNO.AMBIGUOUS_KEYWORD || code == ERRORNO.NO_ERROR) {
            return "没有找到地点，可换关键词或城市";
        }
        return "百度搜索返回错误（" + code.name() + "）";
    }

    private String authorizationMessage() {
        if (authCode == 0) return "百度地点检索未能提交，请重试";
        if (authCode == SECURITY_CODE_MISMATCH) {
            return "百度安全码与 AK 不匹配（230）。请在百度开放平台核对该 Android 应用的包名及发布版 SHA1。";
        }
        if (authCode == RequestAuthResultListener.STATUS_AUTH_RESULT_NULL || authCode == 601 || authCode == 602) {
            return "百度地点检索尚未完成授权，请稍后重试";
        }
        return "百度地点检索授权失败（" + authCode + "）";
    }

    private void onTimeout() {
        finish(Collections.emptyList(), waitingForAuth ? authorizationMessage()
                : "百度地点搜索响应超时，请重试");
    }

    private void unavailable(Throwable error) {
        android.util.Log.w("LocationLab", "Baidu place search unavailable: " + error.getClass().getSimpleName());
        finish(Collections.emptyList(), "百度地点搜索暂不可用");
    }

    private void finish(List<Geo.Place> places, String feedback) {
        if (closed) return;
        close();
        callback.finished(places, feedback);
    }

    void close() {
        if (closed) return;
        closed = true;
        main.removeCallbacksAndMessages(null);
        if (authListenerRegistered) SDKInitializer.removeAuthResultListener(authListener);
        if (poi != null) poi.destroy();
        if (suggestion != null) suggestion.destroy();
        poi = null;
        suggestion = null;
    }
}
