package com.drivehub.kamera.tow;

/** Camera-only override; Auto follows a fresh, read-only vehicle setting. */
public final class TowMode {
    public static final long MAX_AGE_MS = 3000;
    private TowMode() {}

    public enum Mode {
        ON("on"), OFF("off"), AUTO("auto");
        public final String id;
        Mode(String id) { this.id = id; }
        public static Mode fromId(String id) {
            for (Mode mode : values()) if (mode.id.equals(id)) return mode;
            return OFF;
        }
    }

    public enum State { UNKNOWN, OFF, ON }

    public static State decode(int value) {
        return value == 0 ? State.OFF : value == 1 ? State.ON : State.UNKNOWN;
    }

    public static final class Sample {
        public static final Sample EMPTY = new Sample(State.UNKNOWN, -1);
        public final State state;
        public final long readAtMs;
        public Sample(State state, long readAtMs) { this.state = state; this.readAtMs = readAtMs; }
        public State freshState(long nowMs) {
            long age = nowMs - readAtMs;
            return readAtMs >= 0 && age >= 0 && age <= MAX_AGE_MS ? state : State.UNKNOWN;
        }
    }

    public static boolean active(Mode mode, State vehicle) {
        return mode == Mode.ON || mode == Mode.AUTO && vehicle == State.ON;
    }
}
