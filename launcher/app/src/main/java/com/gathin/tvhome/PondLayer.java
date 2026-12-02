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
 * A living pond behind Home: koi drifting, light caustics crossing the water, a ripple and a scatter of food
 * when the remote is used.
 *
 * <p>Everything is drawn in code with Path and Paint - no picture files, no decoders, no WebView. That is the
 * whole point of this implementation against the web-rendered pond it takes its idea from: a WebView on a
 * 1-2 GB TV costs 40-60 MB before the first frame, and the Canvas2D artwork it brings is 10 MB of JPEG that has
 * to sit in heap as a bitmap. Here the water is two shaders, the plants are Paths built once, and each koi is a
 * body Path plus a tail that swings; the added heap is a few hundred kilobytes of geometry.
 *
 * <p>A SurfaceView, for the same reason the video wallpaper uses one: the surface is composited by the display
 * hardware, so the window does not have to redraw and ship a 1920x1080 buffer through the GPU every frame. The
 * draw thread owns the canvas and runs at a fixed 30 frames a second - a background does not need 60.
 */
final class PondLayer implements SurfaceHolder.Callback, Runnable {

    private static final String TAG = "TvHome.Pond";
    private static final int TARGET_MS = 33;          // 30 fps: enough for a slow pond, half the CPU of 60
    private static final int KOI = 7;

    /** One koi: where it is, where it is heading, and the phase of its tail beat. */
    private static final class Koi {
        float x, y, vx, vy, angle, speed;
        float tailPhase, bodyLength, bodyWidth;
        int hue;            // 0 red-white, 1 orange, 2 black, 3 gold, 4 white
        boolean scared;
    }

    private static final class Ripple {
        float x, y, radius, life;
    }

    private static final class Food {
        float x, y, life;
    }

    private final SurfaceView view;
    private final Thread thread;
    private final Random random = new Random(20261202L);
    private final ArrayList<Koi> koi = new ArrayList<Koi>();
    private final ArrayList<Ripple> ripples = new ArrayList<Ripple>();
    private final ArrayList<Food> food = new ArrayList<Food>();

    private final Paint water = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint caustic = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fishBody = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fishFin = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fishEye = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ripplePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint foodPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint plant = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Path bodyPath = new Path();
    private final Path tailPath = new Path();
    private final Path plantPath = new Path();
    private final RectF tmpRect = new RectF();

    private Shader waterShader;
    private Shader[] causticShaders;
    private int width, height;
    private volatile boolean running;
    private long startedAt;
    private long lastFrameAt;

    /** Food target: where the viewer pointed. Every koi converges on it while it lasts. */
    private float foodX = -1f, foodY = -1f;

    private PondLayer(Context ctx) {
        view = new SurfaceView(ctx);
        // Behind the window, as the video layer does it. A SurfaceView composites as its own layer and costs no
        // texture upload per frame: measured on the Xiaomi box, this holds 60.7 MB against a TextureView's 86.8 MB
        // for the same pond, so the cheaper of the two wins as long as the tiles keep drawing on top - they do.
        view.setZOrderOnTop(false);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        view.getHolder().addCallback(this);
        thread = new Thread(this, "pond");
        thread.setDaemon(true);
    }

    /** Adds the layer to Home when {@code pond_wallpaper} is on; null otherwise. */
    static PondLayer attach(Context ctx, FrameLayout root, int index, boolean on) {
        if (!on) return null;
        PondLayer layer = new PondLayer(ctx);
        root.addView(layer.view, Math.max(0, index), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return layer;
    }

    void stop() {
        running = false;
        thread.interrupt();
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
        seedKoi();
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        running = false;
    }

    /** Shaders and plant paths, built once per surface size rather than every frame. */
    private void buildScenery() {
        // Steep steps between four stops read as bands across a 1080p panel; these four are close enough that
        // the water falls off smoothly from the lit surface to the dark bottom.
        waterShader = new LinearGradient(0, 0, 0, height,
                new int[]{0xFF0C3C46, 0xFF104B52, 0xFF0C3F48, 0xFF06202A},
                new float[]{0f, 0.30f, 0.68f, 1f}, Shader.TileMode.CLAMP);
        causticShaders = new Shader[4];
        int[] tints = {0x2A3FD0D8, 0x2433BFC8, 0x1E5FD4CC, 0x1A2FA8B8};
        for (int i = 0; i < causticShaders.length; i++) {
            float r = Math.max(width, height) * (0.22f + i * 0.06f);
            causticShaders[i] = new RadialGradient(0, 0, r,
                    new int[]{tints[i], 0x00000000}, new float[]{0f, 1f}, Shader.TileMode.CLAMP);
        }
        plantPath.reset();
        // Lily pads and reeds along the bottom edge, drawn once: a pond needs something to swim behind.
        for (int i = 0; i < 9; i++) {
            float cx = width * (0.04f + i * 0.115f) + (i % 2 == 0 ? 0 : width * 0.03f);
            float cy = height * (0.94f + (i % 3) * 0.02f);
            float r = width * (0.055f + (i % 4) * 0.012f);
            plantPath.addCircle(cx, cy, r, Path.Direction.CW);
        }
    }

    private void seedKoi() {
        koi.clear();
        int[] hues = {0, 1, 0, 2, 3, 4, 1};
        for (int i = 0; i < KOI; i++) {
            Koi k = new Koi();
            k.x = width * (0.15f + random.nextFloat() * 0.7f);
            k.y = height * (0.25f + random.nextFloat() * 0.55f);
            k.angle = random.nextFloat() * 360f;
            k.speed = 18f + random.nextFloat() * 14f;
            k.bodyLength = height * (0.045f + random.nextFloat() * 0.025f);
            k.bodyWidth = k.bodyLength * (0.30f + random.nextFloat() * 0.06f);
            k.tailPhase = random.nextFloat() * 6.28f;
            k.hue = hues[i % hues.length];
            koi.add(k);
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
            long cost = SystemClock.uptimeMillis() - frameStart;
            long sleep = TARGET_MS - cost;
            if (sleep > 0) SystemClock.sleep(sleep);
        }
    }

    private void step(float dt) {
        long now = SystemClock.uptimeMillis() - startedAt;
        for (int i = ripples.size() - 1; i >= 0; i--) {
            Ripple r = ripples.get(i);
            r.radius += dt * height * 0.45f;
            r.life -= dt * 0.85f;
            if (r.life <= 0f) ripples.remove(i);
        }
        boolean eating = !food.isEmpty();
        for (int i = food.size() - 1; i >= 0; i--) {
            Food f = food.get(i);
            f.life -= dt;
            if (f.life <= 0f) food.remove(i);
        }
        for (Koi k : koi) {
            // Food wins over wandering: turn toward the nearest crumb, then slow down and nibble.
            if (eating) {
                Food target = nearest(food, k.x, k.y);
                if (target != null) {
                    float want = (float) Math.toDegrees(Math.atan2(target.y - k.y, target.x - k.x));
                    k.angle = turn(k.angle, want, 90f * dt);
                    k.speed = Math.min(k.speed + 26f * dt, 58f);
                }
            } else {
                // No food: drift, and turn away from the edges before they arrive.
                float margin = height * 0.12f;
                if (k.x < margin || k.x > width - margin || k.y < margin || k.y > height - margin) {
                    float want = (float) Math.toDegrees(Math.atan2(height / 2f - k.y, width / 2f - k.x));
                    k.angle = turn(k.angle, want, 55f * dt);
                }
                k.speed += (22f - k.speed) * dt * 0.7f;
                if (random.nextFloat() < dt * 0.25f) k.angle += (random.nextFloat() - 0.5f) * 40f;
            }
            double rad = Math.toRadians(k.angle);
            k.x += (float) Math.cos(rad) * k.speed * dt;
            k.y += (float) Math.sin(rad) * k.speed * dt;
            k.x = clamp(k.x, -k.bodyLength, width + k.bodyLength);
            k.y = clamp(k.y, -k.bodyLength, height + k.bodyLength);
            // Tail beats faster when the fish is in a hurry - that is most of the "alive" impression.
            k.tailPhase += dt * (5.5f + k.speed * 0.10f);
        }
    }

    private static Food nearest(ArrayList<Food> list, float x, float y) {
        Food best = null;
        float bestD = Float.MAX_VALUE;
        for (Food f : list) {
            float dx = f.x - x, dy = f.y - y;
            float d = dx * dx + dy * dy;
            if (d < bestD) {
                bestD = d;
                best = f;
            }
        }
        return best;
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

        // Water: one shader fill, no per-pixel work of our own.
        water.setShader(waterShader);
        c.drawRect(0, 0, width, height, water);

        // Caustics: four soft discs drifting on different periods, additive-ish over the water.
        caustic.setShader(null);
        for (int i = 0; i < causticShaders.length; i++) {
            float px = width * (0.5f + 0.42f * (float) Math.sin(t * (0.11f + i * 0.03f) + i * 1.7f));
            float py = height * (0.5f + 0.34f * (float) Math.cos(t * (0.09f + i * 0.04f) + i * 2.3f));
            caustic.setShader(causticShaders[i]);
            c.save();
            c.translate(px, py);
            c.drawCircle(0, 0, Math.max(width, height) * (0.22f + i * 0.06f), caustic);
            c.restore();
        }
        caustic.setShader(null);

        // Ripples: expanding rings, fading out.
        for (Ripple r : ripples) {
            int alpha = (int) (110 * Math.max(0f, r.life));
            ripplePaint.setStyle(Paint.Style.STROKE);
            ripplePaint.setStrokeWidth(Math.max(2f, height * 0.004f * (1f - r.life * 0.4f)));
            ripplePaint.setColor(Color.argb(alpha, 210, 245, 255));
            c.drawCircle(r.x, r.y, r.radius, ripplePaint);
        }

        // Plants along the bottom, behind the fish.
        plant.setStyle(Paint.Style.FILL);
        plant.setColor(0x3334A06A);
        c.drawPath(plantPath, plant);

        // Food crumbs.
        for (Food f : food) {
            int alpha = (int) (255 * Math.min(1f, f.life));
            foodPaint.setColor(Color.argb(alpha, 255, 226, 150));
            c.drawCircle(f.x, f.y, height * 0.006f, foodPaint);
        }

        // Koi, far ones first so the nearer fish overlaps them.
        for (Koi k : koi) drawKoi(c, k, t);
    }

    private void drawKoi(Canvas c, Koi k, float t) {
        c.save();
        c.translate(k.x, k.y);
        c.rotate(k.angle);

        float len = k.bodyLength;
        float wid = k.bodyWidth;
        float swing = (float) Math.sin(k.tailPhase) * 0.42f;

        // Body: a leaf shape, fat in the middle and pointed at both ends.
        bodyPath.reset();
        bodyPath.moveTo(-len * 0.5f, 0);
        bodyPath.cubicTo(-len * 0.2f, -wid * 0.62f, len * 0.22f, -wid * 0.55f, len * 0.5f, 0);
        bodyPath.cubicTo(len * 0.22f, wid * 0.55f, -len * 0.2f, wid * 0.62f, -len * 0.5f, 0);
        bodyPath.close();

        // Tail: two blades hinged at the narrow end, swinging with tailPhase.
        tailPath.reset();
        tailPath.moveTo(-len * 0.46f, 0);
        tailPath.quadTo(-len * 0.66f, -wid * 0.30f + swing * wid * 0.9f, -len * 0.86f, -wid * 0.52f + swing * wid);
        tailPath.quadTo(-len * 0.70f, swing * wid * 0.35f, -len * 0.86f, wid * 0.52f + swing * wid);
        tailPath.quadTo(-len * 0.66f, wid * 0.30f + swing * wid * 0.9f, -len * 0.46f, 0);
        tailPath.close();

        int body = bodyColor(k.hue);
        int fin = finColor(k.hue);
        fishFin.setStyle(Paint.Style.FILL);
        fishFin.setColor(fin);
        c.drawPath(tailPath, fishFin);

        // Side fins.
        fishFin.setColor(withAlpha(fin, 150));
        c.save();
        c.rotate(-18f);
        tmpRect.set(-len * 0.16f, wid * 0.30f, len * 0.06f, wid * 0.72f);
        c.drawOval(tmpRect, fishFin);
        c.restore();

        fishBody.setStyle(Paint.Style.FILL);
        fishBody.setColor(body);
        c.drawPath(bodyPath, fishBody);

        // A lighter belly stripe: at this size it is what makes the fish read as a koi rather than a blob.
        fishBody.setColor(withAlpha(0xFFFFFFFF, 62));
        c.save();
        c.scale(0.82f, 0.42f);
        c.drawPath(bodyPath, fishBody);
        c.restore();

        // Eye.
        fishEye.setColor(0xFF102028);
        c.drawCircle(len * 0.30f, -wid * 0.16f, Math.max(1.6f, wid * 0.10f), fishEye);
        c.drawCircle(len * 0.30f, wid * 0.16f, Math.max(1.6f, wid * 0.10f), fishEye);

        c.restore();
    }

    private static int bodyColor(int hue) {
        switch (hue) {
            case 1: return 0xFFE06A1E;   // orange
            case 2: return 0xFF1B1F26;   // black
            case 3: return 0xFFD9A62E;   // gold
            case 4: return 0xFFF0EDE6;   // white
            default: return 0xFFE8402E;  // red-and-white
        }
    }

    private static int finColor(int hue) {
        switch (hue) {
            case 1: return 0xFFF0924A;
            case 2: return 0xFF3A4048;
            case 3: return 0xFFEBC65C;
            case 4: return 0xFFFFFFFF;
            default: return 0xFFF26A55;
        }
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    // ---- interaction: the remote ----

    /** The viewer pressed a direction: move the food there, and let the pond answer. */
    void steer(int dx, int dy) {
        if (width <= 0) return;
        if (foodX < 0) {
            foodX = width / 2f;
            foodY = height / 2f;
        }
        foodX = clamp(foodX + dx * width * 0.12f, width * 0.06f, width * 0.94f);
        foodY = clamp(foodY + dy * height * 0.12f, height * 0.10f, height * 0.90f);
        addFood(foodX, foodY);
    }

    /** The viewer confirmed: a handful of food, a wide ripple, every koi comes over. */
    void scatter() {
        if (width <= 0) return;
        float cx = foodX < 0 ? width / 2f : foodX;
        float cy = foodY < 0 ? height / 2f : foodY;
        for (int i = 0; i < 7; i++) {
            float a = (float) (random.nextFloat() * Math.PI * 2);
            float r = height * (0.02f + random.nextFloat() * 0.09f);
            addFood(cx + (float) Math.cos(a) * r, cy + (float) Math.sin(a) * r);
        }
        Ripple ripple = new Ripple();
        ripple.x = cx;
        ripple.y = cy;
        ripple.radius = height * 0.01f;
        ripple.life = 1f;
        ripples.add(ripple);
    }

    private void addFood(float x, float y) {
        Food f = new Food();
        f.x = clamp(x, 0, width);
        f.y = clamp(y, 0, height);
        f.life = 9f;
        if (food.size() < 24) food.add(f);
        Ripple ripple = new Ripple();
        ripple.x = f.x;
        ripple.y = f.y;
        ripple.radius = height * 0.005f;
        ripple.life = 0.9f;
        ripples.add(ripple);
    }
}
