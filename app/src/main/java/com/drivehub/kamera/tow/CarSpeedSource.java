package com.drivehub.kamera.tow;

import android.content.Context;
import android.os.SystemClock;
import com.drivehub.kamera.helper.vehiclesensors.CarServiceConnection;
import com.drivehub.kamera.helper.vehiclesensors.CarApiFactory;
import java.lang.reflect.*;
import java.util.function.LongSupplier;

/** Subscribe to SAIC's legacy Float sensor; retain modern CarPropertyManager as a fallback. */
final class CarSpeedSource implements PreciseSpeedReader.Source {
    private final CarServiceConnection connection;
    private final LongSupplier clock;
    private Object manager,listener;
    private Method getter,unregister;
    private boolean sensor,typed;
    private volatile int sensorGeneration;
    private volatile SpeedSample callback=SpeedSample.EMPTY;
    CarSpeedSource(Context context) {
        Context app=context.getApplicationContext();clock=SystemClock::elapsedRealtime;
        connection=new CarServiceConnection(()->CarApiFactory.create(app),clock);
    }
    CarSpeedSource(CarServiceConnection connection,LongSupplier clock){this.connection=connection;this.clock=clock;}
    @Override public SpeedSample read() {
        long started=clock.getAsLong();
        try {
            if(!connect())return SpeedSample.unavailable(connection.state(),started);
            if(sensor) {
                Object event=getter.invoke(manager,PreciseSpeedReader.PROPERTY);
                if(event!=null)return SpeedSample.decodeSensor(event,started).from("sensor");
                SpeedSample last=callback;
                if(last.readElapsedMs>0&&started>=last.readElapsedMs&&started-last.readElapsedMs<=SpeedSample.MAX_AGE_MS)return last.from("sensor callback");
                return SpeedSample.unavailable("sensor: waiting for speed event",started);
            }
            Object value=typed?getter.invoke(manager,Float.class,PreciseSpeedReader.PROPERTY,0):getter.invoke(manager,PreciseSpeedReader.PROPERTY,0);
            return SpeedSample.decode(value,typed,started).from("property");
        }catch(Exception|LinkageError failure){clearManager();connection.failed(failure);return SpeedSample.unavailable(connection.state(),started);}
    }
    private boolean connect() throws Exception {
        if(!connection.ready()){clearManager();return false;}
        if(manager!=null)return true;
        Exception legacyFailure=null;
        try {
            Object legacy=connection.manager("sensor");
            if(legacy!=null){subscribe(legacy);connection.connected("sensor");return true;}
        }catch(Exception failure){legacyFailure=failure;clearManager();}
        Object modern=connection.manager("property");
        if(modern==null){if(legacyFailure!=null)throw legacyFailure;throw new IllegalStateException("No sensor/property manager");}
        try{getter=modern.getClass().getMethod("getProperty",Class.class,int.class,int.class);typed=true;}
        catch(NoSuchMethodException oldOverload){getter=modern.getClass().getMethod("getProperty",int.class,int.class);typed=false;}
        manager=modern;sensor=false;connection.connected("property");return true;
    }
    private void subscribe(Object legacy) throws Exception {
        Method latest=legacy.getClass().getMethod("getLatestSensorEvent",int.class),register=null;
        for(Method method:legacy.getClass().getMethods()) {
            Class<?>[] p=method.getParameterTypes();
            if(method.getName().equals("registerListener")&&p.length==3&&p[0].isInterface()&&p[1]==int.class&&p[2]==int.class){register=method;break;}
        }
        if(register==null)throw new NoSuchMethodException("CarSensorManager.registerListener");
        Class<?> callbackType=register.getParameterTypes()[0];
        try{unregister=legacy.getClass().getMethod("unregisterListener",callbackType,int.class);}
        catch(NoSuchMethodException oneListener){unregister=legacy.getClass().getMethod("unregisterListener",callbackType);}
        int token=++sensorGeneration;
        listener=Proxy.newProxyInstance(callbackType.getClassLoader(),new Class<?>[]{callbackType},(proxy,method,args)->{
            if(method.getDeclaringClass()==Object.class){
                if(method.getName().equals("hashCode"))return System.identityHashCode(proxy);
                if(method.getName().equals("equals"))return args!=null&&args.length==1&&proxy==args[0];
                return "MG4 speed listener";
            }
            if(token==sensorGeneration&&method.getName().equals("onSensorChanged")&&args!=null&&args.length==1) {
                SpeedSample sample;
                try{sample=SpeedSample.decodeSensor(args[0],clock.getAsLong());}
                catch(Exception failure){sample=SpeedSample.unavailable("sensor decode: "+failure.getClass().getSimpleName(),clock.getAsLong());}
                if(token==sensorGeneration)callback=sample;
            }
            return null;
        });
        manager=legacy;sensor=true;getter=latest;
        Object accepted=register.invoke(manager,listener,PreciseSpeedReader.PROPERTY,1);
        if(Boolean.FALSE.equals(accepted))throw new IllegalStateException("Legacy speed sensor not supported");
    }
    private void clearManager() {
        ++sensorGeneration;callback=SpeedSample.EMPTY;
        if(manager!=null&&listener!=null&&unregister!=null)try {
            if(unregister.getParameterTypes().length==2)unregister.invoke(manager,listener,PreciseSpeedReader.PROPERTY);
            else unregister.invoke(manager,listener);
        }catch(Exception|LinkageError ignored){}
        manager=null;listener=null;getter=null;unregister=null;sensor=false;
    }
    @Override public void close(){clearManager();connection.close();}
}
