package com.drivehub.kamera.parking;

import com.drivehub.kamera.rivela.CarFrame;
import com.drivehub.kamera.rivela.PdcBars;
import java.util.Collections;
import java.util.List;

/** Shared Rivela animation. */
public class PdcGeometry {
    private final PdcBars.LevelToCm distances;
    private final boolean liveTable;

    public PdcGeometry() {
        distances = PdcDistanceTable::cmForLevel;
        liveTable = true;
    }

    public PdcGeometry(PdcBars.LevelToCm distances) {
        this.distances = java.util.Objects.requireNonNull(distances);
        liveTable = false;
    }

    private volatile PdcSnapshot snapshot = PdcSnapshot.EMPTY;
    private volatile boolean enabled = true;
    private PdcSnapshot applied;
    private PdcBars.Anim animation = new PdcBars.Anim();
    private PdcSnapshot appliedFront;
    private PdcBars.Anim frontAnimation = new PdcBars.Anim(true);
    private long last, lastFront;

    public synchronized void set(PdcSnapshot snapshot) {
        if (enabled) this.snapshot = snapshot;
    }

    /** Stops every PDC projection/animation path and drops cached or late sensor values. */
    public synchronized void setEnabled(boolean enabled) {
        if (this.enabled == enabled) return;
        this.enabled = enabled;
        snapshot = PdcSnapshot.EMPTY;
        applied = null;
        animation = new PdcBars.Anim();
        last = 0;
    }

    public boolean isEnabled() { return enabled; }

    public PdcSnapshot snapshot() {
        return enabled ? snapshot : PdcSnapshot.EMPTY;
    }

    public boolean hasEstimatedPositions(long nowMs) {
        PdcSnapshot s = snapshot();
        if (!liveTable || !s.fresh(nowMs))
            return false;
        int[] levels = s.spatialLevels();
        int nearest = PdcDistanceTable.nearestLevel(levels);
        for (int level : levels)
            if (PdcDistanceTable.cmForLevel(level) > 0 && (s.closestCm < 0 || level > nearest))
                return true;
        return false;
    }

    public synchronized List<PdcBars.Bar> bars(CarFrame car, long nowMs) {
        if (!enabled) return Collections.emptyList();
        PdcSnapshot s = snapshot;
        if (!s.fresh(nowMs)) {
            applied = null;
            animation = new PdcBars.Anim();
            last = 0;
            return Collections.emptyList();
        }
        if (s != applied) {
            animation.set(s.spatialLevels(), s.closestCm, distances);
            applied = s;
        }
        last = Math.max(last, nowMs);
        return animation.bars(car, last, 1f);
    }

    /** Front bumper bars; the rear camera overlay never asks for these. */
    public synchronized List<PdcBars.Bar> frontBars(CarFrame car, long nowMs) {
        PdcSnapshot s = snapshot;
        if (!s.fresh(nowMs) || !s.hasFrontSectors()) {
            appliedFront = null;
            frontAnimation = new PdcBars.Anim(true);
            lastFront = 0;
            return Collections.emptyList();
        }
        if (s != appliedFront) {
            frontAnimation.set(s.frontSpatialLevels(), s.frontClosestCm, distances);
            appliedFront = s;
        }
        lastFront = Math.max(lastFront, nowMs);
        return frontAnimation.bars(car, lastFront, 1f);
    }
}
