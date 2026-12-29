package com.drivehub.kamera.helper.vehiclesensors;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

/** Minimal read-only contract verified against the MG4 VehicleSettingsService. No OEM SDK required. */
public final class OemVehicleService implements AutoCloseable {
    static final String HUB = "com.saicmotor.sdk.vehiclesettings.IHubService";
    static final String SETTINGS = "com.saicmotor.sdk.vehiclesettings.IVehicleSettingService";
    static final String CONDITION = "com.saicmotor.sdk.vehiclesettings.IVehicleConditionService";
    private final Context context;
    private volatile IBinder hub;
    private IBinder settings, settingsHub; // Worker thread only.
    private ServiceConnection connection; // Main thread only; each binding has its own identity.

    public OemVehicleService(Context context) { this.context = context.getApplicationContext(); }

    public void connect() {
        if (connection != null) return;
        ServiceConnection next = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder service) {
                if (connection == this) hub = service;
            }
            @Override public void onServiceDisconnected(ComponentName name) {
                if (connection == this) hub = null;
            }
            @Override public void onBindingDied(ComponentName name) { if (connection == this) close(); }
            @Override public void onNullBinding(ComponentName name) { if (connection == this) close(); }
        };
        connection = next;
        try {
            Intent intent = new Intent().setComponent(new ComponentName("com.saicmotor.service.vehicle",
                    "com.saicmotor.service.vehicle.VehicleService"));
            if (!context.bindService(intent, next, Context.BIND_AUTO_CREATE)) connection = null;
        } catch (RuntimeException failure) { connection = null; }
    }

    /** Worker only. Each owner uses its own binding and a single serial reader. */
    public int towMode() throws RemoteException {
        IBinder current = hub;
        if (current == null) return -1;
        try {
            if (settingsHub != current || settings == null) {
                settings = service(current, "vehiclesetting", SETTINGS);
                settingsHub = current;
            }
            int value = readTowMode(settings);
            return hub == current ? value : -1;
        } catch (RemoteException | RuntimeException failure) {
            settings = null;
            throw failure;
        }
    }

    public boolean cameraKeyEnabled(boolean right) throws RemoteException {
        IBinder current = hub;
        return current != null && cameraKeyEnabled(current, right) && hub == current;
    }

    static boolean cameraKeyEnabled(IBinder hub, boolean right) throws RemoteException {
        // EH32 EU SystemUI: getSteeringWheelDefine (left), getHvacCustomSwitch (right).
        IBinder keys = service(hub, "vehiclesetting", SETTINGS);
        if (readInt(keys, SETTINGS, right ? 0x2b : 0x29) != 4) return false;
        return readInt(service(hub, "vehiclecondition", CONDITION), CONDITION, 4) == 2;
    }

    static int readTowMode(IBinder settings) throws RemoteException {
        return readInt(settings, SETTINGS, 0xb4);
    }

    static IBinder service(IBinder hub, String name, String descriptor) throws RemoteException {
        if (!HUB.equals(hub.getInterfaceDescriptor())) return null;
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(HUB);
            data.writeString(name);
            if (!hub.transact(1, data, reply, 0)) return null;
            reply.readException();
            IBinder service = reply.readStrongBinder();
            return service != null && descriptor.equals(service.getInterfaceDescriptor()) ? service : null;
        } finally { reply.recycle(); data.recycle(); }
    }

    private static int readInt(IBinder settings, String descriptor, int getter) throws RemoteException {
        if (settings == null || !descriptor.equals(settings.getInterfaceDescriptor())) return -1;
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(descriptor);
            if (!settings.transact(getter, data, reply, 0)) return -1;
            reply.readException();
            return reply.readInt();
        } finally { reply.recycle(); data.recycle(); }
    }

    @Override public void close() {
        ServiceConnection previous = connection;
        connection = null; hub = null;
        if (previous != null) try { context.unbindService(previous); } catch (RuntimeException ignored) { }
    }
}
