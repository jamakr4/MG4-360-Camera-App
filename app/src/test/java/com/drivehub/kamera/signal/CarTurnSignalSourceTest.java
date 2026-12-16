package com.drivehub.kamera.signal;

import com.drivehub.kamera.helper.vehiclesensors.CarServiceConnection;
import org.junit.Test;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.Assert.*;

public class CarTurnSignalSourceTest {
    public interface Callback {
        void onChangeEvent(Event event);
        void onErrorEvent(int property, int area);
    }

    public static final class Event {
        final int property, status;
        final Object value;
        Event(int property, Object value, int status) {
            this.property = property;
            this.value = value;
            this.status = status;
        }
        public int getPropertyId() { return property; }
        public int getStatus() { return status; }
        public Object getValue() { return value; }
    }

    public static final class Lamp {
        final Set<Callback> callbacks = new HashSet<>();
        int reads, registrations, unregistrations;
        Object current = 1;
        boolean denyRead;
        public void registerCallback(Callback callback) {
            registrations++;
            assertTrue(callback.equals(callback));
            assertFalse(callback.equals(new Object()));
            assertNotNull(callback.toString());
            callbacks.add(callback); // OEM stores listeners in an ArraySet, requiring hashCode/equals.
        }
        public void unregisterCallback(Callback callback) {
            unregistrations++;
            callbacks.remove(callback);
        }
        public Object getGlobalProperty(Class<?> type, int property) {
            assertEquals(Integer.class, type);
            assertEquals(CarTurnSignalSource.PROPERTY, property);
            assertFalse("Subscribe before reading the initial value", callbacks.isEmpty());
            reads++;
            if (denyRead) throw new SecurityException("not allowed");
            return current;
        }
        Callback callback() { return callbacks.iterator().next(); }
    }

    public static final class Car {
        final Lamp lamp = new Lamp();
        boolean connected, connecting;
        int connects, disconnects, managerRequests;
        public boolean isConnected() { return connected; }
        public boolean isConnecting() { return connecting; }
        public void connect() { connects++; connecting = true; }
        public void disconnect() { disconnects++; connected = connecting = false; }
        public Object getCarManager(String name) {
            assertTrue("No manager access before asynchronous connection completes", connected);
            assertEquals("lamp", name);
            managerRequests++;
            return lamp;
        }
    }

    private final AtomicLong now = new AtomicLong(100);
    private final Car car = new Car();
    private final ArrayDeque<Runnable> deliveries = new ArrayDeque<>();
    private final List<Integer> values = new ArrayList<>();
    private final List<Long> timestamps = new ArrayList<>();
    private final AtomicInteger failures = new AtomicInteger();
    private final CarTurnSignalSource source = new CarTurnSignalSource(
            new CarServiceConnection(() -> car, now::get), deliveries::add,
            (value, timestamp) -> { values.add(value); timestamps.add(timestamp); },
            now::get, failures::incrementAndGet);

    private void connect() {
        assertFalse(source.refresh());
        car.connected = true;
        car.connecting = false;
        assertTrue(source.refresh());
    }
    private void deliver() { while (!deliveries.isEmpty()) deliveries.remove().run(); }
    private void emit(Object value) { car.lamp.callback().onChangeEvent(new Event(CarTurnSignalSource.PROPERTY, value, 0)); }

    @Test public void waitsForConnectionThenSeedsAnAlreadyActiveSignalWithoutPeriodicReads() {
        assertFalse(source.refresh());
        assertEquals(1, car.connects);
        assertEquals(0, car.managerRequests);
        car.connected = true;
        assertTrue(source.refresh());
        assertEquals(Arrays.asList(1), values);
        for (int i = 0; i < 10; i++) {
            now.addAndGet(2000);
            assertTrue(source.refresh());
        }
        assertEquals(1, car.lamp.registrations);
        assertEquals(1, car.lamp.reads);
        source.close();
        assertTrue(car.lamp.callbacks.isEmpty());
        assertEquals(1, car.disconnects);
    }

    @Test public void callbacksDeliverRightOffAndHazardsOnTheExecutorWithOriginalSampleTime() {
        connect();
        now.set(200);
        emit(2);
        emit(0);
        emit(3);
        assertEquals(Arrays.asList(1), values);
        now.set(300);
        deliver();
        assertEquals(Arrays.asList(1, 2, 0, 3), values);
        assertEquals(Arrays.asList(100L, 200L, 200L, 200L), timestamps);
        assertEquals(1, car.lamp.reads);
    }

    @Test public void ignoresOtherPropertiesUnavailableAndMalformedEvents() {
        connect();
        Callback callback = car.lamp.callback();
        callback.onChangeEvent(new Event(42, 2, 0));
        callback.onChangeEvent(new Event(CarTurnSignalSource.PROPERTY, 2, 1));
        callback.onChangeEvent(null);
        emit("2");
        emit(null);
        emit(-1);
        emit(4);
        callback.onErrorEvent(42, 0);
        deliver();
        assertEquals(Arrays.asList(1), values);
        assertEquals(0, failures.get());
        assertTrue(source.refresh());
    }

    @Test public void disconnectDropsOldEventsAndReconnectReadsTheCurrentSignalOnce() {
        connect();
        Callback old = car.lamp.callback();
        emit(2); // Queued event must not survive a lost connection.
        car.connected = false;
        assertFalse(source.refresh());
        assertTrue(car.lamp.callbacks.isEmpty());
        car.connected = true;
        car.lamp.current = 0;
        assertTrue(source.refresh());
        old.onChangeEvent(new Event(CarTurnSignalSource.PROPERTY, 1, 0));
        deliver();
        assertEquals(Arrays.asList(1, 0), values);
        assertEquals(2, car.lamp.reads);
        assertEquals(2, car.lamp.registrations);
    }

    @Test public void lampErrorRequestsFallbackAndBacksOffBeforeReconnecting() {
        connect();
        car.lamp.callback().onErrorEvent(CarTurnSignalSource.PROPERTY, 0);
        deliver();
        assertEquals(1, failures.get());
        assertFalse(source.refresh());
        assertEquals(1, car.disconnects);
        assertTrue(car.lamp.callbacks.isEmpty());
        now.set(2099);
        assertFalse(source.refresh());
        assertEquals(1, car.connects);
        now.set(2100);
        assertFalse(source.refresh());
        assertEquals(2, car.connects);
        car.connected = true;
        assertTrue(source.refresh());
        assertEquals(2, car.lamp.reads);
    }

    @Test public void deniedInitialReadCleansUpAndLeavesFallbackAvailable() {
        car.connected = true;
        car.lamp.denyRead = true;
        assertFalse(source.refresh());
        assertTrue(car.lamp.callbacks.isEmpty());
        assertTrue(values.isEmpty());
        assertTrue(source.state().contains("SecurityException"));
        assertEquals(1, car.disconnects);
    }

    @Test public void closeRejectsAlreadyQueuedAndLateCallbacks() {
        connect();
        Callback old = car.lamp.callback();
        emit(2);
        source.close();
        old.onChangeEvent(new Event(CarTurnSignalSource.PROPERTY, 0, 0));
        old.onErrorEvent(CarTurnSignalSource.PROPERTY, 0);
        deliver();
        assertEquals(Arrays.asList(1), values);
        assertEquals(0, failures.get());
    }

    @Test public void oemHandoffCanRequestAFreshOneShotRead() {
        connect();
        car.lamp.current = 2;
        assertEquals(Integer.valueOf(2), source.readCurrent());
        assertTrue(source.refresh());
        assertEquals(2, car.lamp.reads);
        assertEquals(1, car.lamp.registrations);
    }
}
