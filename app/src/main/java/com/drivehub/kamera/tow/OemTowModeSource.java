package com.drivehub.kamera.tow;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

/** Minimal read-only contract verified against the MG4 VehicleSettingsService. No OEM SDK required. */
final class OemTowModeSource implements TowModeReader.Source {
    static final String HUB = "com.saicmotor.sdk.vehiclesettings.IHubService";
    static final String SETTINGS = "com.saicmotor.sdk.vehiclesettings.IVehicleSettingService";
    private final Context context;
    private volatile IBinder hub;
    private IBinder settings, settingsHub; // Worker thread only.
    private ServiceConnection connection; // Main thread only; each binding has its own identity.

    OemTowModeSource(Context context) { this.context = context.getApplicationContext(); }

    @Override public void connect() {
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

    @Override public TowMode.State read() throws RemoteException {
        IBinder current = hub;
        if (current == null) return TowMode.State.UNKNOWN;
        try {
            if (settingsHub != current || settings == null) {
                settings = vehicleSettings(current);
                settingsHub = current;
            }
            if (settings == null) return TowMode.State.UNKNOWN;
            TowMode.State state = readSetting(settings);
            return hub == current ? state : TowMode.State.UNKNOWN;
        } catch (RemoteException | RuntimeException failure) {
            settings = null;
            throw failure;
        }
    }

    static IBinder vehicleSettings(IBinder hub) throws RemoteException {
        if (!HUB.equals(hub.getInterfaceDescriptor())) return null;
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(HUB);
            data.writeString("vehiclesetting");
            if (!hub.transact(1, data, reply, 0)) return null;
            reply.readException();
            IBinder service = reply.readStrongBinder();
            return service != null && SETTINGS.equals(service.getInterfaceDescriptor()) ? service : null;
        } finally { reply.recycle(); data.recycle(); }
    }

    static TowMode.State readSetting(IBinder settings) throws RemoteException {
        if (!SETTINGS.equals(settings.getInterfaceDescriptor())) return TowMode.State.UNKNOWN;
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SETTINGS);
            if (!settings.transact(0xb4, data, reply, 0)) return TowMode.State.UNKNOWN;
            reply.readException();
            return TowMode.decode(reply.readInt());
        } finally { reply.recycle(); data.recycle(); }
    }

    @Override public void close() {
        ServiceConnection previous = connection;
        connection = null; hub = null;
        if (previous != null) try { context.unbindService(previous); } catch (RuntimeException ignored) { }
    }
}
