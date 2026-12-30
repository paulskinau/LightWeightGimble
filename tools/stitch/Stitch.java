package com.lightweight.gimbal;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * Stitches the source pictures a debug build kept (shots.txt and its JPEGs) on a PC, with the
 * app's own code. See docs/HARDWARE.md. Loading and the settings follow Camera.savePanorama().
 *
 * Arguments: the shots' folder, then either the picture to write, with optionally a calibration
 * to start from, or the word measure, to print the calibration those shots give.
 */
public class Stitch {
    private static final int PIECE = 2048, WIDEST = 6144;

    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        List<Pano.Frame> frames = new ArrayList<>();
        for (String line : Files.readAllLines(new File(dir, "shots.txt").toPath())) {
            frames.add(load(dir, line.split(" ")));
        }
        long started = System.currentTimeMillis();
        if (args[1].equals("measure")) {
            Align.Measured got = Align.measure(frames, () -> { });
            System.out.println(got.found == null ? got.fault : got.found.summary() + "\n" + got.found.write());
            return;
        }
        Calibration known = Calibration.read(args.length > 2 ? args[2] : null);
        Pano.Depth depth = Align.solve(frames, known, () -> { });
        System.out.println("lined up in " + (System.currentTimeMillis() - started) + " ms");
        for (int i = 0; i < frames.size(); i++) {
            Pano.Frame f = frames.get(i);
            double[] d = f.turned();
            System.out.printf("%2d turned %5.1f %5.1f %5.1f  focal x%.3f  gain %.2f %.2f %.2f%n", i,
                    Math.toDegrees(d[0]), Math.toDegrees(d[1]), Math.toDegrees(d[2]), f.focal / f.given,
                    f.gain[0], f.gain[1], f.gain[2]);
        }
        Pano.Result r = Pano.compose(frames, depth, WIDEST, true, () -> { });
        Pano.brighten(r.pixels);
        BufferedImage out = new BufferedImage(r.width, r.height, BufferedImage.TYPE_INT_RGB);
        out.setRGB(0, 0, r.width, r.height, r.pixels, 0, r.width);
        ImageIO.write(out, "jpg", new File(args[1]));
        System.out.println(r.width + "x" + r.height + " in " + (System.currentTimeMillis() - started) + " ms");
    }

    /** One line of shots.txt: file, pan, tilt, row, selfie, turn to upright, focal length. */
    private static Pano.Frame load(File dir, String[] s) throws Exception {
        BufferedImage in = ImageIO.read(new File(dir, s[0]));
        int full = Math.max(in.getWidth(), in.getHeight());
        double scale = Math.min(1, (double) PIECE / full);
        int w = (int) Math.round(in.getWidth() * scale), h = (int) Math.round(in.getHeight() * scale);
        int turn = Integer.parseInt(s[5]);
        int ow = turn % 180 == 0 ? w : h, oh = turn % 180 == 0 ? h : w;
        BufferedImage upright = new BufferedImage(ow, oh, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = upright.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.translate(ow / 2.0, oh / 2.0);
        g.rotate(Math.toRadians(turn));
        g.drawImage(in, -w / 2, -h / 2, w, h, null);
        g.dispose();
        boolean front = s[4].equals("1");
        double pan = Double.parseDouble(s[1]), tilt = Double.parseDouble(s[2]);
        // The selfie camera looks the other way, and so up where the phone tips down.
        Pano.Frame f = new Pano.Frame(upright.getRGB(0, 0, ow, oh, null, 0, ow), ow, oh,
                Double.parseDouble(s[6]) * Math.max(w, h) / full,
                Math.toRadians(front ? pan + 180 : pan), Math.toRadians(front ? -tilt : tilt));
        if (front) {
            f.camera = 1;
            f.weight = 0.02; // only to fill in what the main camera cannot see
        }
        return f;
    }
}
