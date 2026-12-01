package com.drivehub.kamera.parking;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.Parcel;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Reads one AroundViewBean from the OEM around-view hub, the way SAIC's own
 * com.saicmotor.sdk.aroundview SDK does (bind, IHubService.getService("aroundview"),
 * IAroundViewService.getAroundViewAllSts). Raw transactions, read-only: only
 * transaction 3 (the getter) is ever sent; the set* transactions 4-9 are not.
 */
final class AroundViewProbe {
    private static final String PACKAGE = "com.saicmotor.service.aroundview";
    private static final String SERVICE = "com.saicmotor.service.aroundview.AroundViewService";
    private static final String HUB = "com.saicmotor.sdk.aroundview.IHubService";
    private static final String AROUND_VIEW = "com.saicmotor.sdk.aroundview.IAroundViewService";
    private static final int HUB_GET_SERVICE = 1, GET_AROUND_VIEW_ALL_STS = 3;
    /** AroundViewBean parcel order after mMarkedSignalName, up to the byte array. */
    private static final String[] HEAD = { "gear", "avmDspv", "avmCalMd", "avmDsp", "avmDspSw", "avmSysSts", "avmRc" };
    /** AroundViewBean parcel order after mTouchInfo. */
    private static final String[] TAIL = { "bcmAvlbly", "rdaAvlbly", "frontRearSts", "sensorQuantityInfoInitial",
            "frtLeftObsShow", "frtMidLeftObsShow", "frtMidRightObsShow", "frtRightObsShow",
            "rearLeftObsShow", "rearMidLeftObsShow", "rearMidRightObsShow", "rearRightObsShow",
            "frtObsClosestDistance", "rearObsClosestDistance", "leftRearCarWarning", "rightRearCarWarning",
            "powerStatus" };

    private AroundViewProbe() {
    }

    static String read(Context app) {
        AtomicReference<IBinder> hub = new AtomicReference<>();
        CountDownLatch connected = new CountDownLatch(1);
        ServiceConnection connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                hub.set(binder);
                connected.countDown();
            }

            @Override public void onServiceDisconnected(ComponentName name) {
            }
        };
        Intent intent = new Intent(SERVICE).setComponent(new ComponentName(PACKAGE, SERVICE));
        boolean bound = false;
        try {
            bound = app.bindService(intent, connection, Context.BIND_AUTO_CREATE);
            if (!bound)
                return "aroundview: bindService refused (service absent or not exported)\n";
            if (!connected.await(3, TimeUnit.SECONDS))
                return "aroundview: bound, no connection in 3 s\n";
            IBinder service = getService(hub.get());
            if (service == null)
                return "aroundview: hub has no \"aroundview\" service\n";
            return "aroundview: " + getAroundViewAllSts(service) + "\n";
        } catch (Exception | LinkageError failure) {
            return "aroundview: " + failure.getClass().getSimpleName() + ": " + failure.getMessage() + "\n";
        } finally {
            if (bound)
                try {
                    app.unbindService(connection);
                } catch (IllegalArgumentException ignored) {
                    // Already unbound.
                }
        }
    }

    private static IBinder getService(IBinder hub) throws Exception {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(HUB);
            data.writeString("aroundview");
            hub.transact(HUB_GET_SERVICE, data, reply, 0);
            reply.readException();
            return reply.readStrongBinder();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static String getAroundViewAllSts(IBinder service) throws Exception {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(AROUND_VIEW);
            service.transact(GET_AROUND_VIEW_ALL_STS, data, reply, 0);
            reply.readException();
            if (reply.readInt() == 0)
                return "null bean";
            StringBuilder out = new StringBuilder("signal=").append(reply.readString());
            for (String name : HEAD)
                out.append(' ').append(name).append('=').append(reply.readInt());
            out.append(" exitClickable=").append(reply.readByte());
            byte[] touch = reply.createByteArray();
            out.append(" touchInfo=").append(touch == null ? "null" : touch.length + "B");
            for (String name : TAIL)
                out.append(' ').append(name).append('=').append(reply.readInt());
            return out.toString();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }
}
