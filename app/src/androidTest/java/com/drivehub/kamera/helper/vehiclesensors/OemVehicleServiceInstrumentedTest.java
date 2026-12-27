package com.drivehub.kamera.helper.vehiclesensors;

import com.drivehub.kamera.tow.TowMode;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Fake OEM binders only; verifies the wire contract without contacting a vehicle. */
@RunWith(AndroidJUnit4.class)
public class OemVehicleServiceInstrumentedTest {
    private static class Settings extends Binder {
        int value; boolean supported=true, denied;
        final List<Integer> calls=new ArrayList<>();
        Settings() { attachInterface(null,OemVehicleService.SETTINGS); }
        @Override protected boolean onTransact(int code,Parcel data,Parcel reply,int flags) {
            calls.add(code);data.enforceInterface(OemVehicleService.SETTINGS);
            assertEquals(0xb4,code);assertEquals(0,flags);assertEquals(0,data.dataAvail());
            if(!supported)return false;
            if(denied)reply.writeException(new SecurityException("not allowed"));
            else {reply.writeNoException();reply.writeInt(value);}
            return true;
        }
    }
    @Test public void hubSelectsVehicleSettingsAndOnlyReadsTheTowGetter() throws Exception {
        Settings settings=new Settings();
        Binder hub=new Binder() {
            { attachInterface(null,OemVehicleService.HUB); }
            @Override protected boolean onTransact(int code,Parcel data,Parcel reply,int flags) {
                assertEquals(1,code);assertEquals(0,flags);data.enforceInterface(OemVehicleService.HUB);
                assertEquals("vehiclesetting",data.readString());assertEquals(0,data.dataAvail());
                reply.writeNoException();reply.writeStrongBinder(settings);return true;
            }
        };
        IBinder service=OemVehicleService.service(hub,"vehiclesetting",OemVehicleService.SETTINGS);assertSame(settings,service);
        for(int value:new int[]{0,1,-1,2}) {
            settings.value=value;assertSame(TowMode.decode(value),TowMode.decode(OemVehicleService.readTowMode(service)));
        }
        assertEquals(4,settings.calls.size());
    }
    @Test public void unknownInterfacesAndUnsupportedTransactionsNeverEnableAuto() throws Exception {
        Binder wrong=new Binder();wrong.attachInterface(null,"wrong.interface");
        assertNull(OemVehicleService.service(wrong,"vehiclesetting",OemVehicleService.SETTINGS));
        assertSame(TowMode.State.UNKNOWN,TowMode.decode(OemVehicleService.readTowMode(wrong)));
        Settings settings=new Settings();settings.supported=false;
        assertSame(TowMode.State.UNKNOWN,TowMode.decode(OemVehicleService.readTowMode(settings)));
    }
    @Test public void oemSecurityFailureIsReportedToTheReader() throws Exception {
        Settings settings=new Settings();settings.denied=true;
        try { TowMode.decode(OemVehicleService.readTowMode(settings));fail("Expected permission failure"); }
        catch(SecurityException expected) { }
    }

    private static class Getter extends Binder {
        final String descriptor;
        final int transaction;
        int value;
        Getter(String descriptor, int transaction, int value) {
            this.descriptor = descriptor;
            this.transaction = transaction;
            this.value = value;
            attachInterface(null, descriptor);
        }

        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            data.enforceInterface(descriptor);
            assertEquals(transaction, code);
            assertEquals(0, flags);
            assertEquals(0, data.dataAvail());
            reply.writeNoException();
            reply.writeInt(value);
            return true;
        }
    }

    @Test public void eachStarUsesItsOwnAssignmentAndRequiresIgnitionOn() throws Exception {
        for (boolean right : new boolean[]{false, true}) {
            Getter keys = new Getter(OemVehicleService.SETTINGS, right ? 43 : 41, 4);
            Getter ignition = new Getter(OemVehicleService.CONDITION, 4, 2);
            Binder hub = new Binder() {
                { attachInterface(null, OemVehicleService.HUB); }
                @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
                    assertEquals(1, code);
                    data.enforceInterface(OemVehicleService.HUB);
                    String name = data.readString();
                    assertTrue("vehiclesetting".equals(name) || "vehiclecondition".equals(name));
                    reply.writeNoException();
                    reply.writeStrongBinder("vehiclesetting".equals(name) ? keys : ignition);
                    return true;
                }
            };
            assertTrue(OemVehicleService.cameraKeyEnabled(hub, right));
            ignition.value = 1;
            assertFalse(OemVehicleService.cameraKeyEnabled(hub, right));
            ignition.value = 2;
            keys.value = 3;
            assertFalse(OemVehicleService.cameraKeyEnabled(hub, right));
        }
    }
}
