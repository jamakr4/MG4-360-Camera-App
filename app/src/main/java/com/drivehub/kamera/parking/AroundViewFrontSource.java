package com.drivehub.kamera.parking;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.IBinder;

/** Front PDC from the OEM around-view hub's AroundViewBean, bound once and kept while in use. */
final class AroundViewFrontSource implements PdcReader.FrontSource {
    private final Context app;
    private volatile IBinder hub;
    private IBinder service;
    private boolean bound;
    private String state = "not bound";
    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            hub = binder;
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            hub = null;
        }
    };

    AroundViewFrontSource(Context context) {
        app = context.getApplicationContext();
    }

    @Override public int[] read() {
        int[] tail = tail();
        if (tail == null)
            return null;
        int[] values = new int[5];
        System.arraycopy(tail, AroundViewProbe.TAIL_FRONT, values, 0, 4);
        values[4] = tail[AroundViewProbe.TAIL_FRONT_CLOSEST];
        return values;
    }

    /** Left then right rear cross-traffic warning levels, or null when unavailable. */
    int[] rearCarWarnings() {
        int[] tail = tail();
        return tail == null ? null
                : new int[] { tail[AroundViewProbe.TAIL_LEFT_REAR_CAR], tail[AroundViewProbe.TAIL_LEFT_REAR_CAR + 1] };
    }

    private int[] tail() {
        try {
            if (!bound) {
                bound = app.bindService(AroundViewProbe.intent(), connection, Context.BIND_AUTO_CREATE);
                state = bound ? "binding" : "bindService refused";
                return null;
            }
            IBinder currentHub = hub;
            if (currentHub == null) {
                service = null;
                return null;
            }
            if (service == null) {
                service = AroundViewProbe.getService(currentHub);
                if (service == null) {
                    state = "hub has no aroundview service";
                    return null;
                }
            }
            int[] tail = AroundViewProbe.tail(service);
            if (tail == null) {
                state = "null bean";
                return null;
            }
            state = "connected";
            return tail;
        } catch (Exception | LinkageError failure) {
            service = null;
            state = failure.getClass().getSimpleName() + ": " + failure.getMessage();
            return null;
        }
    }

    @Override public String diagnostic() {
        return "aroundview " + state;
    }

    @Override public void close() {
        if (bound)
            try {
                app.unbindService(connection);
            } catch (IllegalArgumentException ignored) {
                // Already unbound.
            }
        bound = false;
        hub = null;
        service = null;
        state = "not bound";
    }
}
