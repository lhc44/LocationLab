package com.locationlab.android;

import android.app.Service;
import android.content.Intent;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;

/** A private process that reads what Android actually delivers to a GPS listener. */
public final class SystemLocationMonitor extends Service implements LocationListener {
    static final int CONNECT = 1;
    static final int FIX = 2;
    static final int READY = 3;
    static final int UNAVAILABLE = 4;

    private final Messenger endpoint = new Messenger(new Handler(Looper.getMainLooper(), this::handle));
    private LocationManager locations;
    private Messenger receiver;
    private boolean listening;

    @Override public void onCreate() {
        super.onCreate();
        locations = getSystemService(LocationManager.class);
    }

    private boolean handle(Message message) {
        if (message.what != CONNECT || message.replyTo == null) return false;
        receiver = message.replyTo;
        if (!listening) {
            if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                send(UNAVAILABLE, null);
                return true;
            }
            try {
                locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0, 0, this, Looper.getMainLooper());
                listening = true;
            } catch (RuntimeException error) {
                send(UNAVAILABLE, null);
                return true;
            }
        }
        send(READY, null);
        return true;
    }

    @Override public void onLocationChanged(Location location) {
        Bundle sample = new Bundle();
        sample.putDouble("lat", location.getLatitude());
        sample.putDouble("lon", location.getLongitude());
        sample.putFloat("accuracy", location.getAccuracy());
        sample.putLong("fixNanos", location.getElapsedRealtimeNanos());
        sample.putBoolean("mock", Build.VERSION.SDK_INT >= 31 ? location.isMock() : location.isFromMockProvider());
        send(FIX, sample);
    }

    private void send(int kind, Bundle data) {
        if (receiver == null) return;
        Message update = Message.obtain(null, kind);
        if (data != null) update.setData(data);
        try { receiver.send(update); }
        catch (RemoteException error) { detach(); }
    }

    private void detach() {
        receiver = null;
        if (listening) {
            locations.removeUpdates(this);
            listening = false;
        }
    }

    @Override public void onProviderEnabled(String provider) { send(READY, null); }
    @Override public void onProviderDisabled(String provider) { send(UNAVAILABLE, null); }
    @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
    @Override public IBinder onBind(Intent intent) { return endpoint.getBinder(); }
    @Override public boolean onUnbind(Intent intent) { detach(); return false; }
    @Override public void onDestroy() { detach(); super.onDestroy(); }
}
