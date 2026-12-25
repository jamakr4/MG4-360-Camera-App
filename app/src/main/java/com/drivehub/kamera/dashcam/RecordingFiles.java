package com.drivehub.kamera.dashcam;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** File policy independent of Android, shared by rotation and failure cleanup. */
final class RecordingFiles {
    private RecordingFiles() {}

    /** 2025-01-01 UTC. The head unit boots on 2019-01-01 and often records before its clock syncs. */
    static final long MIN_PLAUSIBLE_MS = 1735689600000L;

    /**
     * The time a new clip or event is named after. Retention deletes the smallest names first, so an
     * unsynced clock (2019) would make the newest footage go first: name it just after the last one.
     * shortcut: clips of an unsynced stretch all show the last known time, 1 ms apart; dating them would
     * need elapsedRealtime persisted per boot.
     */
    static long nameTime(long nowMs, long lastNamedMs) {
        return nowMs >= MIN_PLAUSIBLE_MS ? nowMs : lastNamedMs + 1;
    }

    static boolean isLoopClip(String name) {
        return name.matches("[0-9]{12,17}(_[FRXY])?\\.mp4");
    }

    static java.util.List<File> deletionCandidates(File[] files, int keep, java.util.Set<String> protectedBases) {
        java.util.Map<String, java.util.List<File>> groups = new java.util.TreeMap<>();
        if (files == null) return new java.util.ArrayList<>();
        for (File file : files) {
            if (!file.isFile() || !isLoopClip(file.getName()) || ReviewFileAccess.isProtected(file)) continue;
            String base = file.getName().replaceFirst("(_[FRXY])?\\.mp4$", "");
            groups.computeIfAbsent(base, ignored -> new java.util.ArrayList<>()).add(file);
        }
        int excess = Math.max(0, groups.size() - Math.max(0, keep));
        java.util.List<File> result = new java.util.ArrayList<>();
        for (java.util.Map.Entry<String, java.util.List<File>> group : groups.entrySet()) {
            if (excess == 0) break;
            if (protectedBases.contains(group.getKey())) continue;
            result.addAll(group.getValue());
            excess--;
        }
        return result;
    }

    // Adapted from Tommasov/MG4_Dashcam 1.4.3: release FAT chains before unlink.
    // If truncate/fsync fails, retain the directory entry for diagnosis/retry.
    static boolean deleteFreeingSpace(File file) throws IOException {
        synchronized (ReviewFileAccess.LOCK) {
            if (ReviewFileAccess.isProtected(file)) return false;
            if (!file.isFile()) return false;
            if (file.length() > 0) {
                try (FileOutputStream out = new FileOutputStream(file)) {
                    out.getFD().sync();
                }
            }
            return file.delete();
        }
    }
}
