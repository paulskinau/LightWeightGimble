package com.lightweight.gimbal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public class MetaTest {
    @Test
    public void degreesMinutesSeconds() {
        assertEquals("33/1,52/1,257880/10000", Geo.dms(-33.87383));
    }

    @Test
    public void videoLocation() {
        double[] p = Geo.parse("+37.4219-122.0840/");
        assertEquals(37.4219, p[0], 1e-9);
        assertEquals(-122.084, p[1], 1e-9);
        assertNull(Geo.parse(null));
    }

    @Test
    public void headingOfTheBackCamera() {
        // Phone upright with its back to the east.
        float[] r = { 0, 0, -1, -1, 0, 0, 0, 1, 0 };
        assertEquals(90, Geo.heading(r), 0.01);
    }

    private static byte[] box(String type, byte[]... parts) {
        int size = 8;
        for (byte[] p : parts) size += p.length;
        ByteBuffer b = ByteBuffer.allocate(size).putInt(size).put(type.getBytes(StandardCharsets.ISO_8859_1));
        for (byte[] p : parts) b.put(p);
        return b.array();
    }

    private static byte[] patch(long created, byte[]... boxes) throws IOException {
        File f = File.createTempFile("meta", ".mp4");
        f.deleteOnExit();
        try (RandomAccessFile file = new RandomAccessFile(f, "rw")) {
            for (byte[] b : boxes) file.write(b);
            assertTrue(Mp4Meta.write(file.getChannel(), file.getChannel(), "maker", "model", "app", created));
        }
        return Files.readAllBytes(f.toPath());
    }

    /** Offset of a top-level box, checking that the sizes add up to the whole file. */
    private static int find(byte[] file, String type) {
        ByteBuffer b = ByteBuffer.wrap(file);
        int found = -1, at = 0;
        while (at < file.length) {
            if (new String(file, at + 4, 4, StandardCharsets.ISO_8859_1).equals(type)) found = at;
            at += b.getInt(at);
        }
        assertEquals(file.length, at);
        return found;
    }

    @Test
    public void appendsNamesWhenMoovIsLastAndSetsTheDate() throws IOException {
        byte[] out = patch(1000, box("mdat", new byte[5]), box("moov", box("mvhd", new byte[100])));
        int moov = find(out, "moov");
        assertEquals(out.length - moov, ByteBuffer.wrap(out).getInt(moov));
        assertEquals(2_082_844_801, ByteBuffer.wrap(out).getInt(moov + 20));
        assertTrue(new String(out, StandardCharsets.UTF_8).contains("model"));
    }

    @Test
    public void usesThePaddingAfterMoov() throws IOException {
        byte[] moov = box("moov", box("udta", box("name", new byte[2])));
        byte[] mdat = box("mdat", new byte[5]);
        byte[] out = patch(0, moov, box("free", new byte[100]), mdat);
        assertEquals(moov.length + 108 + mdat.length, out.length);
        assertEquals(out.length - mdat.length, find(out, "mdat"));
        find(out, "free");
    }

    @Test
    public void videoSaysWhatMadeIt() throws IOException {
        File f = File.createTempFile("made", ".mp4");
        f.deleteOnExit();
        Files.write(f.toPath(), box("moov", box("mvhd", new byte[100])));
        try (RandomAccessFile file = new RandomAccessFile(f, "rw")) {
            assertNull(Mp4Meta.software(file.getChannel()));
            String name = "Gimbal Camera 0.2.9 (main 0123456789)";
            assertTrue(Mp4Meta.write(file.getChannel(), file.getChannel(), "make", "model", name, 0));
            assertEquals(name, Mp4Meta.software(file.getChannel()));
        }
    }

    @Test
    public void aTrimmedCopyKeepsWhoRecordedIt() {
        assertEquals("unknown; trimmed by new", Meta.trimmed(null, "new"));
        assertEquals("old; trimmed by new", Meta.trimmed("old", "new"));
        assertEquals("old; trimmed by newer", Meta.trimmed("old; trimmed by new", "newer"));
    }

    @Test
    public void theChangeLogCoversThisVersion() throws IOException {
        // Tests run in the app directory.
        String build = new String(Files.readAllBytes(new File("build.gradle").toPath()), StandardCharsets.UTF_8);
        String log = new String(Files.readAllBytes(new File("../CHANGELOG.md").toPath()), StandardCharsets.UTF_8);
        String release = build.split("def appVersion = '")[1].split("'")[0];
        assertEquals("the newest entry in CHANGELOG.md", release, log.split("\n## ")[1].split("\\s")[0]);
    }
}
