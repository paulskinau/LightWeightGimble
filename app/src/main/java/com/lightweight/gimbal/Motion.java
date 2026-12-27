package com.lightweight.gimbal;

import android.os.Handler;
import android.os.SystemClock;

/**
 * Motion timelapse: goes to the start point, then creeps to the end point while recording. It
 * steers with speed commands, corrected by the angles the gimbal reports, so any length of move
 * is possible.
 */
final class Motion {
    interface Host {
        /** Pan and tilt in degrees, or null if the gimbal has not reported them lately. */
        double[] angles();
        void move(float pan, float tilt);
        boolean record();
        boolean recording();
        /** The run is over, finished or not: stop recording and say why. */
        void done(String message);
    }

    private static final int TICK_MS = 100;
    private static final float SEEK_SPEED = 20, RUN_SPEED = 30;
    private static final double GAIN = 1.5, ARRIVED = 0.6, LOST = 15;

    private enum State { IDLE, SEEK, SETTLE, RUN }

    private final Handler main;
    private final Host host;
    private State state = State.IDLE;
    private long since, length;
    private double[] from, to;

    Motion(Handler main, Host host) {
        this.main = main;
        this.host = host;
    }

    boolean running() { return state != State.IDLE; }

    void start(double[] from, double[] to, int seconds) {
        this.from = from.clone();
        this.to = to.clone();
        length = seconds * 1000L;
        enter(State.SEEK);
        main.post(tick);
    }

    void cancel(String why) {
        if (state != State.IDLE) end(why);
    }

    /** Degrees per second to close on a target that is itself moving at the given rate. */
    static float speed(double target, double actual, double rate, float limit) {
        return (float) Math.max(-limit, Math.min(limit, rate + GAIN * (target - actual)));
    }

    private void enter(State next) {
        state = next;
        since = SystemClock.elapsedRealtime();
    }

    private void end(String message) {
        state = State.IDLE;
        main.removeCallbacks(tick);
        host.move(0, 0);
        host.done(message);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (state == State.IDLE) return;
            double[] at = host.angles();
            if (at == null) {
                end("Lost the gimbal");
                return;
            }
            long passed = SystemClock.elapsedRealtime() - since;
            if (state == State.SEEK) {
                if (Math.abs(from[0] - at[0]) < ARRIVED && Math.abs(from[1] - at[1]) < ARRIVED) {
                    host.move(0, 0);
                    enter(State.SETTLE);
                } else if (passed > 30_000) {
                    end("Could not reach the start point. Is the gimbal awake?");
                    return;
                } else {
                    host.move(speed(from[0], at[0], 0, SEEK_SPEED), speed(from[1], at[1], 0, SEEK_SPEED));
                }
            } else if (state == State.SETTLE) {
                // Let it come to rest before the first frame, then give the camera a moment to start.
                if (passed > 1000 && !host.recording() && !host.record()) {
                    end("Could not start recording");
                    return;
                }
                if (passed > 2000) enter(State.RUN);
            } else {
                if (!host.recording()) {
                    end("Recording stopped");
                    return;
                }
                double part = Math.min(1, (double) passed / length);
                float[] move = new float[2];
                for (int i = 0; i < 2; i++) {
                    double target = from[i] + (to[i] - from[i]) * part;
                    if (Math.abs(target - at[i]) > LOST) {
                        end("The gimbal stopped following");
                        return;
                    }
                    double rate = part < 1 ? (to[i] - from[i]) * 1000 / length : 0;
                    move[i] = speed(target, at[i], rate, RUN_SPEED);
                }
                host.move(move[0], move[1]);
                if (passed > length + 1000) {
                    end("Motion timelapse saved");
                    return;
                }
            }
            main.postDelayed(this, TICK_MS);
        }
    };
}
