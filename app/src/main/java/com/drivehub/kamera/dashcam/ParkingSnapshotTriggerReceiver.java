package com.drivehub.kamera.dashcam;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.drivehub.kamera.dev.DevRuntimeLog;
import com.drivehub.kamera.signal.SignalService;

public final class ParkingSnapshotTriggerReceiver extends BroadcastReceiver {
    public static final String ACTION_TRIGGER_PARKING_SNAPSHOT = "com.drivehub.kamera.action.TRIGGER_PARKING_SNAPSHOT";

    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION_TRIGGER_PARKING_SNAPSHOT.equals(intent.getAction())) return;
        Intent request = new Intent(context, SignalService.class).setAction(ACTION_TRIGGER_PARKING_SNAPSHOT);
        try {
            context.startForegroundService(request);
        } catch (RuntimeException error) {
            DevRuntimeLog.add("Parking snapshot", "External request could not start service: " + error);
        }
    }
}
