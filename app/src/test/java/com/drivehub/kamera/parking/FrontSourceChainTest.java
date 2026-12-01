package com.drivehub.kamera.parking;

import static org.junit.Assert.*;

import java.util.HashMap;
import java.util.Map;
import org.junit.Test;

public class FrontSourceChainTest {
    static final class Route implements PdcReader.FrontSource {
        int[] answer;
        int reads, closes;
        @Override public int[] read() { reads++; return answer; }
        @Override public void close() { closes++; }
        @Override public String diagnostic() { return "fake"; }
    }

    @Test public void silentRoutesHandOverAndTheAnsweringOneIsKeptAcrossManoeuvres() {
        Route car = new Route(), hub = new Route(), props = new Route();
        hub.answer = new int[] { 1, 2, 3, 4, 50 };
        FrontSourceChain chain = new FrontSourceChain(new String[] { "car", "aroundview", "props" }, car, hub, props);
        for (int i = 0; i < FrontSourceChain.SWITCH_AFTER; i++)
            assertNull(chain.read());
        assertEquals("aroundview", chain.activeName());
        assertArrayEquals(hub.answer, chain.read());
        chain.close();
        assertArrayEquals(hub.answer, chain.read());
        assertEquals("aroundview", chain.activeName());
        assertEquals(FrontSourceChain.SWITCH_AFTER, car.reads);
        assertEquals(0, props.reads);
    }

    @Test public void anAnsweringRouteSurvivesAShortGap() {
        Route car = new Route(), hub = new Route();
        car.answer = new int[] { 0, 0, 0, 0, -1 };
        FrontSourceChain chain = new FrontSourceChain(new String[] { "car", "aroundview" }, car, hub);
        assertNotNull(chain.read());
        car.answer = null;
        for (int i = 0; i < FrontSourceChain.SWITCH_AFTER * 2; i++)
            chain.read();
        assertEquals("car", chain.activeName());
    }

    @Test public void propertyRouteReadsMirroredRearNamesAndIgnoresAbsentOnes() {
        Map<String, String> props = new HashMap<>();
        PropertyFrontSource source = new PropertyFrontSource(props::get);
        assertNull(source.read());
        props.put(PropertyFrontSource.SECTORS, "[1,0,3,9]");
        props.put(PropertyFrontSource.CLOSEST_CM, "35");
        assertArrayEquals(new int[] { 1, 0, 3, 9, 35 }, source.read());
    }
}
