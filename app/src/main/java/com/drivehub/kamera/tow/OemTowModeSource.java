package com.drivehub.kamera.tow;

import android.content.Context;
import android.os.RemoteException;
import com.drivehub.kamera.helper.vehiclesensors.OemVehicleService;

final class OemTowModeSource implements TowModeReader.Source {
    private final OemVehicleService vehicle;

    OemTowModeSource(Context context) { vehicle = new OemVehicleService(context); }

    @Override public void connect() { vehicle.connect(); }
    @Override public TowMode.State read() throws RemoteException { return TowMode.decode(vehicle.towMode()); }
    @Override public void close() { vehicle.close(); }
}
