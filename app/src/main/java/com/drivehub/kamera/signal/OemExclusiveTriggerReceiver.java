package com.drivehub.kamera.signal;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import com.drivehub.kamera.dev.DevRuntimeLog;
import com.drivehub.kamera.settings.UiPrefs;

/**
 * Lets a companion app (EVTasker) switch the OEM 360 takeover, the Settings "Allow OEM" switch
 * inverted: enabled=true takes the cameras from the OEM, false gives them back. No extra toggles.
 */
public class OemExclusiveTriggerReceiver extends BroadcastReceiver {
    public static final String ACTION_SET_OEM_EXCLUSIVE = "com.drivehub.kamera.action.SET_OEM_EXCLUSIVE";
    public static final String EXTRA_ENABLED = "enabled";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null || !ACTION_SET_OEM_EXCLUSIVE.equals(intent.getAction())) return;
        SharedPreferences prefs = UiPrefs.getPrefs(context);
        boolean exclusive = intent.hasExtra(EXTRA_ENABLED)
                ? intent.getBooleanExtra(EXTRA_ENABLED, false)
                : UiPrefs.isOemAvmCoexistEnabled(prefs);
        // Same paths as Settings: giving back is the explicit restore, taking over is the switch.
        if (exclusive) UiPrefs.setOemAvmCoexistEnabled(prefs, false);
        else SignalService.restoreOemCamera(context);
        DevRuntimeLog.add("OemExclusiveTriggerReceiver", "external trigger set OEM exclusive=" + exclusive);
    }
}
