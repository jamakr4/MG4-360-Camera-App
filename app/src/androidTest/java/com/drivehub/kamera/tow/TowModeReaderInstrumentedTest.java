package com.drivehub.kamera.tow;

import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class TowModeReaderInstrumentedTest {
    private static void ui(Runnable action) { InstrumentationRegistry.getInstrumentation().runOnMainSync(action); }
    private static void await(BooleanSupplier condition) {
        long deadline=SystemClock.elapsedRealtime()+5000;
        while(!condition.getAsBoolean()&&SystemClock.elapsedRealtime()<deadline)SystemClock.sleep(20);
        assertTrue("Timed out waiting for reader state",condition.getAsBoolean());
    }
    @Test public void failedReadFallsBackAndNextPollRecovers() {
        AtomicLong clock=new AtomicLong(100);
        AtomicReference<TowMode.State> state=new AtomicReference<>(TowMode.State.UNKNOWN);
        AtomicInteger calls=new AtomicInteger(),closes=new AtomicInteger();
        TowModeReader.Source source=new TowModeReader.Source() {
            @Override public void connect() { assertTrue(android.os.Looper.myLooper()==android.os.Looper.getMainLooper()); }
            @Override public TowMode.State read() {
                assertFalse(android.os.Looper.myLooper()==android.os.Looper.getMainLooper());
                if(calls.incrementAndGet()==2)throw new SecurityException("fixture");
                return TowMode.State.ON;
            }
            @Override public void close() { closes.incrementAndGet(); }
        };
        TowModeReader reader=new TowModeReader(source,state::set,clock::get);
        try {
            ui(reader::start);await(()->state.get()==TowMode.State.ON);
            clock.set(1100);await(()->state.get()==TowMode.State.UNKNOWN&&calls.get()>=2);
            clock.set(2100);await(()->state.get()==TowMode.State.ON&&calls.get()>=3);
            ui(reader::stop);assertSame(TowMode.State.UNKNOWN,state.get());assertEquals(1,closes.get());
        } finally { ui(reader::close); }
    }
    @Test public void watchdogExpiresBlockedReadAndStopDiscardsItsLateResult() throws Exception {
        AtomicLong clock=new AtomicLong(100);
        AtomicReference<TowMode.State> state=new AtomicReference<>(TowMode.State.UNKNOWN);
        CountDownLatch blocked=new CountDownLatch(1),release=new CountDownLatch(1),finished=new CountDownLatch(1);
        AtomicInteger calls=new AtomicInteger();
        TowModeReader.Source source=new TowModeReader.Source() {
            @Override public void connect() { }
            @Override public TowMode.State read() throws Exception {
                if(calls.incrementAndGet()>1) {
                    blocked.countDown();assertTrue(release.await(5,TimeUnit.SECONDS));finished.countDown();
                }
                return TowMode.State.ON;
            }
            @Override public void close() { }
        };
        TowModeReader reader=new TowModeReader(source,state::set,clock::get);
        try {
            ui(reader::start);await(()->state.get()==TowMode.State.ON);
            clock.set(1100);assertTrue(blocked.await(2,TimeUnit.SECONDS));
            clock.set(4101);await(()->state.get()==TowMode.State.UNKNOWN);
            ui(reader::stop);release.countDown();assertTrue(finished.await(2,TimeUnit.SECONDS));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertSame(TowMode.State.UNKNOWN,state.get());
        } finally { release.countDown();ui(reader::close); }
    }

    @Test public void expiryListenerCanStopPollingBeforeAnotherReadStarts() {
        AtomicLong clock=new AtomicLong(100);
        AtomicInteger connects=new AtomicInteger(),closes=new AtomicInteger();
        AtomicReference<TowModeReader> owner=new AtomicReference<>();
        AtomicReference<TowMode.State> state=new AtomicReference<>(TowMode.State.UNKNOWN);
        TowModeReader.Source source=new TowModeReader.Source() {
            @Override public void connect() { connects.incrementAndGet(); }
            @Override public TowMode.State read() { return TowMode.State.ON; }
            @Override public void close() { closes.incrementAndGet(); }
        };
        TowModeReader reader=new TowModeReader(source,value->{
            state.set(value);if(value==TowMode.State.UNKNOWN)owner.get().stop();
        },clock::get);
        owner.set(reader);
        try {
            ui(reader::start);await(()->state.get()==TowMode.State.ON);
            clock.set(4101);await(()->closes.get()==1);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertEquals(1,connects.get());assertSame(TowMode.State.UNKNOWN,state.get());
        } finally { ui(reader::close); }
    }
}
