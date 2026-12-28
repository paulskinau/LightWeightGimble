package com.lightweight.gimbal;

import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Takes the stills for a 360 photo: recentres, then pans from one side of the gimbal's reach to
 * the other, stopping for each picture. The lens's own width covers what the gimbal cannot turn.
 */
final class Panorama {
    interface Host {
        /** {pan, tilt, time of the report}, or null if the gimbal has not reported lately. */
        double[] angles();
        /** Turns to this many degrees right of straight ahead, keeping the tilt. */
        void pan(double degrees, int ms);
        /** Takes a still; the JPEG, or null if that failed, comes back on the main thread. */
        void shoot(Consumer<byte[]> result);
        void progress(int shot, int of);
        /** The run is over. The shots are null unless all were taken. */
        void done(List<Shot> shots, String message);
    }

    static final class Shot {
        final byte[] jpeg;
        /** Degrees from straight ahead, right and up. */
        final double pan, tilt;

        Shot(byte[] jpeg, double pan, double tilt) {
            this.jpeg = jpeg;
            this.pan = pan;
            this.tilt = tilt;
        }
    }

    private static final int TICK_MS = 100;
    // Asked to go further, the gimbal stops at about 123 degrees each way (measured 2026-12-28).
    private static final double REACH = 240, CLOSE = 3;
    private static final int FIRST_MS = 2000, STEP_MS = 1000;   // time given to each turn

    private enum State { IDLE, TURN, SHOOT }

    private final Handler main;
    private final Host host;
    private State state = State.IDLE;
    private final List<Shot> shots = new ArrayList<>();
    private double[] targets;
    private double from;
    private long since;
    private int run, index, tries, turnMs;

    Panorama(Handler main, Host host) {
        this.main = main;
        this.host = host;
    }

    boolean running() { return state != State.IDLE; }

    /** Pan angles to stop at, in degrees from straight ahead, for a lens this many degrees wide. */
    static double[] plan(double hfov) {
        double span = Math.min(REACH, 360 - hfov + Math.max(15, hfov / 4));
        int n = (int) Math.ceil(span / (hfov * 0.65)) + 1;
        double[] out = new double[n];
        for (int i = 0; i < n; i++) out[i] = -span / 2 + span * i / (n - 1);
        return out;
    }

    /** @param hfov how wide the picture is, in degrees */
    void start(double hfov) {
        double[] at = host.angles();
        if (at == null) return;
        run++;
        targets = plan(hfov);
        from = at[0];
        shots.clear();
        index = 0;
        tries = 0;
        Log.i("Gimbal", "Panorama of " + targets.length + " shots, view " + Math.round(hfov) + " tilt " + at[1]);
        host.progress(0, targets.length);
        turn(FIRST_MS);
        main.postDelayed(tick, TICK_MS);
    }

    void cancel(String why) {
        if (state != State.IDLE) end(null, why);
    }

    private void enter(State next) {
        state = next;
        since = SystemClock.elapsedRealtime();
    }

    private void end(List<Shot> result, String message) {
        Log.i("Gimbal", "Panorama ended: " + message);
        state = State.IDLE;
        run++;
        main.removeCallbacks(tick);
        host.pan(0, FIRST_MS); // face forward again, leaving the tilt as it was
        shots.clear();
        host.done(result, message);
    }

    /** Sends the gimbal to the current target. It holds the tilt by itself. */
    private void turn(int ms) {
        turnMs = ms;
        host.pan(targets[index], ms);
        enter(State.TURN);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (state == State.IDLE) return;
            double[] at = host.angles();
            if (at == null) {
                end(null, "Lost the gimbal");
                return;
            }
            long now = SystemClock.elapsedRealtime();
            if (state == State.TURN) {
                // The picture needs the angle it was really taken at, so wait for a report at rest.
                if (at[2] > since + turnMs + 300) arrived(at);
            } else if (now - since > 10_000) {
                end(null, "The camera did not answer");
                return;
            }
            if (state != State.IDLE) main.postDelayed(this, TICK_MS);
        }
    };

    private void arrived(double[] at) {
        double off = Math.abs(targets[index] - at[0]);
        if (index == 0 && off > CLOSE && Math.abs(at[0] - from) < 5) {
            end(null, "The gimbal did not turn. Is it awake?");
        } else if (off > CLOSE && tries++ < 2) {
            turn(STEP_MS);
        } else if (!shots.isEmpty() && Math.abs(at[0] - shots.get(shots.size() - 1).pan) < 5) {
            next(); // it can go no further, and this picture has been taken
        } else {
            shoot(at[0], Angle.level(at[1]));
        }
    }

    private void shoot(double pan, double up) {
        enter(State.SHOOT);
        int mine = run;
        host.shoot(jpeg -> {
            if (mine != run || state != State.SHOOT) return;
            if (jpeg == null) {
                end(null, "Photo failed");
                return;
            }
            Log.i("Gimbal", "Panorama shot " + index + " at " + pan + "," + up);
            shots.add(new Shot(jpeg, pan, up));
            next();
        });
    }

    private void next() {
        host.progress(++index, targets.length);
        if (index == targets.length) {
            end(new ArrayList<>(shots), "Stitching the 360 photo");
        } else {
            tries = 0;
            turn(STEP_MS);
        }
    }
}
