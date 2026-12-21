package com.drivehub.kamera.tow;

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
public class OemTowModeSourceInstrumentedTest {
    private static class Settings extends Binder {
        int value; boolean supported=true, denied;
        final List<Integer> calls=new ArrayList<>();
        Settings() { attachInterface(null,OemTowModeSource.SETTINGS); }
        @Override protected boolean onTransact(int code,Parcel data,Parcel reply,int flags) {
            calls.add(code);data.enforceInterface(OemTowModeSource.SETTINGS);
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
            { attachInterface(null,OemTowModeSource.HUB); }
            @Override protected boolean onTransact(int code,Parcel data,Parcel reply,int flags) {
                assertEquals(1,code);assertEquals(0,flags);data.enforceInterface(OemTowModeSource.HUB);
                assertEquals("vehiclesetting",data.readString());assertEquals(0,data.dataAvail());
                reply.writeNoException();reply.writeStrongBinder(settings);return true;
            }
        };
        IBinder service=OemTowModeSource.vehicleSettings(hub);assertSame(settings,service);
        for(int value:new int[]{0,1,-1,2}) {
            settings.value=value;assertSame(TowMode.decode(value),OemTowModeSource.readSetting(service));
        }
        assertEquals(4,settings.calls.size());
    }
    @Test public void unknownInterfacesAndUnsupportedTransactionsNeverEnableAuto() throws Exception {
        Binder wrong=new Binder();wrong.attachInterface(null,"wrong.interface");
        assertNull(OemTowModeSource.vehicleSettings(wrong));
        assertSame(TowMode.State.UNKNOWN,OemTowModeSource.readSetting(wrong));
        Settings settings=new Settings();settings.supported=false;
        assertSame(TowMode.State.UNKNOWN,OemTowModeSource.readSetting(settings));
    }
    @Test public void oemSecurityFailureIsReportedToTheReader() throws Exception {
        Settings settings=new Settings();settings.denied=true;
        try { OemTowModeSource.readSetting(settings);fail("Expected permission failure"); }
        catch(SecurityException expected) { }
    }
}
