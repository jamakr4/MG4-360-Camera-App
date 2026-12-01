package com.drivehub.kamera.ambient;

/** Serial worker. Every change is compared with a fresh provider read, including own echoes. */
final class DisplayOutput {
    interface Settings {
        int raw();
        int mode();
        boolean manual();
        boolean brightness(int raw);
    }

    final Settings settings;
    int raw = -1, mode = -1;
    String status = "";
    boolean external;
    private int pendingRaw = -1, pendingMode = -1;

    DisplayOutput(Settings settings) { this.settings = settings; }

    boolean refresh() {
        try {
            int nextMode = settings.mode(), nextRaw = settings.raw();
            if (nextRaw < 0 || nextRaw > 255 || nextMode < 0) {
                status = "settings unavailable";
                return false;
            }
            if ((mode >= 0 && mode != nextMode && nextMode != pendingMode) ||
                    (raw >= 0 && raw != nextRaw && nextRaw != pendingRaw)) external = true;
            mode = nextMode;
            raw = nextRaw;
            pendingRaw = pendingMode = -1;
            return true;
        } catch (RuntimeException error) {
            status = error.getClass().getSimpleName();
            return false;
        }
    }

    boolean write(int target) {
        return write(target, false);
    }

    boolean write(int target, boolean force) {
        if (!refresh() || external) return false;
        if (!force && mode == 0 && raw == target) return true;
        boolean accepted = true;
        String failure = "";
        try {
            if (mode != 0) {
                pendingMode = 0;
                accepted = settings.manual();
            }
            if (accepted && (force || raw != target)) {
                pendingRaw = target;
                accepted = settings.brightness(target);
            }
        } catch (RuntimeException error) {
            accepted = false;
            failure = error.getClass().getSimpleName();
        }
        boolean read = refresh();
        boolean confirmed = read && accepted && !external && mode == 0 && raw == target;
        status = confirmed ? "" : "write unconfirmed " + failure;
        return confirmed;
    }
}
