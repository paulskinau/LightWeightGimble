package com.lightweight.gimbal;

import android.annotation.SuppressLint;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.ImageDecoder;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.*;
import android.hardware.camera2.params.Capability;
import android.hardware.camera2.params.Face;
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.location.Location;
import android.media.CamcorderProfile;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Log;
import android.util.Range;
import android.util.Size;
import android.view.Surface;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Camera2 preview, photos and video. Call everything from the main thread. */
@SuppressLint("MissingPermission")
final class Camera {
    interface Listener {
        /** Centre of the largest face in sensor coordinates 0..1, or negative if there is none. */
        void face(float x, float y);
        void message(String text);
    }

    static final class Quality {
        final int width, height, fps, bitrate;
        final String label;
        Quality(int w, int h, int fps, int mbps, String label) {
            width = w;
            height = h;
            this.fps = fps;
            bitrate = mbps * 1_000_000;
            this.label = label;
        }
    }

    // Ordered by preference; the first one a camera supports is its default.
    private static final Quality[] ALL = {
        new Quality(1920, 1080, 30, 16, "1080p30"),
        new Quality(1920, 1080, 60, 24, "1080p60"),
        new Quality(3840, 2160, 30, 48, "4K30"),
        new Quality(1280, 720, 30, 8, "720p30"),
    };

    private final Context context;
    private final Handler main;
    private final Handler io;
    private final Listener listener;
    private final CameraManager manager;
    private final Meta meta;
    /** The latest preview frame's settings, for the portrait photo's metadata. */
    private CaptureResult lastFrame;

    private CameraDevice device;
    private CameraCaptureSession session;
    private CaptureRequest.Builder request;
    private CameraCharacteristics chars;
    private ImageReader reader;
    private Surface preview;
    private MediaRecorder recorder;
    private ParcelFileDescriptor file;
    private Uri video;
    private int generation, cameraNumber;

    boolean front, torch;
    /** Blurred background, using the phone's own effect. Rear camera only. */
    boolean portrait;
    /** The ultra-wide lens in place of the main rear one. */
    boolean wide;
    /** The phone's video stabilisation, on the cameras that have it. */
    boolean stabilise = true;
    private String wideId;
    private float wideFactor;
    private boolean wideSearched;
    boolean recording;
    /** Holds exposure and white balance, so that the pictures of a 360 photo match. */
    boolean locked;
    /** The selfie camera is to expose as the main one did, or less, so that their pictures match. */
    boolean copying;
    /** What the main camera let in: nanoseconds times ISO over the f-number squared, or 0. */
    private double light;
    /** The same for what the selfie camera chose of its own accord while it was being metered, or 0. */
    private double own;
    private volatile Consumer<byte[]> grabber;
    float zoom = 1;
    Quality quality = ALL[0];
    /** What was asked for; a camera that cannot do it uses another until one that can is open. */
    Quality wanted = ALL[0];
    /** Clockwise rotation of the phone from portrait, used to tag photos and video. */
    int rotation;

    Camera(Context c, Handler main, Listener l, Meta meta) {
        this.meta = meta;
        context = c;
        this.main = main;
        listener = l;
        manager = c.getSystemService(CameraManager.class);
        HandlerThread t = new HandlerThread("save");
        t.start();
        io = new Handler(t.getLooper());
    }

    /**
     * The camera that offers background blur for stills, or null. Some phones leave it out of
     * the camera list, so ids just past the listed ones are tried as well.
     */
    String portraitId() {
        for (int n = 0; n < 8; n++) {
            try {
                CameraCharacteristics c = manager.getCameraCharacteristics(String.valueOf(n));
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                Capability[] modes = c.get(CameraCharacteristics.CONTROL_AVAILABLE_EXTENDED_SCENE_MODE_CAPABILITIES);
                if (facing == null || facing != CameraMetadata.LENS_FACING_BACK || modes == null) continue;
                for (Capability m : modes) {
                    if (m.getMode() == CameraMetadata.CONTROL_EXTENDED_SCENE_MODE_BOKEH_CONTINUOUS) {
                        return String.valueOf(n);
                    }
                }
            } catch (CameraAccessException | RuntimeException e) {
                // No camera with this number.
            }
        }
        return null;
    }

    private void blur(CaptureRequest.Builder b) {
        if (!portrait) return;
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_USE_EXTENDED_SCENE_MODE);
        b.set(CaptureRequest.CONTROL_EXTENDED_SCENE_MODE,
                CameraMetadata.CONTROL_EXTENDED_SCENE_MODE_BOKEH_CONTINUOUS);
    }

    /**
     * The ultra-wide rear camera, or null. Like the blur camera it may be left out of the camera
     * list. Very small sensors are skipped, as those are macro and depth cameras.
     */
    String wideId() {
        if (wideSearched) return wideId;
        wideSearched = true;
        double main = 0, widest = 0;
        for (int n = 0; n < 8; n++) {
            try {
                CameraCharacteristics c = manager.getCameraCharacteristics(String.valueOf(n));
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (facing == null || facing != CameraMetadata.LENS_FACING_BACK) continue;
                Size pixels = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE);
                float width = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE).getWidth();
                float focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)[0];
                double view = width / (2 * focal); // tangent of half the horizontal angle
                if (main == 0) main = view;        // the first rear camera is the main one
                if ((long) pixels.getWidth() * pixels.getHeight() >= 5_000_000 && view > widest) {
                    widest = view;
                    wideId = String.valueOf(n);
                }
            } catch (CameraAccessException | RuntimeException e) {
                // No camera with this number.
            }
        }
        if (widest < main * 1.2) wideId = null;
        else wideFactor = (float) (main / widest);
        return wideId;
    }

    /** The zoom to show, relative to the main camera. */
    float shownZoom() { return wide ? wideFactor * zoom : zoom; }

    private String cameraId() throws CameraAccessException {
        if (wide && !front && !portrait && wideId() != null) return wideId();
        String blurred = portrait ? portraitId() : null;
        if (blurred != null) return blurred;
        int want = front ? CameraMetadata.LENS_FACING_FRONT : CameraMetadata.LENS_FACING_BACK;
        for (String id : manager.getCameraIdList()) {
            Integer facing = manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
            if (facing != null && facing == want) return id;
        }
        return manager.getCameraIdList()[0];
    }

    void open(SurfaceTexture texture) {
        close();
        int mine = ++generation;
        try {
            String id = cameraId();
            cameraNumber = Integer.parseInt(id);
            chars = manager.getCameraCharacteristics(id);
            List<Quality> usable = supported();
            quality = usable.contains(wanted) ? wanted : usable.get(0);
            texture.setDefaultBufferSize(1920, 1080);
            preview = new Surface(texture);
            reader = ImageReader.newInstance(photoSize().getWidth(), photoSize().getHeight(), ImageFormat.JPEG, 2);
            reader.setOnImageAvailableListener(this::savePhoto, io);
            manager.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice d) {
                    if (mine != generation) {
                        d.close();
                        return;
                    }
                    device = d;
                    startPreview();
                }
                @Override public void onDisconnected(CameraDevice d) { d.close(); }
                @Override public void onError(CameraDevice d, int error) {
                    d.close();
                    listener.message("Camera error " + error);
                }
            }, main);
        } catch (CameraAccessException | RuntimeException e) {
            fail("Camera unavailable", e);
        }
    }

    void close() {
        generation++;
        grabber = null;
        if (recording) stopRecording();
        if (device != null) device.close();
        if (reader != null) reader.close();
        if (preview != null) preview.release();
        device = null;
        session = null;
        reader = null;
        preview = null;
    }

    private StreamConfigurationMap streams() {
        return chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
    }

    private Size photoSize() {
        Size best = new Size(640, 480);
        for (Size s : streams().getOutputSizes(ImageFormat.JPEG)) {
            if ((long) s.getWidth() * s.getHeight() > (long) best.getWidth() * best.getHeight()) best = s;
        }
        return best;
    }

    /** What the current camera says it can record. */
    List<Quality> supported() {
        List<Quality> out = new ArrayList<>();
        if (chars != null) {
            Size[] sizes = streams().getOutputSizes(MediaRecorder.class);
            Range<Integer>[] rates = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            for (Quality q : ALL) {
                int profile = q.height == 2160 ? CamcorderProfile.QUALITY_2160P
                        : q.height == 1080 ? CamcorderProfile.QUALITY_1080P : CamcorderProfile.QUALITY_720P;
                boolean size = false, rate = false;
                for (Size s : sizes) size |= s.getWidth() == q.width && s.getHeight() == q.height;
                for (Range<Integer> r : rates) rate |= r.getUpper() >= q.fps;
                // Hidden cameras have no profiles of their own; the main camera's stand in.
                if (size && rate && CamcorderProfile.hasProfile(wide ? 0 : cameraNumber, profile)) out.add(q);
            }
        }
        if (out.isEmpty()) out.add(ALL[ALL.length - 1]);
        return out;
    }

    float maxZoom() {
        if (chars == null) return 1;
        Range<Float> r = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
        return r == null ? 1 : Math.min(r.getUpper(), 8);
    }

    // ---- sessions ----

    private void startPreview() {
        startSession(CameraDevice.TEMPLATE_PREVIEW, reader.getSurface(), null);
    }

    private void startSession(int template, Surface second, Runnable started) {
        if (device == null) return;
        int mine = generation;
        try {
            request = device.createCaptureRequest(template);
            request.addTarget(preview);
            if (recording) request.addTarget(second);
            List<OutputConfiguration> outputs = new ArrayList<>();
            outputs.add(new OutputConfiguration(preview));
            outputs.add(new OutputConfiguration(second));
            device.createCaptureSession(new SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs,
                    main::post, new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession s) {
                    if (mine != generation) return;
                    session = s;
                    apply();
                    if (started != null) started.run();
                }
                @Override public void onConfigureFailed(CameraCaptureSession s) {
                    listener.message("Camera cannot use this setting");
                    if (recording) stopRecording();
                }
            }));
        } catch (CameraAccessException | RuntimeException e) {
            fail("Camera session failed", e);
        }
    }

    /** What a picture let in: nanoseconds times ISO over the f-number squared, or 0 if not said. */
    private static double letIn(CaptureResult result) {
        Long time = result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
        Integer iso = result.get(CaptureResult.SENSOR_SENSITIVITY);
        Integer boost = result.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST);
        Float stop = result.get(CaptureResult.LENS_APERTURE);
        if (time == null || iso == null || stop == null) return 0;
        return (double) time * iso * (boost == null ? 100 : boost) / 100 / (stop * stop);
    }

    /** Notes what a still of the main camera's let in, for the selfie camera to copy. */
    private void note(CaptureResult result) {
        Log.i("Gimbal", (front ? "Selfie" : "Main") + " still: " + result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                + " ns, ISO " + result.get(CaptureResult.SENSOR_SENSITIVITY)
                + ", f/" + result.get(CaptureResult.LENS_APERTURE));
        double in = letIn(result);
        if (!front && in > 0) light = in;
    }

    /**
     * For the selfie camera in a 360: left on automatic to be metered, then, once locked, set by
     * hand to what the main camera used, or to its own choice if that lets in less. The same
     * settings can come out washed out on this camera, and what is blown out cannot be recovered.
     */
    private void expose(CaptureRequest.Builder b) {
        b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON);
        if (!front || !copying || !locked || light <= 0) return;
        Range<Long> times = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
        Range<Integer> isos = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
        float[] stops = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES);
        if (times == null || isos == null || stops == null) return;
        double least = own > 0 ? Math.min(light, own) : light;
        double wanted = least * stops[0] * stops[0]; // nanoseconds times ISO
        // As low an ISO as a hand-steady time allows, and longer only if the ISO runs out.
        long time = times.clamp(Math.min(20_000_000L, (long) (wanted / isos.getLower())));
        int iso = isos.clamp((int) Math.round(wanted / time));
        time = times.clamp((long) (wanted / iso));
        b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF);
        b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, time);
        b.set(CaptureRequest.SENSOR_SENSITIVITY, iso);
    }

    /** Pushes zoom, torch and frame rate to the running preview. */
    void apply() {
        if (session == null) return;
        if (!copying) own = 0; // nothing left over for the next 360
        request.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
        blur(request);
        expose(request);
        request.set(CaptureRequest.CONTROL_AE_LOCK, locked);
        request.set(CaptureRequest.CONTROL_AWB_LOCK, locked);
        int steady = CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF;
        for (int m : chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)) {
            if (stabilise && !portrait && m == CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON) steady = m;
        }
        request.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, steady);
        request.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom);
        request.set(CaptureRequest.FLASH_MODE,
                torch ? CameraMetadata.FLASH_MODE_TORCH : CameraMetadata.FLASH_MODE_OFF);
        if (recording) {
            request.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, new Range<>(quality.fps, quality.fps));
        }
        int[] modes = chars.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES);
        for (int m : modes) {
            if (m == CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE) {
                request.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, m);
            }
        }
        try {
            session.setRepeatingRequest(request.build(), onFrame, main);
        } catch (CameraAccessException | RuntimeException e) {
            fail("Preview failed", e);
        }
    }

    private final CameraCaptureSession.CaptureCallback onFrame = new CameraCaptureSession.CaptureCallback() {
        @Override
        public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest r, TotalCaptureResult result) {
            lastFrame = result;
            if (front && copying && !locked) own = letIn(result);
            Face best = null;
            Face[] faces = result.get(CaptureResult.STATISTICS_FACES);
            if (faces != null) {
                for (Face f : faces) {
                    if (best == null || f.getBounds().width() > best.getBounds().width()) best = f;
                }
            }
            if (best == null) {
                listener.face(-1, -1);
                return;
            }
            Rect area = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            listener.face((float) best.getBounds().centerX() / area.width(),
                    (float) best.getBounds().centerY() / area.height());
        }
    };

    /** Focus and expose on a point given in sensor coordinates 0..1. */
    void focus(float x, float y) {
        if (session == null) return;
        Rect area = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        int size = area.width() / 10;
        int left = Math.max(0, Math.min(area.width() - size, (int) (x * area.width()) - size / 2));
        int top = Math.max(0, Math.min(area.height() - size, (int) (y * area.height()) - size / 2));
        MeteringRectangle[] m = { new MeteringRectangle(left, top, size, size, MeteringRectangle.METERING_WEIGHT_MAX - 1) };
        if (chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) > 0) request.set(CaptureRequest.CONTROL_AF_REGIONS, m);
        if (chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) > 0) request.set(CaptureRequest.CONTROL_AE_REGIONS, m);
        apply();
    }

    private int orientation() {
        int sensor = chars.get(CameraCharacteristics.SENSOR_ORIENTATION);
        return (sensor + (front ? 360 - rotation : rotation)) % 360;
    }

    // ---- photos ----

    void photo() {
        if (session == null || recording) return;
        grabber = null; // left over from a 360 still that never arrived
        try {
            CaptureRequest.Builder b = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            b.addTarget(reader.getSurface());
            blur(b);
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom);
            b.set(CaptureRequest.JPEG_ORIENTATION, orientation());
            session.capture(b.build(), null, main);
        } catch (CameraAccessException | RuntimeException e) {
            fail("Photo failed", e);
        }
    }

    /**
     * Saves a frame of the blurred preview as the portrait photo. Asking the camera for a still
     * with the blur on stalls on the Moto G82, so this is the preview's resolution.
     */
    void savePreview(Bitmap upright) {
        int turn = rotation;
        CaptureResult shot = lastFrame;
        Location where = meta.location();
        boolean wasFront = front;
        float wasZoom = zoom;
        io.post(() -> {
            try {
                Matrix m = new Matrix();
                m.postRotate(turn);
                Bitmap bitmap = Bitmap.createBitmap(upright, 0, 0, upright.getWidth(), upright.getHeight(), m, true);
                Uri uri = create(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/jpeg", "DCIM/Gimbal");
                try (OutputStream out = context.getContentResolver().openOutputStream(uri)) {
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out);
                }
                meta.photo(uri, shot, where, wasFront, wasZoom, bitmap.getWidth(), bitmap.getHeight());
                publish(uri);
                main.post(() -> listener.message("Photo saved"));
            } catch (IOException | RuntimeException e) {
                main.post(() -> fail("Photo not saved", e));
            }
        });
    }

    private Uri create(Uri collection, String mime, String folder) {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, "GIMBAL_" + System.currentTimeMillis());
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, folder);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        return context.getContentResolver().insert(collection, v);
    }

    private void publish(Uri uri) {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.IS_PENDING, 0);
        context.getContentResolver().update(uri, v, null, null);
    }

    private void savePhoto(ImageReader r) {
        ContentResolver resolver = context.getContentResolver();
        try (Image image = r.acquireNextImage()) {
            ByteBuffer data = image.getPlanes()[0].getBuffer();
            byte[] jpeg = new byte[data.remaining()];
            data.get(jpeg);
            Consumer<byte[]> wanted = grabber;
            if (wanted != null) {
                grabber = null;
                main.post(() -> wanted.accept(jpeg));
                return;
            }
            Uri uri = create(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/jpeg", "DCIM/Gimbal");
            try (OutputStream out = resolver.openOutputStream(uri)) {
                out.write(jpeg);
            }
            meta.photo(uri, null, meta.location(), front, zoom, image.getWidth(), image.getHeight());
            publish(uri);
            main.post(() -> listener.message("Photo saved"));
        } catch (IOException | RuntimeException e) {
            main.post(() -> fail("Photo not saved", e));
        }
    }

    // ---- 360 photos ----

    /** How the sensor picture must be turned to stand upright. */
    int turn() { return orientation(); }

    /** Focal length in pixels of a full-size still, or 0 while the camera is closed. */
    double focalPixels() {
        if (chars == null || session == null) return 0;
        Size still = photoSize();
        Size pixels = chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE);
        Rect active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        float width = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE).getWidth();
        float focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)[0];
        return focal * still.getWidth() / (width * active.width() / pixels.getWidth());
    }

    /** How many degrees across an upright still is, or 0 while the camera is closed. */
    double viewAcross() {
        double focal = focalPixels();
        if (focal == 0) return 0;
        Size still = photoSize();
        int across = orientation() % 180 == 0 ? still.getWidth() : still.getHeight();
        return Math.toDegrees(2 * Math.atan(across / (2 * focal)));
    }

    /** Takes a still without saving it; the JPEG, or null, comes back on the main thread. */
    void grab(Consumer<byte[]> result) {
        if (session == null || recording) {
            result.accept(null);
            return;
        }
        try {
            CaptureRequest.Builder b = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            b.addTarget(reader.getSurface());
            expose(b);
            b.set(CaptureRequest.CONTROL_AE_LOCK, locked);
            b.set(CaptureRequest.CONTROL_AWB_LOCK, locked);
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom);
            b.set(CaptureRequest.JPEG_ORIENTATION, 0); // turned upright when stitching
            grabber = result;
            session.capture(b.build(), new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest r, TotalCaptureResult result) {
                    note(result);
                }

                @Override
                public void onCaptureFailed(CameraCaptureSession s, CaptureRequest r, CaptureFailure f) {
                    grabber = null;
                    result.accept(null);
                }
            }, main);
        } catch (CameraAccessException | RuntimeException e) {
            grabber = null;
            fail("Photo failed", e);
            result.accept(null);
        }
    }

    // Long side of each picture as stitched, and the widest the 360 photo may be.
    private static final int PIECE = 2048, WIDEST = 6144;

    /**
     * Stitches and saves a 360 photo in the background.
     *
     * @param stop set to give up; nothing is then saved
     * @param finished told on the main thread whether the photo was saved
     */
    void savePanorama(List<Panorama.Shot> shots, boolean sphere, Calibration known, AtomicBoolean stop,
            Consumer<Boolean> finished) {
        Location where = meta.location();
        io.post(() -> {
            keep(shots);
            Uri uri = null;
            boolean saved = false;
            try {
                List<Pano.Frame> frames = frames(shots, stop);
                long started = System.currentTimeMillis();
                Pano.Depth depth = Align.solve(frames, known, () -> check(stop));
                check(stop);
                Log.i("Gimbal", "360 photo lined up in " + (System.currentTimeMillis() - started) + " ms");
                Pano.Result r = Pano.compose(frames, depth, WIDEST, sphere, () -> check(stop));
                Log.i("Gimbal", "360 photo of " + frames.size() + " pictures stitched in "
                        + (System.currentTimeMillis() - started) + " ms: " + r.width + "x" + r.height);
                frames.clear();
                check(stop);
                Pano.brighten(r.pixels);
                Bitmap bitmap = Bitmap.createBitmap(r.pixels, r.width, r.height, Bitmap.Config.ARGB_8888);
                r.pixels = null;
                ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, jpeg);
                uri = create(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/jpeg", "DCIM/Gimbal");
                try (OutputStream out = context.getContentResolver().openOutputStream(uri)) {
                    out.write(Pano.tag(jpeg.toByteArray(), r));
                }
                meta.photo(uri, null, where, false, 1, r.width, r.height);
                check(stop);
                publish(uri);
                saved = true;
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                if (uri != null) context.getContentResolver().delete(uri, null, null);
                Log.e("Gimbal", "360 photo not saved", e);
            }
            boolean worked = saved;
            main.post(() -> finished.accept(worked));
        });
    }

    /** Measures the cameras from the pictures of a whole 360, in the background. Saves no photo. */
    void calibrate(List<Panorama.Shot> shots, AtomicBoolean stop, Consumer<Align.Measured> finished) {
        io.post(() -> {
            keep(shots);
            Align.Measured got;
            try {
                got = Align.measure(frames(shots, stop), () -> check(stop));
                Log.i("Gimbal", got.found == null ? got.fault : "Calibration " + got.found.write());
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                Log.e("Gimbal", "Cameras not measured", e);
                got = new Align.Measured();
                got.fault = "Could not measure from the pictures";
            }
            Align.Measured result = got;
            main.post(() -> finished.accept(result));
        });
    }

    /** The pictures of a 360, decoded, facing where the gimbal said. Frees each JPEG as it goes. */
    private static List<Pano.Frame> frames(List<Panorama.Shot> shots, AtomicBoolean stop) throws IOException {
        // Smaller pieces where memory is short: a whole sphere is two dozen of them.
        int piece = Runtime.getRuntime().maxMemory() >= 500L << 20 ? PIECE : PIECE * 3 / 4;
        List<Pano.Frame> frames = new ArrayList<>();
        for (Panorama.Shot s : shots) {
            check(stop);
            Pano.Frame f = frame(s, piece);
            s.jpeg = null;
            if (s.front) {
                f.camera = 1;
                f.weight = 0.02; // only to fill in what the main camera cannot see
            }
            frames.add(f);
        }
        return frames;
    }

    private static void check(AtomicBoolean stop) {
        if (stop.get()) throw new IllegalStateException("Stopped");
    }

    /** Debug builds keep the last run's source pictures, for working on the stitching. */
    private void keep(List<Panorama.Shot> shots) {
        if ((context.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0) return;
        File dir = new File(context.getFilesDir(), "shots");
        dir.mkdirs();
        StringBuilder list = new StringBuilder();
        try {
            for (int i = 0; i < shots.size(); i++) {
                Panorama.Shot s = shots.get(i);
                String name = i + ".jpg";
                try (OutputStream out = new FileOutputStream(new File(dir, name))) {
                    out.write(s.jpeg);
                }
                list.append(name + " " + s.pan + " " + s.tilt + " " + s.row + " " + (s.front ? 1 : 0) + " "
                        + s.turn + " " + s.focal + "\n");
            }
            try (OutputStream out = new FileOutputStream(new File(dir, "shots.txt"))) {
                out.write(list.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            Log.e("Gimbal", "Sources not kept", e);
        }
    }

    private static Pano.Frame frame(Panorama.Shot s, int piece) throws IOException {
        int[] full = new int[1];
        Bitmap b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(s.jpeg)), (d, info, source) -> {
            d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            int w = info.getSize().getWidth(), h = info.getSize().getHeight();
            full[0] = Math.max(w, h);
            double scale = Math.min(1, (double) piece / full[0]);
            d.setTargetSize((int) Math.round(w * scale), (int) Math.round(h * scale));
        });
        double scale = (double) Math.max(b.getWidth(), b.getHeight()) / full[0];
        Matrix m = new Matrix();
        m.postRotate(s.turn);
        b = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        int[] pixels = new int[b.getWidth() * b.getHeight()];
        b.getPixels(pixels, 0, b.getWidth(), 0, 0, b.getWidth(), b.getHeight());
        return new Pano.Frame(pixels, b.getWidth(), b.getHeight(), s.focal * scale,
                Math.toRadians(s.front ? s.pan + 180 : s.pan), Math.toRadians(s.front ? -s.tilt : s.tilt));
    }

    // ---- video ----

    /** @param captureFps 0 for normal video, otherwise frames kept per second of real time (timelapse). */
    boolean startRecording(double captureFps) {
        if (session == null || recording) return false;
        try {
            video = create(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "video/mp4", "DCIM/Gimbal");
            file = context.getContentResolver().openFileDescriptor(video, "rw");
            recorder = new MediaRecorder(context);
            boolean lapse = captureFps > 0;
            if (!lapse) recorder.setAudioSource(MediaRecorder.AudioSource.CAMCORDER);
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setOutputFile(file.getFileDescriptor());
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            recorder.setVideoSize(quality.width, quality.height);
            recorder.setVideoFrameRate(lapse ? 30 : quality.fps);
            recorder.setVideoEncodingBitRate(quality.bitrate);
            if (lapse) {
                recorder.setCaptureRate(captureFps);
            } else {
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                recorder.setAudioSamplingRate(48_000);
                recorder.setAudioEncodingBitRate(192_000);
                recorder.setAudioChannels(2);
            }
            recorder.setOrientationHint(orientation());
            Location where = meta.location();
            if (where != null) recorder.setLocation((float) where.getLatitude(), (float) where.getLongitude());
            recorder.prepare();
            session.close();
            session = null;
            recording = true;
            startSession(CameraDevice.TEMPLATE_RECORD, recorder.getSurface(), () -> {
                try {
                    recorder.start();
                } catch (RuntimeException e) {
                    fail("Recording did not start", e);
                    stopRecording();
                }
            });
            return true;
        } catch (IOException | RuntimeException e) {
            fail("Cannot record", e);
            discard();
            return false;
        }
    }

    void stopRecording() {
        if (!recording) return;
        recording = false;
        boolean saved = true;
        try {
            recorder.stop();
        } catch (RuntimeException e) {   // nothing was recorded
            saved = false;
        }
        if (saved) {
            release();
            Meta.video(context, video, 0);
            publish(video);
            video = null;
            listener.message("Video saved");
        } else {
            discard();
        }
        if (session != null) session.close();
        session = null;
        startPreview();
    }

    private void release() {
        if (recorder != null) recorder.release();
        recorder = null;
        try {
            if (file != null) file.close();
        } catch (IOException e) {
            Log.w("Gimbal", "close", e);
        }
        file = null;
    }

    private void discard() {
        release();
        if (video != null) context.getContentResolver().delete(video, null, null);
        video = null;
    }

    private void fail(String what, Exception e) {
        Log.e("Gimbal", what, e);
        listener.message(what);
    }
}
