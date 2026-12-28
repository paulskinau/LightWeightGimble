package com.lightweight.gimbal;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.hardware.GeomagneticField;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.camera2.CaptureResult;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.location.LocationRequest;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Log;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** Where the phone is and which way it points, and writing that and more into saved files. */
final class Meta implements LocationListener, SensorEventListener {
    static final String SAVE_LOCATION = "saveLocation";

    private final Context context;
    private final SharedPreferences prefs;
    private final LocationManager locations;
    private final SensorManager sensors;
    private volatile Location last;
    private volatile float heading = -1;

    Meta(Context c, SharedPreferences prefs) {
        context = c;
        this.prefs = prefs;
        locations = c.getSystemService(LocationManager.class);
        sensors = c.getSystemService(SensorManager.class);
    }

    boolean saveLocation() { return prefs.getBoolean(SAVE_LOCATION, true); }

    /** Follows location and compass while the camera is on screen. */
    @SuppressLint("MissingPermission")
    void start() {
        stop();
        Sensor compass = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        if (compass != null) sensors.registerListener(this, compass, SensorManager.SENSOR_DELAY_UI);
        if (!saveLocation() || context.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) return;
        try {
            last = locations.getLastKnownLocation(LocationManager.FUSED_PROVIDER);
            // High accuracy, or GPS may never be switched on and no fix arrives outdoors.
            locations.requestLocationUpdates(LocationManager.FUSED_PROVIDER,
                    new LocationRequest.Builder(5000).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build(),
                    context.getMainExecutor(), this);
        } catch (RuntimeException e) {
            Log.w("Gimbal", "No location", e);
        }
    }

    void stop() {
        sensors.unregisterListener(this);
        locations.removeUpdates(this);
    }

    /** The current position, or null if it is switched off, unknown or more than two minutes old. */
    Location location() {
        Location l = last;
        if (!saveLocation() || l == null) return null;
        long age = SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos();
        return age < 120_000_000_000L ? l : null;
    }

    @Override public void onLocationChanged(Location l) { last = l; }
    @Override public void onProviderEnabled(String provider) {}
    @Override public void onProviderDisabled(String provider) {}

    @Override
    public void onSensorChanged(SensorEvent e) {
        float[] r = new float[9];
        SensorManager.getRotationMatrixFromVector(r, e.values);
        heading = Geo.heading(r);
    }

    @Override public void onAccuracyChanged(Sensor s, int accuracy) {}

    /**
     * Adds metadata to a saved JPEG. What the camera already wrote is kept.
     *
     * @param shot settings of the frame, for pictures that arrive without any (portrait), or null
     */
    void photo(Uri uri, CaptureResult shot, Location where, boolean front, float zoom, int width, int height) {
        try (ParcelFileDescriptor f = context.getContentResolver().openFileDescriptor(uri, "rw")) {
            ExifInterface exif = new ExifInterface(f.getFileDescriptor());
            Date now = new Date();
            String date = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(now);
            String offset = new SimpleDateFormat("XXX", Locale.US).format(now);
            String millis = new SimpleDateFormat("SSS", Locale.US).format(now);
            missing(exif, ExifInterface.TAG_DATETIME, date);
            missing(exif, ExifInterface.TAG_DATETIME_ORIGINAL, date);
            missing(exif, ExifInterface.TAG_DATETIME_DIGITIZED, date);
            missing(exif, ExifInterface.TAG_OFFSET_TIME, offset);
            missing(exif, ExifInterface.TAG_OFFSET_TIME_ORIGINAL, offset);
            missing(exif, ExifInterface.TAG_OFFSET_TIME_DIGITIZED, offset);
            missing(exif, ExifInterface.TAG_SUBSEC_TIME, millis);
            missing(exif, ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, millis);
            missing(exif, ExifInterface.TAG_SUBSEC_TIME_DIGITIZED, millis);
            missing(exif, ExifInterface.TAG_MAKE, Build.MANUFACTURER);
            missing(exif, ExifInterface.TAG_MODEL, Build.MODEL);
            exif.setAttribute(ExifInterface.TAG_SOFTWARE, software(context));
            // The camera records 0 here even when zoomed with the ratio control.
            exif.setAttribute(ExifInterface.TAG_DIGITAL_ZOOM_RATIO, String.valueOf(Math.round(zoom * 100) / 100.0));
            if (shot != null) settings(exif, shot, width, height);
            if (where != null) gps(exif, where);
            float to = heading;
            if (to >= 0) {
                if (front) to = (to + 180) % 360;
                String north = "M";
                if (where != null) {
                    // Knowing the position, magnetic north can be corrected to true north.
                    to += new GeomagneticField((float) where.getLatitude(), (float) where.getLongitude(),
                            (float) where.getAltitude(), now.getTime()).getDeclination();
                    to = (to + 360) % 360;
                    north = "T";
                }
                exif.setAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION, Math.round(to * 100) + "/100");
                exif.setAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION_REF, north);
            }
            exif.saveAttributes();
        } catch (IOException | RuntimeException e) {
            Log.w("Gimbal", "Photo metadata not written", e);
        }
    }

    private static void missing(ExifInterface exif, String tag, String value) {
        if (exif.getAttribute(tag) == null) exif.setAttribute(tag, value);
    }

    private static void settings(ExifInterface exif, CaptureResult shot, int width, int height) {
        exif.setAttribute(ExifInterface.TAG_IMAGE_WIDTH, String.valueOf(width));
        exif.setAttribute(ExifInterface.TAG_IMAGE_LENGTH, String.valueOf(height));
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(ExifInterface.ORIENTATION_NORMAL));
        Long exposure = shot.get(CaptureResult.SENSOR_EXPOSURE_TIME);
        Integer iso = shot.get(CaptureResult.SENSOR_SENSITIVITY);
        Float aperture = shot.get(CaptureResult.LENS_APERTURE);
        Float focal = shot.get(CaptureResult.LENS_FOCAL_LENGTH);
        Integer flash = shot.get(CaptureResult.FLASH_MODE);
        if (exposure != null) exif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, String.valueOf(exposure / 1e9));
        if (iso != null) exif.setAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS, String.valueOf(iso));
        if (aperture != null) exif.setAttribute(ExifInterface.TAG_F_NUMBER, String.valueOf(aperture));
        if (focal != null) {
            exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, Math.round(focal * 1000) + "/1000");
        }
        if (flash != null) {
            exif.setAttribute(ExifInterface.TAG_FLASH, flash == CaptureResult.FLASH_MODE_OFF ? "0" : "1");
        }
    }

    private static void gps(ExifInterface exif, Location l) {
        exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE, Geo.dms(l.getLatitude()));
        exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, l.getLatitude() < 0 ? "S" : "N");
        exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, Geo.dms(l.getLongitude()));
        exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, l.getLongitude() < 0 ? "W" : "E");
        if (l.hasAltitude()) {
            exif.setAttribute(ExifInterface.TAG_GPS_ALTITUDE, Math.round(Math.abs(l.getAltitude()) * 100) + "/100");
            exif.setAttribute(ExifInterface.TAG_GPS_ALTITUDE_REF, l.getAltitude() < 0 ? "1" : "0");
        }
        if (l.hasSpeed()) {
            exif.setAttribute(ExifInterface.TAG_GPS_SPEED, Math.round(l.getSpeed() * 360) + "/100");
            exif.setAttribute(ExifInterface.TAG_GPS_SPEED_REF, "K");
        }
        SimpleDateFormat utc = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US);
        utc.setTimeZone(TimeZone.getTimeZone("UTC"));
        String[] stamp = utc.format(new Date(l.getTime())).split(" ");
        exif.setAttribute(ExifInterface.TAG_GPS_DATESTAMP, stamp[0]);
        exif.setAttribute(ExifInterface.TAG_GPS_TIMESTAMP, stamp[1]);
    }

    static String software(Context c) {
        try {
            return "Gimbal Camera " + c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "Gimbal Camera";
        }
    }

    /** The app and version that made a video, or null if it does not say. */
    static String recordedBy(Context c, Uri uri) {
        try (ParcelFileDescriptor f = c.getContentResolver().openFileDescriptor(uri, "r");
                FileInputStream in = new FileInputStream(f.getFileDescriptor())) {
            return Mp4Meta.software(in.getChannel());
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** What to write on a trimmed copy: still who recorded it, which is where most faults would be. */
    static String trimmed(String recorded, String by) {
        // Without this the trimming build would pass for the one that filmed it.
        if (recorded == null) recorded = "unknown";
        int before = recorded.indexOf("; trimmed by ");
        return (before < 0 ? recorded : recorded.substring(0, before)) + "; trimmed by " + by;
    }

    /** Adds make, model and software to a finished video; a video without them is still a good video. */
    static void video(Context c, Uri uri, long created) {
        video(c, uri, created, software(c));
    }

    static void video(Context c, Uri uri, long created, String software) {
        try (ParcelFileDescriptor f = c.getContentResolver().openFileDescriptor(uri, "rw");
                FileInputStream in = new FileInputStream(f.getFileDescriptor());
                FileOutputStream out = new FileOutputStream(f.getFileDescriptor())) {
            if (!Mp4Meta.write(in.getChannel(), out.getChannel(), Build.MANUFACTURER, Build.MODEL,
                    software, created)) {
                Log.w("Gimbal", "No room for video metadata");
            }
        } catch (IOException | RuntimeException e) {
            Log.w("Gimbal", "Video metadata not written", e);
        }
    }
}
