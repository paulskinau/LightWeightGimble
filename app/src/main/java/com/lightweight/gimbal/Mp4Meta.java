package com.lightweight.gimbal;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;

/**
 * Adds what Android's recorder cannot write to a finished MP4: the phone's make and model and the
 * app's name, and optionally the date it was filmed. The picture and sound are not touched.
 */
final class Mp4Meta {
    private static final long EPOCH_1904 = 2_082_844_800L;

    /** The name of the app that wrote the file, as written by write(), or null. */
    static String software(FileChannel in) throws IOException {
        long end = in.size();
        for (long at = 0; at + 8 <= end; ) {
            ByteBuffer head = read(in, at, 8);
            long size = head.getInt(0) & 0xffffffffL;
            if (size == 1) size = read(in, at + 8, 8).getLong(0);
            if (size < 8) return null;
            if (head.getInt(4) == code("moov")) return find(read(in, at, (int) size), 8, (int) size);
            at += size;
        }
        return null;
    }

    private static String find(ByteBuffer box, int from, int to) {
        for (int p = from; p + 8 <= to; ) {
            int size = box.getInt(p), type = box.getInt(p + 4);
            if (size < 8 || p + size > to) return null;
            if (type == code("udta")) {
                String found = find(box, p + 8, p + size);
                if (found != null) return found;
            } else if (type == code("\u00a9swr") && size >= 12) {
                int length = Math.min(box.getShort(p + 8) & 0xffff, size - 12);
                return new String(box.array(), p + 12, length, StandardCharsets.UTF_8);
            }
            p += size;
        }
        return null;
    }

    /**
     * @param in and out channels on the same file
     * @param created when it was filmed, in ms since 1970, or 0 to leave the dates alone
     * @return false if there was no room for the names
     */
    static boolean write(FileChannel in, FileChannel out, String make, String model, String software,
            long created) throws IOException {
        long end = in.size();
        for (long at = 0; at + 8 <= end; ) {
            ByteBuffer head = read(in, at, 8);
            long size = head.getInt(0) & 0xffffffffL;
            int type = head.getInt(4);
            if (size == 1) size = read(in, at + 8, 8).getLong(0);
            if (size < 8) return false;
            if (type == code("moov")) {
                ByteBuffer moov = read(in, at, (int) size);
                if (created > 0) {
                    date(moov, 8, moov.limit(), created / 1000 + EPOCH_1904);
                    put(out, moov.duplicate(), at);
                }
                return append(in, out, at, moov, make, model, software);
            }
            at += size;
        }
        return false;
    }

    private static boolean append(FileChannel in, FileChannel out, long at, ByteBuffer moov, String make,
            String model, String software) throws IOException {
        // Extend the user data box if it is the last thing in moov, otherwise start one.
        int udta = -1;
        for (int p = 8; p + 8 <= moov.limit() && moov.getInt(p) >= 8; p += moov.getInt(p)) {
            if (moov.getInt(p + 4) == code("udta") && p + moov.getInt(p) == moov.limit()) udta = p;
        }
        byte[][] names = { utf(make), utf(model), utf(software) };
        String[] tags = { "©mak", "©mod", "©swr" };
        int added = udta < 0 ? 8 : 0;
        for (byte[] n : names) added += 12 + n.length;
        ByteBuffer extra = ByteBuffer.allocate(added);
        if (udta < 0) extra.putInt(added).putInt(code("udta"));
        for (int i = 0; i < names.length; i++) {
            extra.putInt(12 + names[i].length).putInt(code(tags[i]));
            extra.putShort((short) names[i].length).putShort((short) 0x15c7).put(names[i]); // English
        }
        extra.flip();

        long tail = at + moov.limit();
        if (tail != in.size()) {
            // Something follows. Only padding can give up room.
            ByteBuffer next = read(in, tail, 8);
            int spare = next.getInt(0) - added;
            if (next.getInt(4) != code("free") || (spare != 0 && spare < 8)) return false;
            put(out, extra, tail);
            if (spare > 0) {
                ByteBuffer free = ByteBuffer.allocate(8).putInt(spare).putInt(code("free"));
                free.flip();
                put(out, free, tail + added);
            }
        } else {
            put(out, extra, tail);
        }
        if (udta >= 0) put(out, number(moov.getInt(udta) + added), at + udta);
        put(out, number(moov.limit() + added), at);
        return true;
    }

    /** Sets creation and modification time in the movie, track and media headers. */
    private static void date(ByteBuffer box, int from, int to, long seconds) {
        for (int p = from; p + 8 <= to; ) {
            int size = box.getInt(p), type = box.getInt(p + 4);
            if (size < 8) return;
            if (type == code("trak") || type == code("mdia")) {
                date(box, p + 8, p + size, seconds);
            } else if (type == code("mvhd") || type == code("tkhd") || type == code("mdhd")) {
                if (box.get(p + 8) == 1) {
                    box.putLong(p + 12, seconds).putLong(p + 20, seconds);
                } else {
                    box.putInt(p + 12, (int) seconds).putInt(p + 16, (int) seconds);
                }
            }
            p += size;
        }
    }

    private static int code(String s) {
        return ByteBuffer.wrap(s.getBytes(StandardCharsets.ISO_8859_1)).getInt();
    }

    private static byte[] utf(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    private static ByteBuffer number(int n) {
        ByteBuffer b = ByteBuffer.allocate(4).putInt(n);
        b.flip();
        return b;
    }

    private static ByteBuffer read(FileChannel in, long at, int length) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(length);
        while (b.hasRemaining()) {
            if (in.read(b, at + b.position()) < 0) throw new IOException("MP4 cut short");
        }
        b.flip();
        return b;
    }

    private static void put(FileChannel out, ByteBuffer b, long at) throws IOException {
        while (b.hasRemaining()) at += out.write(b, at);
    }
}
