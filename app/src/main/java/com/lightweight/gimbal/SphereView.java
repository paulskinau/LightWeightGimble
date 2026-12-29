package com.lightweight.gimbal;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.opengl.GLES30;
import android.opengl.GLSurfaceView;
import android.opengl.GLUtils;
import android.os.SystemClock;
import android.util.Log;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * A 360 photo seen from inside: drag to look around, pinch to zoom. The graphics chip works out,
 * for each point of the screen, which way it looks and so which point of the photo it shows.
 */
final class SphereView extends GLSurfaceView implements GLSurfaceView.Renderer {
    private static final String CORNERS = "#version 300 es\n"
            + "in vec2 corner;\n"
            + "uniform vec2 reach;\n"
            + "out vec3 ray;\n"
            + "void main() {\n"
            + "    ray = vec3(corner * reach, 1.0);\n"
            + "    gl_Position = vec4(corner, 0.0, 1.0);\n"
            + "}\n";

    private static final String POINTS = "#version 300 es\n"
            + "precision highp float;\n"
            + "in vec3 ray;\n"
            + "uniform sampler2D photo;\n"
            + "uniform vec2 look;\n" // yaw and pitch
            + "uniform vec4 area;\n" // where the photo lies: left, top, width, height
            + "out vec4 colour;\n"
            + "void main() {\n"
            + "    vec2 c = cos(look), s = sin(look);\n"
            + "    vec3 t = vec3(ray.x, ray.y * c.y + ray.z * s.y, ray.z * c.y - ray.y * s.y);\n"
            + "    vec3 d = vec3(t.x * c.x + t.z * s.x, t.y, t.z * c.x - t.x * s.x);\n"
            + "    vec2 at = vec2(atan(d.x, d.z) / 6.2831853 + 0.5, 0.5 - atan(d.y, length(d.xz)) / 3.14159265);\n"
            + "    at = (at - area.xy) / area.zw;\n"
            + "    bool outside = any(lessThan(at, vec2(-0.0001))) || any(greaterThan(at, vec2(1.0001)));\n"
            + "    colour = outside ? vec4(0.0, 0.0, 0.0, 1.0) : texture(photo, at);\n"
            + "}\n";

    private final ContentResolver resolver;
    private final Uri uri;
    private final Sphere sphere; // guarded by itself: fingers move it, the drawing thread reads it
    private final Runnable failed;
    private final GestureDetector drag;
    private final ScaleGestureDetector pinch;
    private final FloatBuffer corners = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder())
            .asFloatBuffer().put(new float[] { -1, -1, 1, -1, -1, 1, 1, 1 });

    // The drawing thread's.
    private int reachAt, lookAt;
    private boolean loaded;

    // Carrying on after a flick, in pixels a second.
    private float speedX, speedY;
    private long glided;
    private final Runnable glide = new Runnable() {
        @Override public void run() {
            long now = SystemClock.uptimeMillis();
            float seconds = (now - glided) / 1000f;
            glided = now;
            move(speedX * seconds, speedY * seconds);
            float left = (float) Math.exp(-seconds / 0.3f);
            speedX *= left;
            speedY *= left;
            if (Math.hypot(speedX, speedY) > 40) postOnAnimation(this);
        }
    };

    /** failed is run, on the main thread, if the photo cannot be shown. */
    SphereView(Context context, Uri uri, Sphere sphere, Runnable failed) {
        super(context);
        this.resolver = context.getContentResolver();
        this.uri = uri;
        this.sphere = sphere;
        this.failed = failed;
        setEGLContextClientVersion(3);
        setRenderer(this);
        setRenderMode(RENDERMODE_WHEN_DIRTY);

        drag = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) {
                removeCallbacks(glide);
                return true;
            }
            @Override public boolean onScroll(MotionEvent from, MotionEvent to, float backX, float backY) {
                move(-backX, -backY);
                return true;
            }
            @Override public boolean onFling(MotionEvent from, MotionEvent to, float x, float y) {
                speedX = x;
                speedY = y;
                glided = SystemClock.uptimeMillis();
                postOnAnimation(glide);
                return true;
            }
        });
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) {
                synchronized (sphere) { sphere.zoom(d.getScaleFactor()); }
                requestRender();
                return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        pinch.onTouchEvent(e);
        drag.onTouchEvent(e);
        return true;
    }

    private void move(float right, float down) {
        synchronized (sphere) { sphere.drag(right, down); }
        requestRender();
    }

    // ---- drawing, on its own thread ----

    @Override
    public void onSurfaceCreated(GL10 unused, EGLConfig config) {
        loaded = false;
        int program = GLES30.glCreateProgram();
        GLES30.glAttachShader(program, shader(GLES30.GL_VERTEX_SHADER, CORNERS));
        GLES30.glAttachShader(program, shader(GLES30.GL_FRAGMENT_SHADER, POINTS));
        GLES30.glBindAttribLocation(program, 0, "corner");
        GLES30.glLinkProgram(program);
        GLES30.glUseProgram(program);
        reachAt = GLES30.glGetUniformLocation(program, "reach");
        lookAt = GLES30.glGetUniformLocation(program, "look");
        GLES30.glUniform4f(GLES30.glGetUniformLocation(program, "area"), (float) sphere.left,
                (float) sphere.top, (float) sphere.width, (float) sphere.height);
        GLES30.glEnableVertexAttribArray(0);
        corners.position(0);
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, corners);
        load();
    }

    private static int shader(int type, String source) {
        int shader = GLES30.glCreateShader(type);
        GLES30.glShaderSource(shader, source);
        GLES30.glCompileShader(shader);
        String log = GLES30.glGetShaderInfoLog(shader);
        if (!log.isEmpty()) Log.w("Gimbal", "360 view: " + log);
        return shader;
    }

    private void load() {
        int[] most = new int[1], texture = new int[1];
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, most, 0);
        try {
            Bitmap photo = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri),
                    (decoder, info, source) -> {
                        // In memory the graphics chip can be handed, and no bigger than it takes.
                        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                        int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                        double by = Math.min(1, (double) most[0] / Math.max(w, h));
                        if (by < 1) decoder.setTargetSize((int) (w * by), (int) (h * by));
                    });
            GLES30.glGenTextures(1, texture, 0);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture[0]);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
            // All the way round, the right edge of the photo meets the left.
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S,
                    sphere.width > 0.999 ? GLES30.GL_REPEAT : GLES30.GL_CLAMP_TO_EDGE);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, photo, 0);
            photo.recycle();
            int error = GLES30.glGetError();
            if (error != GLES30.GL_NO_ERROR) throw new IllegalStateException("Graphics error " + error);
            loaded = true;
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            Log.w("Gimbal", "360 view could not show " + uri, e);
            post(failed);
        }
    }

    @Override
    public void onSurfaceChanged(GL10 unused, int width, int height) {
        GLES30.glViewport(0, 0, width, height);
        synchronized (sphere) { sphere.shape(width, height); }
    }

    @Override
    public void onDrawFrame(GL10 unused) {
        GLES30.glClearColor(0, 0, 0, 1);
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT);
        if (!loaded) return;
        synchronized (sphere) {
            double[] reach = sphere.reach();
            GLES30.glUniform2f(reachAt, (float) reach[0], (float) reach[1]);
            GLES30.glUniform2f(lookAt, (float) sphere.yaw, (float) sphere.pitch);
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
    }
}
