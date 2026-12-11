package com.drivehub.kamera.parking;

/**
 * Tries each front PDC route in turn and keeps the first that answers, so one car session
 * tells which route this head unit serves without a new build. A route that stays silent
 * for SWITCH_AFTER reads (2 s at 100 ms) hands over to the next; the chain wraps around.
 */
final class FrontSourceChain implements PdcReader.FrontSource {
    static final int SWITCH_AFTER = 20;
    private final PdcReader.FrontSource[] routes;
    private final String[] names;
    private int active, misses;
    private boolean answered;

    FrontSourceChain(String[] names, PdcReader.FrontSource... routes) {
        if (names.length != routes.length || routes.length == 0)
            throw new IllegalArgumentException("One name per route");
        this.routes = routes;
        this.names = names;
    }

    @Override public int[] read() {
        int[] values = routes[active].read();
        if (values != null) {
            misses = 0;
            answered = true;
            return values;
        }
        // Once a route has answered, a short gap is not a reason to leave it.
        if (++misses >= SWITCH_AFTER * (answered ? 5 : 1)) {
            routes[active].close();
            active = (active + 1) % routes.length;
            misses = 0;
            answered = false;
        }
        return null;
    }

    String activeName() {
        return names[active];
    }

    @Override public String diagnostic() {
        return "front via " + names[active] + (answered ? " (answering)" : " (trying)") + ": "
                + routes[active].diagnostic();
    }

    /** Releases every route but remembers the one that answered, for the next manoeuvre. */
    @Override public void close() {
        for (PdcReader.FrontSource route : routes)
            route.close();
        misses = 0;
    }
}
