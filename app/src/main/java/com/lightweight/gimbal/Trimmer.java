package com.lightweight.gimbal;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Log;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/**
 * Cuts a section out of a video into a new file without re-encoding, so it is quick and loses
 * no quality. The cut can only start on a key frame, so it may begin a little before the time asked.
 */
final class Trimmer {
    static boolean trim(Context context, Uri source, long fromUs, long toUs) {
        ContentResolver resolver = context.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, "GIMBAL_" + System.currentTimeMillis());
        values.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, "DCIM/Gimbal");
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri copy = null;
        try {
            copy = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
            long filmed;
            try (ParcelFileDescriptor out = resolver.openFileDescriptor(copy, "w")) {
                filmed = write(context, source, out, fromUs, toUs);
            }
            Meta.video(context, copy, filmed, Meta.trimmed(Meta.recordedBy(context, source), Meta.software(context)));
            values.clear();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(copy, values, null, null);
            return true;
        } catch (IOException | RuntimeException e) {
            Log.e("Gimbal", "Trim failed", e);
            // Remove the half-written copy; the original is untouched.
            if (copy != null) resolver.delete(copy, null, null);
            return false;
        }
    }

    /** @return when the copied section was filmed, in ms since 1970, or 0 if unknown. */
    private static long write(Context context, Uri source, ParcelFileDescriptor out, long fromUs, long toUs)
            throws IOException {
        MediaExtractor in = new MediaExtractor();
        MediaMuxer muxer = null;
        try (MediaMetadataRetriever info = new MediaMetadataRetriever()) {
            in.setDataSource(context, source, null);
            muxer = new MediaMuxer(out.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            info.setDataSource(context, source);
            String turn = info.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            if (turn != null) muxer.setOrientationHint(Integer.parseInt(turn));
            double[] where = Geo.parse(info.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION));
            if (where != null) muxer.setLocation((float) where[0], (float) where[1]);
            String date = info.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE);

            int[] target = new int[in.getTrackCount()];
            int size = 4 << 20;
            for (int i = 0; i < target.length; i++) {
                MediaFormat format = in.getTrackFormat(i);
                if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    size = Math.max(size, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
                }
                target[i] = muxer.addTrack(format);
                in.selectTrack(i);
            }
            muxer.start();
            in.seekTo(fromUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            long base = in.getSampleTime();
            ByteBuffer buffer = ByteBuffer.allocate(size);
            MediaCodec.BufferInfo sample = new MediaCodec.BufferInfo();
            for (int track; (track = in.getSampleTrackIndex()) >= 0; in.advance()) {
                long time = in.getSampleTime();
                if (time < base || time > toUs) continue;
                int length = in.readSampleData(buffer, 0);
                if (length < 0) break;
                boolean key = (in.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0;
                sample.set(0, length, time - base, key ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                muxer.writeSampleData(target[track], buffer, sample);
            }
            muxer.stop();
            return filmed(date, base);
        } finally {
            if (muxer != null) muxer.release();
            in.release();
        }
    }

    private static long filmed(String date, long offsetUs) {
        if (date == null) return 0;
        try {
            return OffsetDateTime.parse(date, DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss.SSSX"))
                    .toInstant().toEpochMilli() + offsetUs / 1000;
        } catch (DateTimeParseException e) {
            Log.w("Gimbal", "Unknown date " + date, e);
            return 0;
        }
    }
}
