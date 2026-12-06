package com.drivehub.kamera.tow;

/** PERF_VEHICLE_SPEED is a signed Float in m/s, including neutral rolling. */
public final class SpeedSample {
    public static final long MAX_AGE_MS=500;
    public static final SpeedSample EMPTY=unavailable("unavailable",0);
    public final float metresPerSecond;
    public final long readElapsedMs,sensorTimestampNs;
    public final boolean available;
    public final String state;
    private SpeedSample(float v,boolean available,long read,long sensor,String state) {
        metresPerSecond=v;this.available=available;readElapsedMs=read;sensorTimestampNs=sensor;this.state=state;
    }
    public static SpeedSample value(float v,int status,long now,long stamp) {
        return new SpeedSample(v,status==0&&Float.isFinite(v)&&Math.abs(v)<=85,now,stamp,"status="+status);
    }
    public static SpeedSample unavailable(String reason,long now){return new SpeedSample(Float.NaN,false,now,0,reason);}
    public SpeedSample from(String source){return new SpeedSample(metresPerSecond,available,readElapsedMs,sensorTimestampNs,source+": "+state);}
    public boolean fresh(long now) {
        long sensorMs=sensorTimestampNs/1_000_000;
        return available&&now>=readElapsedMs&&now-readElapsedMs<=MAX_AGE_MS&&sensorMs>0
                &&now>=sensorMs&&now-sensorMs<=MAX_AGE_MS;
    }
    public static SpeedSample decodeSensor(Object event,long now)throws ReflectiveOperationException {
        if(event==null)return unavailable("no speed event",now);
        Class<?> t=event.getClass();
        if(!Integer.valueOf(PreciseSpeedReader.PROPERTY).equals(t.getField("sensorType").get(event)))return unavailable("wrong speed sensor",now);
        Object raw=t.getField("floatValues").get(event);
        if(!(raw instanceof float[])||((float[])raw).length==0)return unavailable("missing Float speed",now);
        return value(((float[])raw)[0],0,now,((Number)t.getField("timestamp").get(event)).longValue());
    }
    public static SpeedSample decode(Object event,boolean typed,long now)throws ReflectiveOperationException {
        if(event==null)return unavailable("no speed property",now);
        Class<?> t=event.getClass();Object raw=t.getMethod("getValue").invoke(event);
        if(!(raw instanceof Float))return unavailable("expected Float m/s",now);
        return value((Float)raw,((Number)t.getMethod("getStatus").invoke(event)).intValue(),now,
                ((Number)t.getMethod("getTimestamp").invoke(event)).longValue());
    }
}
