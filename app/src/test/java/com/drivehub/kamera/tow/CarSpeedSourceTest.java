package com.drivehub.kamera.tow;
import com.drivehub.kamera.helper.vehiclesensors.CarServiceConnection;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import static org.junit.Assert.*;
public class CarSpeedSourceTest {
    public static class Event {public int sensorType=0x11600207;public float[] floatValues={-.13f};public long timestamp=100_000_000;}
    public interface Listener {void onSensorChanged(Event event);}
    public static class Sensor {
        public Event event=new Event();public Listener listener;public int unregisters;
        public boolean registerListener(Listener l,int id,int rate){assertEquals(0x11600207,id);listener=l;return true;}
        public void unregisterListener(Listener l,int id){unregisters++;listener=null;}
        public Event getLatestSensorEvent(int id){return event;}
    }
    public static class Value {
        public Float getValue(){return -.07f;} public int getStatus(){return 0;} public long getTimestamp(){return 100_000_000;}
    }
    public static class Property {public Object getProperty(Class<?> type,int id,int area){assertEquals(Float.class,type);assertEquals(0x11600207,id);return new Value();}}
    public static class Car {
        public boolean connected;public Sensor sensor;public Object property;
        public boolean isConnected(){return connected;}public boolean isConnecting(){return !connected;}
        public void connect(){}public void disconnect(){connected=false;}
        public Object getCarManager(String name){return name.equals("sensor")?sensor:property;}
    }
    @Test public void signedCreepSurvivesLegacySubscriptionAndOldCallbacksCannotRestoreAfterClose() {
        AtomicLong clock=new AtomicLong(100);Car car=new Car();car.connected=true;car.sensor=new Sensor();
        CarSpeedSource source=new CarSpeedSource(new CarServiceConnection(()->car,clock::get),clock::get);
        assertEquals(-.13f,source.read().metresPerSecond,0);assertTrue(source.read().fresh(100));
        Listener old=car.sensor.listener;source.close();assertEquals(1,car.sensor.unregisters);
        old.onSensorChanged(new Event());car.connected=true;car.sensor.event=null;
        assertFalse(source.read().available);source.close();
    }
    @Test public void modernFallbackKeepsFloatUnitsAndTimestamp() {
        Car car=new Car();car.connected=true;car.property=new Property();
        CarSpeedSource source=new CarSpeedSource(new CarServiceConnection(()->car,()->100L),()->100L);
        SpeedSample sample=source.read();assertEquals(-.07f,sample.metresPerSecond,0);assertTrue(sample.fresh(100));source.close();
    }
    @Test public void permissionFailureCannotBecomeZeroSpeed() {
        Car car=new Car();car.connected=true;car.property=new Property(){@Override public Object getProperty(Class<?> t,int id,int a){throw new SecurityException("CAR_SPEED denied");}};
        CarSpeedSource source=new CarSpeedSource(new CarServiceConnection(()->car,()->100L),()->100L);
        SpeedSample sample=source.read();assertFalse(sample.available);assertTrue(Float.isNaN(sample.metresPerSecond));assertTrue(sample.state.contains("SecurityException"));source.close();
    }
}
