package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

/**
 * Frosted glass that samples the wallpaper in SCREEN coordinates (ported from Tigris, MIT, lesnolie/Tigris):
 * the slab shows a blurred copy of exactly the part of the picture behind it, so the dock reads as glass over
 * the picture rather than a translucent grey rectangle. The shader matrix is re-based on the view's window
 * location every draw, which keeps the sampled patch correct while the grid scrolls the highlight around.
 *
 * <p>Blur: Tigris runs a RenderEffect blur on newer APIs. To keep this build running on the Android 6/9 sets
 * with no GPU blur, a downscaled copy of the wallpaper is used as the shader - bilinear upscale gives the same
 * softened look at a fraction of the cost, and the copy is made once per picture, not per frame.
 */

/**
 * A translucent glass slab: soft sheen fill, bright top specular, crisp rim and a faint outer glow.
 * One instance floats over the grid and is moved with spring animations between tiles.
 */
public class GlassView extends View {

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint specular = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Matrix textureMatrix = new Matrix();
    private final int[] location = new int[2];
    private final Path clip = new Path();
    private final Paint frosted = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private Bitmap shaderBitmap;
    private Shader textureShader;
    private boolean frostedEnabled;
    private final float density;
    private float radius;
    /** Glow colour as 0xRRGGBB: white normally, a festival's accent (diya gold) while a festive skin is on. */
    private int glowRgb = 0xFFFFFF;
    /** Glow strength: the white glow stays faint, a coloured one needs more alpha to read as warm light. */
    private int glowAlpha = 0x30;
    /** glass_style rim or halo: no sheen and no fill, only the crisp rim (and, for halo, a lighter outer glow). */
    private boolean flat;
    private boolean halo;

    public GlassView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
        radius = 20f * density;
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(1.5f * density);
        rim.setColor(0xCCFFFFFF);
        glow.setStyle(Paint.Style.STROKE);
        // Cache the slab as a texture. The spring only changes translation, so the GPU can
        // move it without replaying clipPath and the glow on every frame. That path is
        // software-rendered on the MT5895 and is what makes the highlight crawl.
        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    /** Tints the rim and the outer glow; 0 restores the plain white glass. */
    void setAccent(int argb) {
        if (argb == 0) {
            glowRgb = 0xFFFFFF;
            glowAlpha = 0x30;
            rim.setColor(0xCCFFFFFF);
        } else {
            glowRgb = argb & 0xFFFFFF;
            glowAlpha = 0x70;
            // The rim is the accent lifted towards white, so the edge still reads as glass, not paint.
            int r = (((glowRgb >> 16) & 0xFF) + 255 * 2) / 3, g = (((glowRgb >> 8) & 0xFF) + 255 * 2) / 3,
                    b = ((glowRgb & 0xFF) + 255 * 2) / 3;
            rim.setColor(0xE6000000 | (r << 16) | (g << 8) | b);
        }
        invalidate();
    }

    /** One of Config's GLASS_* styles. */
    void setStyle(String style) {
        flat = Config.GLASS_RIM.equals(style) || Config.GLASS_HALO.equals(style);
        halo = Config.GLASS_HALO.equals(style);
        rim.setStrokeWidth((flat ? 2f : 1.5f) * density);
        invalidate();
    }

    void setRadius(float px) {
        radius = px;
        invalidate();
    }

    /**
     * Give the slab a wallpaper to sample. A small downscaled copy is kept: it softens the picture for free when
     * stretched back up and keeps the shader small on 1-2 GB sets. Passing null restores the plain gradient.
     */
    void setWallpaper(Bitmap picture, boolean enabled) {
        frostedEnabled = enabled && picture != null && !picture.isRecycled();
        if (shaderBitmap != null) {
            shaderBitmap.recycle();
            shaderBitmap = null;
        }
        textureShader = null;
        if (frostedEnabled) {
            try {
                int w = Math.max(2, picture.getWidth() / 8);
                int h = Math.max(2, picture.getHeight() / 8);
                shaderBitmap = Bitmap.createScaledBitmap(picture, w, h, true);
                textureShader = new android.graphics.BitmapShader(shaderBitmap,
                        Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            } catch (Exception | OutOfMemoryError ignored) {
                frostedEnabled = false;
            }
        }
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        fill.setShader(new LinearGradient(0, 0, 0, h, 0x3DFFFFFF, 0x12FFFFFF, Shader.TileMode.CLAMP));
        specular.setShader(new LinearGradient(0, 0, 0, h * 0.45f, 0x66FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float inset = 6f * density;   // room for the glow
        rect.set(inset, inset, getWidth() - inset, getHeight() - inset);

        // Outer glow: thin rings across the inset, each a little fainter, so it fades out smoothly. Three wide
        // strokes left visible bands once the glow took an app's colour at a stronger alpha. The hardware layer
        // caches the result, so the rings cost one draw, not one per frame of the spring.
        if (!flat || halo) {
            int rings = 12;
            float step = inset / rings;
            int alpha = flat ? glowAlpha / 2 : glowAlpha;
            glow.setStrokeWidth(step + 0.5f);
            for (int i = 0; i < rings; i++) {
                float o = step * (i + 0.5f);
                float t = 1f - (float) i / rings;
                glow.setColor(Math.round(alpha * t) << 24 | glowRgb);
                canvas.drawRoundRect(rect.left - o, rect.top - o, rect.right + o, rect.bottom + o, radius + o, radius + o, glow);
            }
        }
        if (flat) {
            canvas.drawRoundRect(rect, radius, radius, rim);
            return;
        }

        // Frosted glass: clip to the slab, then draw the downscaled wallpaper aligned to the SCREEN so the
        // patch under the highlight is the patch the viewer actually sees behind it.
        boolean sampled = false;
        if (frostedEnabled && textureShader != null && shaderBitmap != null) {
            int save = canvas.save();
            clip.reset();
            clip.addRoundRect(rect, radius, radius, Path.Direction.CW);
            canvas.clipPath(clip);
            getLocationInWindow(location);
            View root = getRootView();
            float scaleX = root.getWidth() / (float) shaderBitmap.getWidth();
            float scaleY = root.getHeight() / (float) shaderBitmap.getHeight();
            textureMatrix.reset();
            textureMatrix.setScale(scaleX, scaleY);
            textureMatrix.postTranslate(-location[0], -location[1]);
            textureShader.setLocalMatrix(textureMatrix);
            frosted.setShader(textureShader);
            frosted.setAlpha(235);
            canvas.drawRect(rect, frosted);
            frosted.setShader(null);
            // White veil keeps the sampled picture from competing with the icons on top of it.
            canvas.drawRoundRect(rect, radius, radius, fill);
            canvas.restoreToCount(save);
            sampled = true;
        }
        if (!sampled) canvas.drawRoundRect(rect, radius, radius, fill);

        // Sheen across the top 45%: clipRect stays on the GPU (clipPath did not on the MT5895) and
        // the round rect under it keeps the top corners rounded with a flat bottom edge.
        canvas.save();
        canvas.clipRect(rect.left, rect.top, rect.right, rect.top + rect.height() * 0.45f);
        canvas.drawRoundRect(rect, radius, radius, specular);
        canvas.restore();

        canvas.drawRoundRect(rect, radius, radius, rim);
    }
}
