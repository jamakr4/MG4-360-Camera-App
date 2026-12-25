package com.drivehub.kamera.signal;

import com.drivehub.kamera.helper.vehiclesensors.CarServiceConnection;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;

/** OEM lamp subscription. Lifecycle and deliveries are serialized by the caller's executor. */
final class CarTurnSignalSource implements AutoCloseable {
    static final int PROPERTY = 0x21409326;
    private final CarServiceConnection connection;
    private final Executor dispatch;
    private final BiConsumer<Integer, Long> samples;
    private final LongSupplier clock;
    private final Runnable onFailure;
    private Object manager, listener;
    private Method getter, unregister;
    private int generation;
    private boolean callbackError;

    CarTurnSignalSource(CarServiceConnection connection, Executor dispatch,
                        BiConsumer<Integer, Long> samples, LongSupplier clock, Runnable onFailure) {
        this.connection = connection;
        this.dispatch = dispatch;
        this.samples = samples;
        this.clock = clock;
        this.onFailure = onFailure;
    }

    /** Checks connection health, without rereading the signal after a successful subscription. */
    boolean refresh() {
        try {
            if (callbackError) throw new IllegalStateException("Turn lamp callback error");
            if (!connection.ready()) {
                clearSubscription();
                return false;
            }
            if (manager != null) return true;
            Object lamp = connection.manager("lamp");
            if (lamp == null) throw new IllegalStateException("No CarLampManager");
            subscribe(lamp);
            // Register first, then seed the cached state even if the indicator was already on.
            long sampledAt = clock.getAsLong();
            Integer initial = validValue(getter.invoke(manager, Integer.class, PROPERTY));
            if (initial == null) throw new IllegalStateException("Turn lamp initial value unavailable");
            samples.accept(initial, sampledAt);
            connection.connected("lamp callback");
            return true;
        } catch (Exception | LinkageError failure) {
            clearSubscription();
            connection.failed(failure);
            return false;
        }
    }

    private void subscribe(Object lamp) throws Exception {
        Method register = null;
        for (Method candidate : lamp.getClass().getMethods()) {
            Class<?>[] parameters = candidate.getParameterTypes();
            if (candidate.getName().equals("registerCallback") && parameters.length == 1
                    && parameters[0].isInterface()) {
                register = candidate;
                break;
            }
        }
        if (register == null) throw new NoSuchMethodException("CarLampManager.registerCallback");
        Class<?> callbackType = register.getParameterTypes()[0];
        getter = lamp.getClass().getMethod("getGlobalProperty", Class.class, int.class);
        unregister = lamp.getClass().getMethod("unregisterCallback", callbackType);
        int token = ++generation;
        listener = Proxy.newProxyInstance(callbackType.getClassLoader(), new Class<?>[]{callbackType},
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        if (method.getName().equals("hashCode")) return System.identityHashCode(proxy);
                        if (method.getName().equals("equals")) return args != null && args.length == 1 && proxy == args[0];
                        return "MG4 turn lamp callback";
                    }
                    if (method.getName().equals("onChangeEvent") && args != null && args.length == 1) {
                        Integer value = decodeEvent(args[0]);
                        long sampledAt = clock.getAsLong();
                        if (value != null) dispatch.execute(() -> {
                            if (generation == token) samples.accept(value, sampledAt);
                        });
                    } else if (method.getName().equals("onErrorEvent") && args != null && args.length >= 1
                            && Integer.valueOf(PROPERTY).equals(args[0])) {
                        dispatch.execute(() -> {
                            if (generation != token) return;
                            callbackError = true;
                            onFailure.run();
                        });
                    }
                    return null;
                });
        manager = lamp;
        if (Boolean.FALSE.equals(register.invoke(manager, listener)))
            throw new IllegalStateException("Turn lamp subscription rejected");
    }

    /** One-shot refresh for OEM handoff recovery, never a periodic vehicle-signal read. */
    Integer readCurrent() {
        if (manager == null) return null;
        try {
            return validValue(getter.invoke(manager, Integer.class, PROPERTY));
        } catch (Exception | LinkageError ignored) {
            return null;
        }
    }

    private static Integer decodeEvent(Object event) {
        if (event == null) return null;
        try {
            if (!Integer.valueOf(PROPERTY).equals(event.getClass().getMethod("getPropertyId").invoke(event)))
                return null;
            try {
                if (!Integer.valueOf(0).equals(event.getClass().getMethod("getStatus").invoke(event))) return null;
            } catch (NoSuchMethodException legacy) { /* Older CarPropertyValue has no status. */ }
            return validValue(event.getClass().getMethod("getValue").invoke(event));
        } catch (Exception | LinkageError ignored) {
            return null;
        }
    }

    private static Integer validValue(Object value) {
        // Keep the existing hazard-light value (3) as well as OEM off/left/right.
        return value instanceof Integer && (Integer) value >= 0 && (Integer) value <= 3 ? (Integer) value : null;
    }

    String state() { return connection.state(); }

    private void clearSubscription() {
        ++generation;
        if (manager != null && listener != null && unregister != null) {
            try { unregister.invoke(manager, listener); }
            catch (Exception | LinkageError ignored) { }
        }
        manager = null;
        listener = null;
        getter = null;
        unregister = null;
        callbackError = false;
    }

    @Override public void close() {
        clearSubscription();
        connection.close();
    }
}
