package com.lightweight.gimbal;

import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

/**
 * Takes the stills for a 360 photo: recentres, then pans from one side of the gimbal's reach to
 * the other, stopping for each picture. The lens's own width covers most of what the gimbal cannot
 * turn, and the selfie camera the rest.
 */
final class Panorama {
    interface Host {
        /** {pan, tilt, time of the report}, or null if the gimbal has not reported lately. */
        double[] angles();
        /** Speed commands, in degrees per second. */
        void move(float pan, float tilt);
        /** Turns to this many degrees right of straight ahead, keeping the tilt. */
        void pan(double degrees, int ms);
        /** Turns, and tilts to this many degrees above level, on the same side of level. */
        void aim(double degrees, double up, int ms);
        void recenter();
        /** Switches camera if need be. True once that camera is ready. */
        boolean camera(boolean front);
        /** Holds or frees exposure and white balance. */
        void lock(boolean on);
        /** How a still must be turned to stand upright, and its focal length in pixels. */
        int turn();
        double focal();
        /** Takes a still; the JPEG, or null if that failed, comes back on the main thread. */
        void shoot(Consumer<byte[]> result);
        void progress(int shot, int of);
        /** The run is over. The shots are null unless all were taken. */
        void done(List<Shot> shots, String message);
    }

    static final class Shot {
        /** Set to null once decoded, to free the memory. */
        byte[] jpeg;
        /** Degrees from straight ahead, right and up. */
        final double pan, tilt;
        /** Which sweep it belongs to, from the bottom. */
        final int row;
        /** Taken by the selfie camera, which looks the other way. */
        final boolean front;
        final int turn;
        final double focal;

        Shot(byte[] jpeg, double pan, double tilt, int row, boolean front, int turn, double focal) {
            this.front = front;
            this.turn = turn;
            this.focal = focal;
            this.jpeg = jpeg;
            this.pan = pan;
            this.tilt = tilt;
            this.row = row;
        }
    }

    private static final int TICK_MS = 100;
    // How far the gimbal pans depends on how far it is tilted: {degrees above level, left end, right
    // end}, a degree or so inside where it stopped when asked to go further (measured 2026-12-29,
    // docs/HARDWARE.md). It tilts about 40 up and 45 down.
    private static final double[][] REACH = { { -44, -137, 108 }, { -3, -123, 124 }, { 36, -102, 143 } };
    private static final double SPAN = 247, CLOSE = 3;          // SPAN: the widest of those
    private static final double HALF_WAY = 170;                 // with room for where it thinks it is
    // The level row aims just below level, so that reaching it never means crossing level.
    static final double[] ROWS = { -44, -3, 39 };
    // The selfie camera's view is narrow, about 46 degrees on this phone whatever it says, so two
    // positions, near enough to overlap each other and the main pictures.
    static final double[] SELFIE = { -18, 18 };

    /** Where the two selfie pictures of a row are taken from, for a camera measured this wide. */
    static double[] selfiePans(double view) {
        if (view <= 0) return SELFIE; // not measured
        double aside = Math.max(12, Math.min(22, view * 0.39)); // 18 for 46 degrees
        return new double[] { -aside, aside };
    }

    private static final float CROSSING = 20;                   // degrees per second
    private static final int FIRST_MS = 2000, STEP_MS = 1000;   // time given to each move
    private static final int METER_MS = 1500;                   // for a camera to judge the light

    private enum State { IDLE, SWITCH, BACK, CROSS, TURN, SHOOT }

    private final Handler main;
    private final Host host;
    private State state = State.IDLE;
    private final List<Shot> shots = new ArrayList<>();
    private double[][] targets;                                 // pan angles, for each row
    private double[] aside = SELFIE;                            // and for the selfie camera's
    private int each;                                           // how many in a row
    private double from;
    private boolean all;
    private long since, ready;
    private int run, index, tries, backs, turnMs;

    Panorama(Handler main, Host host) {
        this.main = main;
        this.host = host;
    }

    boolean running() { return state != State.IDLE; }

    /**
     * Pan angles to stop at, in degrees from straight ahead, for a lens this many degrees wide
     * tilted this far above level: evenly from one end of the gimbal's reach there to the other.
     */
    static double[] plan(double hfov, double up) {
        double[] end = reach(up);
        return spread(hfov, end[0], end[1]);
    }

    /**
     * The same for a single strip, going as far to each side as the shorter side does. It is then
     * centred on straight ahead and never meets itself behind, where it cannot be cut in one piece.
     */
    static double[] strip(double hfov, double up) {
        double[] end = reach(up);
        double far = Math.min(-end[0], end[1]);
        return spread(hfov, -far, far);
    }

    private static double[] spread(double hfov, double from, double to) {
        double[] out = new double[(int) Math.ceil(SPAN / (hfov * 0.65)) + 1];
        for (int i = 0; i < out.length; i++) out[i] = from + (to - from) * i / (out.length - 1);
        return out;
    }

    /** The two ends of the pan, tilted this many degrees above level. */
    static double[] reach(double up) {
        int i = 0;
        while (i < REACH.length - 2 && up > REACH[i + 1][0]) i++;
        double[] a = REACH[i], b = REACH[i + 1];
        double part = Math.max(0, Math.min(1, (up - a[0]) / (b[0] - a[0])));
        return new double[] { a[1] + (b[1] - a[1]) * part, a[2] + (b[2] - a[2]) * part };
    }

    /**
     * @param hfov how wide the picture is, in degrees
     * @param everything rows looking down, level and up; otherwise one row at the present tilt
     * @param selfieView degrees across what the selfie camera sees, or 0 if that was not measured
     */
    void start(double hfov, boolean everything, double selfieView) {
        double[] at = host.angles();
        if (at == null) return;
        run++;
        all = everything;
        targets = new double[everything ? ROWS.length : 1][];
        for (int r = 0; r < targets.length; r++) {
            targets[r] = everything ? plan(hfov, ROWS[r]) : strip(hfov, Angle.level(at[1]));
        }
        each = targets[0].length;
        aside = selfiePans(selfieView);
        from = at[0];
        shots.clear();
        index = 0;
        tries = 0;
        backs = 0;
        Log.i("Gimbal", "Panorama of " + count() + " shots, view " + Math.round(hfov) + " tilt " + at[1]);
        host.progress(0, count());
        turn(FIRST_MS);
        main.postDelayed(tick, TICK_MS);
    }

    // With everything: the three rows, then three more from the selfie camera, facing forward,
    // which sees the strip behind that the gimbal cannot turn far enough to show the main one.
    private int count() { return all ? (each + SELFIE.length) * ROWS.length : each; }

    private boolean selfie() { return all && index >= each * ROWS.length; }

    private int row() {
        return selfie() ? ROWS.length + (index - each * ROWS.length) / SELFIE.length : index / each;
    }

    /** Degrees above level to tilt to. The selfie rows run from the top, where the others ended. */
    private double up() {
        return ROWS[selfie() ? ROWS.length - 1 - (row() - ROWS.length) : row()];
    }

    /** Each row runs the opposite way to the one before, to save going back. */
    private double panTarget() {
        double[] across = selfie() ? aside : targets[row()];
        int i = (selfie() ? index - each * ROWS.length : index) % across.length;
        return across[row() % 2 == 0 ? i : across.length - 1 - i];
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
        host.move(0, 0);
        host.camera(false);
        if (all) host.recenter();     // face forward and level again
        else host.pan(0, FIRST_MS);   // face forward, leaving the tilt as it was aimed
        shots.clear();
        host.done(result, message);
    }

    /** Sends the gimbal to the current target, first crossing level by speed if it has to. */
    private void turn(int ms) {
        double[] at = host.angles();
        turnMs = ms;
        if (all && at != null && Math.abs(Angle.wrap(at[1])) > 90 && Angle.level(at[1]) * up() <= 0) {
            // Panned beyond the reach of speed commands (about 95 degrees), the gimbal ignores
            // them altogether, tilt included: face forward first.
            if (Math.abs(at[0]) > 45) {
                faceForward();
            } else {
                host.move(0, up() > 0 ? CROSSING : -CROSSING);
                enter(State.CROSS);
            }
            return;
        }
        // Asked for a place more than half a turn away, it goes the other way, into its end stop.
        if (at != null && Math.abs(panTarget() - at[0]) > HALF_WAY) {
            faceForward();
            return;
        }
        backs = 0;
        if (all) host.aim(panTarget(), up(), ms);
        else host.pan(panTarget(), ms);
        enter(State.TURN);
    }

    /** Sends the pan to straight ahead, then carries on from there. */
    private void faceForward() {
        if (++backs > 3) {
            end(null, "The gimbal did not turn. Is it awake?");
            return;
        }
        host.pan(0, FIRST_MS);
        enter(State.BACK);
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
            if (state == State.SWITCH) {
                if (host.camera(true)) {
                    if (ready == 0) ready = now;
                    if (now - ready >= METER_MS) {
                        host.lock(true);
                        turn(FIRST_MS);
                    }
                } else if (now - since > 8_000) {
                    end(null, "The selfie camera did not start");
                    return;
                }
            } else if (state == State.BACK) {
                if (at[2] > since + FIRST_MS + 300) turn(FIRST_MS);
            } else if (state == State.CROSS) {
                if (Angle.level(at[1]) * Math.signum(up()) > 2) {
                    host.move(0, 0);
                    turn(FIRST_MS);
                } else if (now - since > 8_000) {
                    end(null, "The gimbal did not tilt");
                    return;
                }
            } else if (state == State.TURN) {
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
        double off = Math.abs(panTarget() - at[0]);
        double short_ = all ? Math.abs(up() - Angle.level(at[1])) : 0;
        Shot last = shots.isEmpty() ? null : shots.get(shots.size() - 1);
        if (index == 0 && off > CLOSE && Math.abs(at[0] - from) < 5) {
            end(null, "The gimbal did not turn. Is it awake?");
        } else if ((off > CLOSE || short_ > 2 * CLOSE) && tries++ < 2) {
            turn(STEP_MS);
        } else if (last != null && last.row == row() && Math.abs(at[0] - last.pan) < 5) {
            next(); // it can go no further, and this picture has been taken
        } else {
            shoot(at[0], Angle.level(at[1]));
        }
    }

    private void shoot(double pan, double up) {
        enter(State.SHOOT);
        int mine = run, row = row(), turn = host.turn();
        boolean front = selfie();
        double focal = host.focal();
        host.shoot(jpeg -> {
            if (mine != run || state != State.SHOOT) return;
            if (jpeg == null) {
                end(null, "Photo failed");
                return;
            }
            Log.i("Gimbal", "Panorama shot " + index + " at " + pan + "," + up);
            shots.add(new Shot(jpeg, pan, up, row, front, turn, focal));
            next();
        });
    }

    private void next() {
        host.progress(++index, count());
        if (index == count()) {
            List<Shot> done = new ArrayList<>(shots);
            done.sort(Comparator.<Shot>comparingInt(s -> s.row).thenComparingDouble(s -> s.pan));
            end(done, "Stitching the 360 photo");
        } else {
            tries = 0;
            if (all && index == each * ROWS.length) {
                host.lock(false); // the other camera takes its own white balance
                ready = 0;
                enter(State.SWITCH);
            } else {
                turn(selfie() || index % each == 0 ? FIRST_MS : STEP_MS);
            }
        }
    }
}
