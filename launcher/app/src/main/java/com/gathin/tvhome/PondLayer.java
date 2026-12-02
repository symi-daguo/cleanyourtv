package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.Log;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.Random;

/**
 * A living body of water behind Home, drawn by hand: koi at three depths, light shafts from the surface, bubbles,
 * plants, and a second look altogether for deep water - jellyfish, drifting plankton.
 *
 * <p>Why not a 3D engine with glTF models and skeletal animation: Filament is the right tool on a device with a
 * working GL ES 3.0 driver, and it costs 2-4 MB of library plus model and texture data, with skinning on the GPU.
 * The sets this fork is verified on are an Android 6 VIDAA whose GL driver already throws 0x500 and a 1-2 GB
 * Android 9 box. What buys more of the "real" here is layering, not polygons: a body whose spine carries a
 * travelling sine (the motion a bone chain gives), a radial shade that reads as a round fish rather than a flat
 * leaf, depth by size/alpha/speed, light shafts, and a foreground plane of bubbles. All geometry and shaders - a
 * few hundred KB, no decoders, no textures.
 */
final class PondLayer implements SurfaceHolder.Callback, Runnable {

    private static final String TAG = "TvHome.Pond";
    private static final int TARGET_MS = 33;          // 30 fps: half the CPU of 60, enough for slow water
    private static final int KOI = 10;
    private static final int BUBBLES = 14;
    private static final int MOTES = 26;

    /** Two looks: a warm shallow pond, or cold open water at dusk. */
    static final int THEME_POND = 0;
    static final int THEME_DEEP = 1;

    /** A fish. Depth 0.55 is far (small, dim, slow), 1.0 is close. */
    private static final class Koi {
        float x, y, angle, speed;
        float tailPhase, bodyLength, bodyWidth;
        int hue;
        int kind;           // 0 koi (long), 1 goldfish (round), 2 angelfish (tall), 3 fry (slim)
        float depth;
    }

    private static final class Bubble {
        float x, y, radius, rise, wobble, phase;
    }

    private static final class Mote {
        float x, y, r, phase, drift;
    }

    /** A jellyfish: bell plus trailing arms, deep water only. */
    private static final class Jelly {
        float x, y, r, phase, rise;
        int hue;
    }

    private final SurfaceView view;
    private final Thread thread;
    private final Random random = new Random(20261202L);
    private final int theme;
    private final ArrayList<Koi> koi = new ArrayList<Koi>();
    private final ArrayList<Bubble> bubbles = new ArrayList<Bubble>();
    private final ArrayList<Mote> motes = new ArrayList<Mote>();
    private final ArrayList<Jelly> jellies = new ArrayList<Jelly>();

    private final Paint water = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shade = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fin = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint eye = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint light = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint plant = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Path bodyPath = new Path();
    private final Path tailPath = new Path();
    private final Path rayPath = new Path();
    private final Path plantPath = new Path();
    private final Path jellyPath = new Path();
    private final Path weedPath = new Path();
    /** Weed stalks: x, base y, height, lean, phase. Built once, bent every frame. */
    private float[][] weeds;
    private final RectF tmpRect = new RectF();

    /**
     * Body and bell shades, keyed by size bucket.
     *
     * <p>These used to be built inside the draw loop - one RadialGradient per fish per frame, ten fish at 30 fps
     * is 300 allocations a second, and the set sat at 65 MB because the collector could not keep up. A fish's
     * shade only depends on its length, and lengths repeat, so a handful of shaders serve every fish on screen.
     */
    private final java.util.HashMap<Integer, Shader> bodyShades = new java.util.HashMap<Integer, Shader>();
    private final java.util.HashMap<Integer, Shader> bellShades = new java.util.HashMap<Integer, Shader>();
    private Shader waterShader;
    private Shader[] glowShaders;
    private Shader rayShaderPond;
    private Shader rayShaderDeep;
    private Shader shimmerPond;
    private Shader shimmerDeep;
    private int width, height;
    private volatile boolean running;
    private long startedAt;
    private long lastFrameAt;
    private float foodX = -1f, foodY = -1f;

    private PondLayer(Context ctx, int theme) {
        this.theme = theme;
        view = new SurfaceView(ctx);
        // A surface composites as its own layer and costs no per-frame texture upload. Measured against a
        // TextureView on the Xiaomi box: 60.3 MB against 86.8 MB for the same scene.
        view.setZOrderOnTop(false);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        view.getHolder().addCallback(this);
        thread = new Thread(this, "pond");
        thread.setDaemon(true);
    }

    static PondLayer attach(Context ctx, FrameLayout root, int index, boolean on, int theme) {
        if (!on) return null;
        PondLayer layer = new PondLayer(ctx, theme);
        root.addView(layer.view, Math.max(0, index), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return layer;
    }

    void stop() {
        running = false;
        thread.interrupt();
    }

    private boolean deep() {
        return theme == THEME_DEEP;
    }

    // ---- surface ----

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        if (!running) {
            running = true;
            startedAt = SystemClock.uptimeMillis();
            thread.start();
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
        if (w == width && h == height) return;
        width = w;
        height = h;
        buildScenery();
        seedAll();
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        running = false;
    }

    /** Gradients and plant paths, built once per surface size. Close stops, so the fall reads smooth, not banded. */
    private void buildScenery() {
        if (deep()) {
            waterShader = new LinearGradient(0, 0, 0, height,
                    new int[]{0xFF0A2438, 0xFF08202F, 0xFF051520, 0xFF01080E},
                    new float[]{0f, 0.32f, 0.68f, 1f}, Shader.TileMode.CLAMP);
        } else {
            waterShader = new LinearGradient(0, 0, 0, height,
                    new int[]{0xFF0A4A55, 0xFF0D5C66, 0xFF0A4C56, 0xFF062430},
                    new float[]{0f, 0.30f, 0.68f, 1f}, Shader.TileMode.CLAMP);
        }
        int[] pondTints = {0x2A3FD0D8, 0x2433BFC8, 0x1E5FD4CC, 0x1A2FA8B8};
        int[] deepTints = {0x1E2A7EC0, 0x182260A8, 0x14204E88, 0x10183868};
        int[] tints = deep() ? deepTints : pondTints;
        glowShaders = new Shader[4];
        for (int i = 0; i < glowShaders.length; i++) {
            float r = Math.max(width, height) * (0.24f + i * 0.07f);
            glowShaders[i] = new RadialGradient(0, 0, r,
                    new int[]{tints[i], 0x00000000}, new float[]{0f, 1f}, Shader.TileMode.CLAMP);
        }
        // Shafts, shimmer: two shaders each, built here rather than per frame.
        rayShaderPond = new LinearGradient(0, 0, 0, height,
                new int[]{0x1AFFF4C8, 0x04000000}, new float[]{0f, 1f}, Shader.TileMode.CLAMP);
        rayShaderDeep = new LinearGradient(0, 0, 0, height,
                new int[]{0x1690D8FF, 0x04000000}, new float[]{0f, 1f}, Shader.TileMode.CLAMP);
        shimmerPond = new LinearGradient(0, 0, 0, height * 0.16f,
                new int[]{0x1EFFFFFF, 0x00000000}, new float[]{0f, 1f}, Shader.TileMode.CLAMP);
        shimmerDeep = new LinearGradient(0, 0, 0, height * 0.16f,
                new int[]{0x1460C0FF, 0x00000000}, new float[]{0f, 1f}, Shader.TileMode.CLAMP);
        // Weed beds along the floor: a pond without plants reads as an empty aquarium.
        weeds = new float[11][];
        for (int i = 0; i < weeds.length; i++) {
            float x = width * (0.03f + i * 0.094f) + (i % 2 == 0 ? 0 : width * 0.022f);
            float h = height * (0.16f + (i % 4) * 0.075f + random.nextFloat() * 0.05f);
            weeds[i] = new float[]{x, height * (1.0f + 0.02f * (i % 3)), h,
                    0.10f + random.nextFloat() * 0.16f, random.nextFloat() * 6.28f};
        }
        plantPath.reset();
        if (!deep()) {
            for (int i = 0; i < 9; i++) {
                float cx = width * (0.04f + i * 0.115f) + (i % 2 == 0 ? 0 : width * 0.03f);
                float cy = height * (0.98f + (i % 3) * 0.015f);
                plantPath.addCircle(cx, cy, width * (0.055f + (i % 4) * 0.012f), Path.Direction.CW);
            }
        }
    }

    private void seedAll() {
        koi.clear();
        int[] hues = {0, 1, 0, 2, 3, 4, 1, 0, 2, 4};
        for (int i = 0; i < KOI; i++) {
            Koi k = new Koi();
            // Three depth bands: far ones smaller, dimmer and slower, which is what gives the picture a bottom.
            k.depth = 0.55f + (i % 3) * 0.22f;
            k.x = width * (0.12f + random.nextFloat() * 0.76f);
            k.y = height * (0.22f + random.nextFloat() * 0.58f);
            k.angle = random.nextFloat() * 360f;
            k.speed = (14f + random.nextFloat() * 12f) * k.depth;
            // 45-75 px at 1080p read as specks, not fish: the base is larger and depth only narrows the range,
            // so a far fish is still recognisably a fish and a near one fills the eye.
            k.bodyLength = height * (0.062f + random.nextFloat() * 0.042f) * (0.62f + 0.38f * k.depth);
            k.kind = i % 4;
            if (k.kind == 1) k.bodyLength *= 0.82f;
            if (k.kind == 2) k.bodyWidth = k.bodyLength * 0.52f;
            else if (k.kind == 1) k.bodyWidth = k.bodyLength * 0.48f;
            else if (k.kind == 3) k.bodyWidth = k.bodyLength * 0.26f;
            else k.bodyWidth = k.bodyLength * 0.33f;
            k.tailPhase = random.nextFloat() * 6.28f;
            k.hue = hues[i % hues.length];
            koi.add(k);
        }
        bubbles.clear();
        for (int i = 0; i < BUBBLES; i++) {
            Bubble b = new Bubble();
            b.x = random.nextFloat() * width;
            b.y = random.nextFloat() * height;
            b.radius = height * (0.0022f + random.nextFloat() * 0.005f);
            b.rise = height * (0.012f + random.nextFloat() * 0.03f);
            b.wobble = width * (0.002f + random.nextFloat() * 0.006f);
            b.phase = random.nextFloat() * 6.28f;
            bubbles.add(b);
        }
        motes.clear();
        for (int i = 0; i < MOTES; i++) {
            Mote m = new Mote();
            m.x = random.nextFloat() * width;
            m.y = random.nextFloat() * height;
            m.r = height * (0.0012f + random.nextFloat() * 0.0022f);
            m.phase = random.nextFloat() * 6.28f;
            m.drift = 0.1f + random.nextFloat() * 0.25f;
            motes.add(m);
        }
        jellies.clear();
        if (deep()) {
            for (int i = 0; i < 4; i++) {
                Jelly j = new Jelly();
                j.x = width * (0.15f + random.nextFloat() * 0.7f);
                j.y = height * (0.2f + random.nextFloat() * 0.6f);
                j.r = height * (0.018f + random.nextFloat() * 0.02f);
                j.phase = random.nextFloat() * 6.28f;
                j.rise = height * (0.004f + random.nextFloat() * 0.008f);
                j.hue = i % 2;
                jellies.add(j);
            }
        }
    }

    // ---- the loop ----

    @Override
    public void run() {
        while (running) {
            long frameStart = SystemClock.uptimeMillis();
            float dt = lastFrameAt == 0 ? 0.033f : Math.min(0.1f, (frameStart - lastFrameAt) / 1000f);
            lastFrameAt = frameStart;
            Canvas canvas = null;
            try {
                canvas = view.getHolder().lockCanvas();
                if (canvas != null && width > 0 && height > 0) {
                    step(dt);
                    draw(canvas);
                }
            } catch (Exception e) {
                Log.w(TAG, "pond frame skipped: " + e.getMessage());
            } finally {
                if (canvas != null) {
                    try {
                        view.getHolder().unlockCanvasAndPost(canvas);
                    } catch (Exception ignored) {
                    }
                }
            }
            long sleep = TARGET_MS - (SystemClock.uptimeMillis() - frameStart);
            if (sleep > 0) SystemClock.sleep(sleep);
        }
    }

    private void step(float dt) {
        boolean eating = foodX >= 0 && !deep();
        for (Koi k : koi) {
            if (eating) {
                float want = (float) Math.toDegrees(Math.atan2(foodY - k.y, foodX - k.x));
                k.angle = turn(k.angle, want, (70f + 40f * k.depth) * dt);
                k.speed = Math.min(k.speed + 30f * dt, 62f * k.depth);
            } else {
                float margin = height * 0.10f;
                if (k.x < margin || k.x > width - margin || k.y < margin || k.y > height - margin) {
                    float want = (float) Math.toDegrees(Math.atan2(height / 2f - k.y, width / 2f - k.x));
                    k.angle = turn(k.angle, want, 45f * dt);
                }
                k.speed += (18f * k.depth - k.speed) * dt * 0.8f;
                if (random.nextFloat() < dt * 0.3f) k.angle += (random.nextFloat() - 0.5f) * 34f;
            }
            double rad = Math.toRadians(k.angle);
            k.x += (float) Math.cos(rad) * k.speed * dt;
            k.y += (float) Math.sin(rad) * k.speed * dt;
            k.x = wrap(k.x, -k.bodyLength, width + k.bodyLength);
            k.y = clamp(k.y, -k.bodyLength, height + k.bodyLength);
            // A travelling wave down the spine: what a chain of bones would produce, for the cost of a sine.
            k.tailPhase += dt * (4.6f + k.speed * 0.09f);
        }
        for (Bubble b : bubbles) {
            b.y -= b.rise * dt;
            b.phase += dt * 1.6f;
            if (b.y < -b.radius * 4) {
                b.y = height + b.radius * 4;
                b.x = random.nextFloat() * width;
            }
        }
        for (Mote m : motes) {
            m.y -= m.drift * height * dt * 0.02f;
            m.phase += dt * 0.7f;
            if (m.y < 0) {
                m.y = height;
                m.x = random.nextFloat() * width;
            }
        }
        for (Jelly j : jellies) {
            j.y -= j.rise * dt;
            j.phase += dt * 0.9f;
            if (j.y < -j.r * 6) {
                j.y = height + j.r * 4;
                j.x = random.nextFloat() * width;
            }
        }
    }

    private static float wrap(float v, float lo, float hi) {
        float span = hi - lo;
        if (span <= 0) return v;
        while (v < lo) v += span;
        while (v > hi) v -= span;
        return v;
    }

    private static float turn(float from, float to, float maxStep) {
        float diff = ((to - from + 540f) % 360f) - 180f;
        if (Math.abs(diff) <= maxStep) return to;
        return from + Math.signum(diff) * maxStep;
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }

    // ---- drawing ----

    private void draw(Canvas c) {
        long now = SystemClock.uptimeMillis() - startedAt;
        float t = now / 1000f;

        water.setShader(waterShader);
        c.drawRect(0, 0, width, height, water);

        // Light shafts: wide, soft and leaning, breathing in width. The cheapest thing that makes a flat gradient
        // read as water with a surface above it.
        light.setShader(deep() ? rayShaderDeep : rayShaderPond);
        int rays = deep() ? 3 : 4;
        for (int i = 0; i < rays; i++) {
            float baseX = width * (0.12f + i * (0.76f / rays)) + (float) Math.sin(t * 0.13f + i) * width * 0.03f;
            float lean = width * (0.10f + 0.03f * (i % 2));
            float halfW = width * (0.035f + 0.012f * (float) Math.sin(t * 0.21f + i * 1.3f));
            // Soft edge: a wide, very faint copy under the shaft. A single quad has a hard trapezoid edge that
            // reads as a lit shape rather than light.
            for (int pass = 0; pass < 2; pass++) {
                float spread = pass == 0 ? 1f : 2.1f;
                float alpha = pass == 0 ? 1f : 0.42f;
                rayPath.reset();
                rayPath.moveTo(baseX - halfW * spread, 0);
                rayPath.lineTo(baseX + halfW * spread, 0);
                rayPath.lineTo(baseX + lean + halfW * 1.7f * spread, height);
                rayPath.lineTo(baseX + lean - halfW * 1.7f * spread, height);
                rayPath.close();
                light.setAlpha((int) (255 * alpha));
                c.drawPath(rayPath, light);
            }
        }
        light.setAlpha(255);
        light.setShader(null);

        // Glow pools on four different periods, so the light never visibly repeats.
        for (int i = 0; i < glowShaders.length; i++) {
            float px = width * (0.5f + 0.40f * (float) Math.sin(t * (0.10f + i * 0.03f) + i * 1.7f));
            float py = height * (0.5f + 0.32f * (float) Math.cos(t * (0.08f + i * 0.04f) + i * 2.3f));
            light.setShader(glowShaders[i]);
            c.save();
            c.translate(px, py);
            c.drawCircle(0, 0, Math.max(width, height) * (0.24f + i * 0.07f), light);
            c.restore();
        }
        light.setShader(null);

        if (deep()) for (Jelly j : jellies) drawJelly(c, j);

        // Plankton: the water is never empty.
        for (Mote m : motes) {
            int a = (int) (60 + 50 * Math.sin(m.phase));
            light.setShader(null);
            light.setColor(Color.argb(Math.max(20, a), deep() ? 150 : 210, deep() ? 220 : 240, 255));
            light.setStyle(Paint.Style.FILL);
            c.drawCircle(m.x + (float) Math.sin(m.phase) * width * 0.004f, m.y, m.r, light);
        }

        if (!deep()) {
            drawWeeds(c, t);
            plant.setStyle(Paint.Style.FILL);
            plant.setColor(0x2E34A06A);
            c.drawPath(plantPath, plant);
        }

        // Fish, far band first so nearer ones overlap them.
        for (int band = 0; band < 3; band++) {
            for (Koi k : koi) {
                if (Math.round((k.depth - 0.55f) / 0.22f) == band) drawKoi(c, k);
            }
        }

        // Bubbles in front: the foreground plane is what sells the depth.
        for (Bubble b : bubbles) drawBubble(c, b);

        // Surface shimmer along the top edge.
        light.setShader(deep() ? shimmerDeep : shimmerPond);
        c.drawRect(0, 0, width, height * 0.16f, light);
        light.setShader(null);
    }

    private void drawKoi(Canvas c, Koi k) {
        c.save();
        c.translate(k.x, k.y);
        c.rotate(k.angle);
        float len = k.bodyLength;
        float wid = k.bodyWidth;
        float swing = (float) Math.sin(k.tailPhase) * (0.34f + 0.14f * k.depth);

        // Tail behind the body, with a travelling wave so it lags the body the way a real one does.
        tailPath.reset();
        float tailLen = k.kind == 2 ? 0.95f : k.kind == 1 ? 0.90f : 0.82f;
        // A forked tail: two blades that meet in a notch, not a solid triangle. The notch is what reads as silk
        // in water rather than a paper fin.
        tailPath.moveTo(-len * 0.44f, 0);
        tailPath.quadTo(-len * 0.64f, -wid * 0.30f + swing * wid * 1.0f,
                -len * tailLen, -wid * 0.66f + swing * wid * 1.3f);
        tailPath.quadTo(-len * 0.72f, -wid * 0.10f + swing * wid * 0.6f,
                -len * (tailLen - 0.10f), swing * wid * 0.7f);
        tailPath.quadTo(-len * 0.72f, wid * 0.10f + swing * wid * 0.6f,
                -len * tailLen, wid * 0.66f + swing * wid * 1.3f);
        tailPath.quadTo(-len * 0.64f, wid * 0.30f + swing * wid * 1.0f, -len * 0.44f, 0);
        tailPath.close();
        fin.setStyle(Paint.Style.FILL);
        fin.setColor(finColor(k.hue, k.depth));
        c.drawPath(tailPath, fin);

        // Side (and, for the angelfish, dorsal) fins.
        fin.setColor(withAlpha(finColor(k.hue, k.depth), 130));
        c.save();
        c.rotate(-16f);
        tmpRect.set(-len * 0.18f, wid * 0.26f, len * 0.04f, wid * 0.78f);
        c.drawOval(tmpRect, fin);
        c.restore();
        if (k.kind == 2) {
            tmpRect.set(-len * 0.20f, -wid * 0.95f, len * 0.24f, -wid * 0.20f);
            c.drawOval(tmpRect, fin);
        }

        // Body: two cubics with a spine offset, so the whole fish curves as it swims.
        float bend = swing * len * 0.06f;
        bodyPath.reset();
        bodyPath.moveTo(-len * 0.48f, 0);
        bodyPath.cubicTo(-len * 0.20f, -wid * 0.66f + bend, len * 0.20f, -wid * 0.58f + bend * 0.4f, len * 0.50f, 0);
        bodyPath.cubicTo(len * 0.20f, wid * 0.58f + bend * 0.4f, -len * 0.20f, wid * 0.66f + bend, -len * 0.48f, 0);
        bodyPath.close();
        body.setStyle(Paint.Style.FILL);
        body.setColor(bodyColor(k.hue, k.depth));
        c.drawPath(bodyPath, body);

        // Radial shade: dark back, pale belly. This is what stops a fish reading as a flat leaf.
        shade.setShader(bodyShade(len, wid));
        c.drawPath(bodyPath, shade);
        shade.setShader(null);

        if (k.hue == 0) {
            shade.setColor(withAlpha(0xFFFFFFFF, 150));
            c.save();
            c.scale(0.72f, 0.38f);
            c.drawPath(bodyPath, shade);
            c.restore();
        }

        // Lateral line: the one detail that makes a flat fill read as a fish body rather than a shape.
        shade.setShader(null);
        shade.setColor(withAlpha(0xFFFFFFFF, 46));
        shade.setStyle(Paint.Style.STROKE);
        shade.setStrokeWidth(Math.max(1f, wid * 0.05f));
        rayPath.reset();
        rayPath.moveTo(len * 0.34f, wid * 0.02f);
        rayPath.quadTo(0, wid * 0.10f + bend * 0.5f, -len * 0.40f, bend * 0.8f);
        c.drawPath(rayPath, shade);
        shade.setStyle(Paint.Style.FILL);

        float eyeR = Math.max(1.6f, wid * 0.11f);
        eye.setColor(0xE0101820);
        c.drawCircle(len * 0.31f, -wid * 0.17f, eyeR, eye);
        c.drawCircle(len * 0.31f, wid * 0.17f, eyeR, eye);
        eye.setColor(0xAAFFFFFF);
        c.drawCircle(len * 0.31f + eyeR * 0.3f, -wid * 0.17f - eyeR * 0.3f, eyeR * 0.34f, eye);

        c.restore();
    }

    /** Weed blades: one quadratic per stalk, its tip swung by a slow sine, thicker and darker at the base. */
    private void drawWeeds(Canvas c, float t) {
        if (weeds == null) return;
        for (int i = 0; i < weeds.length; i++) {
            float[] w = weeds[i];
            float baseX = w[0], baseY = w[1], h = w[2], lean = w[3], phase = w[4];
            float sway = (float) Math.sin(t * 0.55f + phase) * width * 0.018f;
            for (int blade = 0; blade < 2; blade++) {
                float spread = (blade == 0 ? -1f : 1f) * width * 0.012f;
                weedPath.reset();
                weedPath.moveTo(baseX + spread, baseY);
                weedPath.quadTo(baseX + spread + lean * h * 0.5f + sway * 0.5f, baseY - h * 0.55f,
                        baseX + spread + lean * h + sway, baseY - h);
                plant.setStyle(Paint.Style.STROKE);
                plant.setStrokeWidth(Math.max(1.5f, width * 0.0035f));
                plant.setColor(0x552E8F63);
                c.drawPath(weedPath, plant);
            }
        }
        plant.setStyle(Paint.Style.FILL);
    }

    /** The body's back-to-belly shade, cached per 8 px length bucket. */
    private Shader bodyShade(float len, float wid) {
        int key = Math.max(1, Math.round(len / 8f));
        Shader cached = bodyShades.get(key);
        if (cached != null) return cached;
        float l = key * 8f;
        Shader built = new RadialGradient(0, -l * 0.032f, l * 0.55f,
                new int[]{withAlpha(0xFFFFFFFF, 52), 0x00000000, 0x55000000},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        bodyShades.put(key, built);
        return built;
    }

    /** The jellyfish bell's glow, cached per 8 px radius and tint. */
    private Shader bellShade(float r, int hue) {
        int key = Math.max(1, Math.round(r / 8f)) * 2 + (hue == 0 ? 1 : 0);
        Shader cached = bellShades.get(key);
        if (cached != null) return cached;
        float rr = (key / 2) * 8f;
        Shader built = new RadialGradient(0, 0, Math.max(8f, rr),
                new int[]{hue == 0 ? 0x66B48CFF : 0x6680E0FF, 0x00000000},
                new float[]{0.35f, 1f}, Shader.TileMode.CLAMP);
        bellShades.put(key, built);
        return built;
    }

    private void drawBubble(Canvas c, Bubble b) {
        float x = b.x + (float) Math.sin(b.phase) * b.wobble;
        light.setStyle(Paint.Style.STROKE);
        light.setStrokeWidth(Math.max(1f, b.radius * 0.45f));
        light.setColor(deep() ? 0x4460C8FF : 0x55CFEFF5);
        c.drawCircle(x, b.y, b.radius, light);
        light.setStyle(Paint.Style.FILL);
        light.setColor(0x99FFFFFF);
        c.drawCircle(x - b.radius * 0.32f, b.y - b.radius * 0.34f, b.radius * 0.26f, light);
    }

    private void drawJelly(Canvas c, Jelly j) {
        float pulse = 1f + 0.10f * (float) Math.sin(j.phase);
        float r = j.r * pulse;
        jellyPath.reset();
        tmpRect.set(-r, -r * 0.62f, r, r * 0.62f);
        jellyPath.addArc(tmpRect, 180f, 180f);
        jellyPath.quadTo(0, r * 0.30f, -r, -r * 0.02f);
        jellyPath.close();
        c.save();
        c.translate(j.x, j.y);
        light.setStyle(Paint.Style.FILL);
        light.setShader(bellShade(r, j.hue));
        c.drawPath(jellyPath, light);
        light.setShader(null);
        light.setStyle(Paint.Style.STROKE);
        light.setStrokeWidth(Math.max(1.2f, r * 0.06f));
        for (int i = 0; i < 4; i++) {
            float ax = -r * 0.6f + i * (r * 0.4f);
            float sway = (float) Math.sin(j.phase + i * 0.8f) * r * 0.22f;
            rayPath.reset();
            rayPath.moveTo(ax, r * 0.16f);
            rayPath.quadTo(ax + sway, r * 0.9f, ax + sway * 1.6f, r * 1.7f);
            light.setColor(withAlpha((j.hue == 0 ? 0xFFB48CFF : 0xFF80E0FF), 90));
            c.drawPath(rayPath, light);
        }
        light.setStyle(Paint.Style.FILL);
        c.restore();
    }

    /** Depth dims towards the water's own colour: far fish are mixed into it. */
    private int bodyColor(int hue, float depth) {
        int base;
        switch (hue) {
            case 1: base = 0xFFE06A1E; break;
            case 2: base = 0xFF1B1F26; break;
            case 3: base = 0xFFD9A62E; break;
            case 4: base = 0xFFF0EDE6; break;
            default: base = 0xFFE8402E; break;
        }
        return blend(base, deep() ? 0xFF0A2438 : 0xFF0C3F48, Math.min(0.42f, (1f - depth) * 0.8f));
    }

    private int finColor(int hue, float depth) {
        int base;
        switch (hue) {
            case 1: base = 0xFFF0924A; break;
            case 2: base = 0xFF3A4048; break;
            case 3: base = 0xFFEBC65C; break;
            case 4: base = 0xFFFFFFFF; break;
            default: base = 0xFFF26A55; break;
        }
        return blend(base, deep() ? 0xFF0A2438 : 0xFF0C3F48, Math.min(0.45f, (1f - depth) * 0.85f));
    }

    private static int blend(int a, int b, float k) {
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        int r = (int) (ar + (br - ar) * k);
        int g = (int) (ag + (bg - ag) * k);
        int bl = (int) (ab + (bb - ab) * k);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    // ---- interaction ----

    /** A direction was pressed: the fish head that way and a crumb lands. The key itself is never consumed. */
    void steer(int dx, int dy) {
        if (width <= 0) return;
        if (foodX < 0) {
            foodX = width / 2f;
            foodY = height / 2f;
        }
        foodX = clamp(foodX + dx * width * 0.12f, width * 0.06f, width * 0.94f);
        foodY = clamp(foodY + dy * height * 0.12f, height * 0.10f, height * 0.90f);
    }
}
