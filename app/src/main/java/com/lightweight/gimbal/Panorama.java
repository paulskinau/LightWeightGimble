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
        void move(float pan, float tilt);
        void recenter();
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
    private static final float MAX_SPEED = 40;
    // The gimbal pans from about -161 to +172 degrees.
    private static final double REACH = 320, ARRIVED = 1, CLOSE = 2;

    private enum State { IDLE, RECENTRE, SEEK, SETTLE, SHOOT }

    private final Handler main;
    private final Host host;
    private State state = State.IDLE;
    private final List<Shot> shots = new ArrayList<>();
    private double[] targets;
    private double centre, tilt, report, lastPan;
    private final double[] estimate = new double[2];
    private final float[] sent = new float[2];
    private long since, ticked;
    private int run, index, stalls, tries;
    private boolean stuck, moved;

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
        tilt = at[1];
        shots.clear();
        index = 0;
        moved = false;
        Log.i("Gimbal", "Panorama of " + targets.length + " shots, view " + Math.round(hfov) + " tilt " + tilt);
        host.recenter();
        enter(State.RECENTRE);
        host.progress(0, targets.length);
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
        send(0, 0);
        host.recenter();
        shots.clear();
        host.done(result, message);
    }

    private void send(float pan, float up) {
        sent[0] = pan;
        sent[1] = up;
        host.move(pan, up);
    }

    private void seek() {
        report = -1;
        stalls = 0;
        stuck = false;
        lastPan = Double.NaN;
        sent[0] = sent[1] = 0;
        ticked = SystemClock.elapsedRealtime();
        enter(State.SEEK);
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
            long passed = now - since;
            if (state == State.RECENTRE) {
                // Wait for a report made after it has had time to get there.
                if (at[2] > since + 2500) {
                    centre = at[0];
                    tries = 0;
                    seek();
                }
            } else if (state == State.SEEK) {
                if (!seekTick(at, now)) return;
            } else if (state == State.SETTLE) {
                // The picture needs the angle it was really taken at, so wait for a report at rest.
                if (at[2] > since + 500) {
                    double off = Math.abs(centre + targets[index] - at[0]);
                    moved |= Math.abs(at[0] - centre) > 5;
                    if (!moved) {
                        end(null, "The gimbal did not turn. Is it awake?");
                        return;
                    }
                    if (!stuck && (off > CLOSE || Math.abs(tilt - at[1]) > CLOSE) && tries++ < 3) seek();
                    else shoot(at[0] - centre, Angle.level(at[1]));
                }
            } else if (passed > 10_000) {
                end(null, "The camera did not answer");
                return;
            }
            if (state != State.IDLE) main.postDelayed(this, TICK_MS);
        }
    };

    /** Steers towards the current target. False if the run ended. */
    private boolean seekTick(double[] at, long now) {
        boolean fresh = at[2] != report;
        estimate[0] = fresh ? at[0] : estimate[0] + sent[0] * (now - ticked) / 1000.0;
        estimate[1] = fresh ? at[1] : estimate[1] + sent[1] * (now - ticked) / 1000.0;
        report = at[2];
        ticked = now;
        double pan = centre + targets[index];
        if (fresh) {
            // Not turning although told to: it has reached the end of its travel.
            stalls = Math.abs(sent[0]) > 5 && Math.abs(at[0] - lastPan) < 1 ? stalls + 1 : 0;
            lastPan = at[0];
        }
        stuck = stalls >= 2;
        if (stuck || (Math.abs(pan - estimate[0]) < ARRIVED && Math.abs(tilt - estimate[1]) < ARRIVED)) {
            send(0, 0);
            enter(State.SETTLE);
        } else if (now - since > 30_000) {
            end(null, "The gimbal did not reach the next picture");
            return false;
        } else {
            send(Motion.speed(pan, estimate[0], 0, MAX_SPEED), Motion.speed(tilt, estimate[1], 0, MAX_SPEED));
        }
        return true;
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
            host.progress(++index, targets.length);
            if (index == targets.length) {
                end(new ArrayList<>(shots), "Stitching the 360 photo");
            } else {
                tries = 0;
                seek();
            }
        });
    }
}
