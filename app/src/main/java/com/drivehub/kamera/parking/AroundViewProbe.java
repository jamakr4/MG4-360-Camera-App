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
 * Reads AroundViewBean from the OEM around-view hub, the way SAIC's own
 * com.saicmotor.sdk.aroundview SDK does (bind, IHubService.getService("aroundview"),
 * IAroundViewService.getAroundViewAllSts). Raw transactions, read-only: only
 * transaction 3 (the getter) is ever sent; the set* transactions 4-9 are not.
 */
final class AroundViewProbe {
    static final String PACKAGE = "com.saicmotor.service.aroundview";
    static final String SERVICE = "com.saicmotor.service.aroundview.AroundViewService";
    private static final String HUB = "com.saicmotor.sdk.aroundview.IHubService";
    private static final String AROUND_VIEW = "com.saicmotor.sdk.aroundview.IAroundViewService";
    private static final int HUB_GET_SERVICE = 1, GET_AROUND_VIEW_ALL_STS = 3;
    /** AroundViewBean parcel order after mMarkedSignalName, up to the byte array. */
    private static final String[] HEAD = { "gear", "avmDspv", "avmCalMd", "avmDsp", "avmDspSw", "avmSysSts", "avmRc" };
    /** AroundViewBean parcel order after mTouchInfo. */
    static final String[] TAIL = { "bcmAvlbly", "rdaAvlbly", "frontRearSts", "sensorQuantityInfoInitial",
            "frtLeftObsShow", "frtMidLeftObsShow", "frtMidRightObsShow", "frtRightObsShow",
            "rearLeftObsShow", "rearMidLeftObsShow", "rearMidRightObsShow", "rearRightObsShow",
            "frtObsClosestDistance", "rearObsClosestDistance", "leftRearCarWarning", "rightRearCarWarning",
            "powerStatus" };
    /** Index in TAIL of the first front sector and of the front closest distance. */
    static final int TAIL_FRONT = 4, TAIL_FRONT_CLOSEST = 12;

    private AroundViewProbe() {
    }

    static Intent intent() {
        return new Intent(SERVICE).setComponent(new ComponentName(PACKAGE, SERVICE));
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
        boolean bound = false;
        try {
            bound = app.bindService(intent(), connection, Context.BIND_AUTO_CREATE);
            if (!bound)
                return "aroundview: bindService refused (service absent or not exported)\n";
            if (!connected.await(3, TimeUnit.SECONDS))
                return "aroundview: bound, no connection in 3 s\n";
            IBinder service = getService(hub.get());
            String apa = "apasys: " + apa(hub.get()) + "\n";
            if (service == null)
                return "aroundview: hub has no \"aroundview\" service\n" + apa;
            return "aroundview: " + describe(service) + "\n" + apa;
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

    static IBinder getService(IBinder hub) throws Exception {
        return getService(hub, "aroundview");
    }

    /**
     * The APA service's parking-slot getters (IApaStsService, remoteuiservice firmware): whether this
     * car measures a slot itself. Getters only; the set* and listener transactions are never sent.
     */
    static String apa(IBinder hub) {
        try {
            IBinder service = getService(hub, "apasys");
            if (service == null)
                return "hub has no \"apasys\" service";
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < APA_GETTERS.length; i++) {
                Parcel data = Parcel.obtain(), reply = Parcel.obtain();
                try {
                    data.writeInterfaceToken(APA);
                    service.transact(APA_CODES[i], data, reply, 0);
                    reply.readException();
                    int value = reply.readInt();
                    if (i == APA_SPACE_LENGTH)
                        spaceLength = value;
                    out.append(i == 0 ? "" : " ").append(APA_GETTERS[i]).append('=').append(value);
                } catch (Exception failure) {
                    out.append(i == 0 ? "" : " ").append(APA_GETTERS[i]).append('=')
                            .append(failure.getClass().getSimpleName());
                } finally {
                    data.recycle();
                    reply.recycle();
                }
            }
            return out.toString();
        } catch (Exception | LinkageError failure) {
            return failure.getClass().getSimpleName() + ": " + failure.getMessage();
        }
    }

    private static final String APA = "com.saicmotor.sdk.aroundview.IApaStsService";
    private static final int APA_SPACE_LENGTH = 3;
    private static volatile int spaceLength = -1;

    /**
     * The slot length the car's APA reported at the last survey, in mm, or -1. shortcut: the unit is
     * unverified; a raw value in the range of a parking slot in cm (3-15 m) is taken as cm. Check it
     * against a measured slot in the next OEM export, and drop this if the car never reports one.
     */
    static int apaSlotMm() {
        int raw = spaceLength;
        return raw >= 300 && raw <= 1500 ? raw * 10 : -1;
    }
    static final String[] APA_GETTERS = { "apaSts", "parkingInfoDsp", "progressBar", "spaceLength", "spaceX",
            "spaceY", "spaceAzimuth", "parkingDirection", "inOrOut" };
    /** IApaStsService.Stub transaction ids of those getters. */
    static final int[] APA_CODES = { 8, 10, 7, 12, 13, 14, 17, 16, 15 };

    static IBinder getService(IBinder hub, String name) throws Exception {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(HUB);
            data.writeString(name);
            hub.transact(HUB_GET_SERVICE, data, reply, 0);
            reply.readException();
            return reply.readStrongBinder();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** The TAIL integers of one bean, or null when the service returns no bean. */
    static int[] tail(IBinder service) throws Exception {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(AROUND_VIEW);
            service.transact(GET_AROUND_VIEW_ALL_STS, data, reply, 0);
            reply.readException();
            if (reply.readInt() == 0)
                return null;
            reply.readString();
            for (int i = 0; i < HEAD.length; i++)
                reply.readInt();
            reply.readByte();
            reply.createByteArray();
            int[] tail = new int[TAIL.length];
            for (int i = 0; i < tail.length; i++)
                tail[i] = reply.readInt();
            return tail;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static String describe(IBinder service) throws Exception {
        int[] tail = tail(service);
        if (tail == null)
            return "null bean";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < TAIL.length; i++)
            out.append(i == 0 ? "" : " ").append(TAIL[i]).append('=').append(tail[i]);
        return out.toString();
    }
}
