package com.drivehub.kamera.parking;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import com.drivehub.kamera.dev.DevRuntimeLog;

/**
 * Says the guide's words with the car's own voice. The head unit has no Android speech engine: it
 * talks through a SAIC service, bound by name as the car's own apps and EVTasker do.
 */
final class GuideVoice implements ServiceConnection {
    private static final String PACKAGE = "com.saicmotor.voicetts", SERVICE = PACKAGE + ".TtsService",
            INTERFACE = PACKAGE + ".ITtsService";
    private static final int PROMPT = IBinder.FIRST_CALL_TRANSACTION;

    private final Context context;
    private volatile IBinder voice;
    private boolean bound;
    /** Planning thread. */
    private String said = "";

    GuideVoice(Context context) {
        this.context = context.getApplicationContext();
    }

    /** Main thread. */
    void start() {
        if (bound)
            return;
        try {
            bound = context.bindService(new Intent().setClassName(PACKAGE, SERVICE), this, Context.BIND_AUTO_CREATE);
        } catch (SecurityException refused) {
            DevRuntimeLog.add("Guide", "voice: " + refused);
        }
        if (!bound)
            DevRuntimeLog.add("Guide", "voice: the car's speech service is not there");
    }

    /** Main thread. */
    void stop() {
        if (bound)
            context.unbindService(this);
        bound = false;
        voice = null;
    }

    void reset() {
        said = "";
    }

    /**
     * what: the action, said once until it changes; words: how it is said now. Cuts short what the
     * car is saying: a STOP cannot wait for the end of the sentence before it. Never blocks.
     */
    void say(String what, String words) {
        IBinder v = voice;
        if (v == null || what.equals(said))
            return;
        said = what;
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(INTERFACE);
            data.writeString(words);
            data.writeInt(1);
            data.writeString(context.getPackageName());
            v.transact(PROMPT, data, null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException | RuntimeException failure) {
            DevRuntimeLog.add("Guide", "voice: " + failure);
        } finally {
            data.recycle();
        }
    }

    @Override public void onServiceConnected(ComponentName name, IBinder service) {
        voice = service;
    }

    @Override public void onServiceDisconnected(ComponentName name) {
        voice = null;
    }
}
