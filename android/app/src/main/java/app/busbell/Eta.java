package app.busbell;

import java.util.ArrayDeque;

/**
 * Works out how long is left to the destination from a stream of location fixes.
 * Plain Java with no Android imports, so it can be tested on a computer.
 *
 * It leans early on purpose: ringing two minutes early is fine, missing the stop is not.
 */
class Eta {
    private static final double ROAD_FACTOR = 1.35;   // road distance compared with a straight line
    private static final double OFF_ROUTE_M = 1000;   // further than this from the route = not on it...
    private static final double OFF_ROUTE_BEND = 0.4; // ...unless stops are far apart and the road bends between them
    private static final double WINDOW_S = 300;       // measure pace over the last 5 minutes
    private static final double MIN_WINDOW_S = 60;    // need at least this much history to trust it

    private final double destLat, destLng;
    private final double[] path; // lat, lng, metres from start, repeated per stop; the last stop is the destination
    private final ArrayDeque<double[]> history = new ArrayDeque<>(); // {seconds, metres remaining}
    private double lastAlong = -1;
    private double anchorLat, anchorLng = Double.NaN, headLat, headLng; // direction of travel
    private boolean beenAway;

    boolean offRoute;
    boolean arrived; // came within 300 m of the destination after being further away
    double remainingM, straightM, speed, seconds;

    /** path may be empty, which means "just a place on the map". */
    Eta(double destLat, double destLng, double[] path) {
        this.destLat = destLat;
        this.destLng = destLng;
        this.path = path;
    }

    void update(double timeS, double lat, double lng, int hour) {
        straightM = metres(lat, lng, destLat, destLng);
        if (straightM > 600) beenAway = true;
        arrived = straightM < 300 && (beenAway || path.length < 6);
        noteHeading(lat, lng);
        double routeM = path.length >= 6 ? remainingOnRoute(lat, lng) : -1;
        boolean wasOffRoute = offRoute;
        offRoute = path.length >= 6 && routeM < 0;
        remainingM = routeM >= 0 ? routeM : straightM * ROAD_FACTOR;
        if (offRoute != wasOffRoute) history.clear(); // the two ways of measuring cannot be compared

        history.addLast(new double[] { timeS, remainingM });
        while (history.size() > 2 && timeS - history.peekFirst()[0] > WINDOW_S) history.removeFirst();

        double typical = (hour >= 7 && hour < 22 ? 18 : 26) / 3.6; // km/h to m/s, Bengaluru day and night
        double span = timeS - history.peekFirst()[0];
        speed = typical;
        if (span >= MIN_WINDOW_S) {
            double recent = Math.max(0, (history.peekFirst()[1] - remainingM) / span);
            // Moving faster than usual: believe it. Stuck in traffic: only half believe it, it may clear.
            speed = recent > typical ? recent : (recent + typical) / 2;
        }
        seconds = remainingM / speed;
    }

    /** Every 150 m or so, remember which way we are moving. */
    private void noteHeading(double lat, double lng) {
        if (!Double.isNaN(anchorLng) && metres(anchorLat, anchorLng, lat, lng) < 150) return;
        if (!Double.isNaN(anchorLng)) {
            headLat = lat - anchorLat;
            headLng = lng - anchorLng;
        }
        anchorLat = lat;
        anchorLng = lng;
    }

    /** Metres by road to the last stop on the path, or -1 when this position is not on the route. */
    private double remainingOnRoute(double lat, double lng) {
        double kLat = 111320, kLng = 111320 * Math.cos(Math.toRadians(lat));
        double bestCost = Double.MAX_VALUE, bestAlong = -1;
        for (int i = 0; i + 5 < path.length; i += 3) {
            double ax = (path[i + 1] - lng) * kLng, ay = (path[i] - lat) * kLat;
            double bx = (path[i + 4] - lng) * kLng, by = (path[i + 3] - lat) * kLat;
            double dx = bx - ax, dy = by - ay, len2 = dx * dx + dy * dy;
            double t = len2 == 0 ? 0 : Math.max(0, Math.min(1, -(ax * dx + ay * dy) / len2));
            double off = Math.hypot(ax + t * dx, ay + t * dy);
            double along = path[i + 2] + t * (path[i + 5] - path[i + 2]);
            // Loops and out-and-back routes pass the same spot twice. Prefer the match close to where we
            // last were, and avoid stretches where the bus would be driving the opposite way.
            double jump = lastAlong < 0 ? 0.01 * along : Math.min(250, 0.2 * Math.abs(along - lastAlong));
            boolean opposite = headLng * kLng * dx + headLat * kLat * dy < 0;
            double cost = off + jump + (opposite ? 300 : 0);
            boolean near = off < Math.max(OFF_ROUTE_M, OFF_ROUTE_BEND * (path[i + 5] - path[i + 2]));
            if (near && cost < bestCost) {
                bestCost = cost;
                bestAlong = along;
            }
        }
        lastAlong = bestAlong;
        return bestAlong < 0 ? -1 : path[path.length - 1] - bestAlong;
    }

    static double metres(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1), dLng = Math.toRadians(lng2 - lng1);
        double a = Math.pow(Math.sin(dLat / 2), 2)
            + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.pow(Math.sin(dLng / 2), 2);
        return 2 * 6371000 * Math.asin(Math.sqrt(a));
    }
}
