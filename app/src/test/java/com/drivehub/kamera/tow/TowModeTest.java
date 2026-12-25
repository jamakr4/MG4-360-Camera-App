package com.drivehub.kamera.tow;

import org.junit.Test;
import static org.junit.Assert.*;

public class TowModeTest {
    @Test public void manualOverridesAndAutoFollowOnlyKnownOn() {
        for(TowMode.State state:TowMode.State.values()) {
            assertTrue(TowMode.active(TowMode.Mode.ON,state));
            assertFalse(TowMode.active(TowMode.Mode.OFF,state));
            assertEquals(state==TowMode.State.ON,TowMode.active(TowMode.Mode.AUTO,state));
        }
    }
    @Test public void savedModesAndVehicleValuesHaveSafeDefaults() {
        for(TowMode.Mode mode:TowMode.Mode.values())assertSame(mode,TowMode.Mode.fromId(mode.id));
        for(String invalid:new String[]{null,"","ON","unexpected"})assertSame(TowMode.Mode.OFF,TowMode.Mode.fromId(invalid));
        assertSame(TowMode.State.OFF,TowMode.decode(0));assertSame(TowMode.State.ON,TowMode.decode(1));
        for(int invalid:new int[]{-1,2,3,Integer.MAX_VALUE})assertSame(TowMode.State.UNKNOWN,TowMode.decode(invalid));
    }
    @Test public void stalledOrFutureReadNeverKeepsAutoOn() {
        TowMode.Sample sample=new TowMode.Sample(TowMode.State.ON,100);
        assertSame(TowMode.State.ON,sample.freshState(100));
        assertSame(TowMode.State.ON,sample.freshState(3100));
        for(long now:new long[]{99,3101,10000})assertSame(TowMode.State.UNKNOWN,sample.freshState(now));
        assertSame(TowMode.State.UNKNOWN,TowMode.Sample.EMPTY.freshState(0));
    }
}
