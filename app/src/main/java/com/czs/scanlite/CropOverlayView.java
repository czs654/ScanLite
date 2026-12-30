package com.czs.scanlite;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

/**
 * 四角框选 / 预览叠加层。
 * 内部坐标：quad 使用源图像像素坐标；绘制时按 FIT_CENTER 或 FILL_CENTER 映射到 View。
 */
public class CropOverlayView extends View {

    public static final int MODE_PREVIEW = 0;
    public static final int MODE_EDIT = 1;

    public interface OnQuadChangedListener {
        void onQuadChanged(PointF[] quad);
    }

    private PointF[] quad;
    private int srcW = 0, srcH = 0;
    private int mode = MODE_PREVIEW;
    private boolean fillCenter = false;
    private boolean locked = false;
    private OnQuadChangedListener listener;

    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleStroke = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF displayRect = new RectF();
    private final PointF[] viewPts = {new PointF(), new PointF(), new PointF(), new PointF()};
    private int activeIndex = -1;
    private float handleRadiusPx;
    private float touchSlopPx;

    public CropOverlayView(Context c) {
        this(c, null);
    }

    public CropOverlayView(Context c, AttributeSet attrs) {
        super(c, attrs);
        float d = c.getResources().getDisplayMetrics().density;
        handleRadiusPx = 15 * d;
        touchSlopPx = 64 * d;

        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(2.2f * d);
        borderPaint.setColor(Color.WHITE);
        borderPaint.setShadowLayer(4 * d, 0, 0, 0x99000000);
        setLayerType(LAYER_TYPE_SOFTWARE, null);

        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(0x1FC96A4B);

        dimPaint.setStyle(Paint.Style.FILL);
        dimPaint.setColor(0x99000000);

        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(1f * d);
        gridPaint.setColor(0x66FFFFFF);

        handleFill.setStyle(Paint.Style.FILL);
        handleFill.setColor(Color.WHITE);

        handleStroke.setStyle(Paint.Style.STROKE);
        handleStroke.setStrokeWidth(3f * d);
        handleStroke.setColor(0xFFC96A4B);
    }

    public void setSourceSize(int w, int h) {
        srcW = w;
        srcH = h;
        invalidate();
    }

    /** quad 为源图像像素坐标 [TL,TR,BR,BL]。 */
    public void setQuad(PointF[] q) {
        if (q == null) {
            quad = null;
        } else {
            quad = new PointF[4];
            for (int i = 0; i < 4; i++) quad[i] = new PointF(q[i].x, q[i].y);
        }
        invalidate();
    }

    public PointF[] getQuad() {
        if (quad == null) return null;
        PointF[] out = new PointF[4];
        for (int i = 0; i < 4; i++) out[i] = new PointF(quad[i].x, quad[i].y);
        return out;
    }

    public void clearQuad() {
        quad = null;
        invalidate();
    }

    public void setMode(int m) {
        mode = m;
        invalidate();
    }

    public void setFillCenter(boolean fill) {
        fillCenter = fill;
        invalidate();
    }

    /** 识别到稳定文档框时边框转绿，给用户「可以拍」的即时反馈。 */
    public void setLocked(boolean on) {
        if (locked == on) return;
        locked = on;
        borderPaint.setColor(on ? 0xFF5B7A68 : Color.WHITE);
        invalidate();
    }

    public void setOnQuadChangedListener(OnQuadChangedListener l) {
        listener = l;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (srcW <= 0 || srcH <= 0 || quad == null) return;

        float vw = getWidth(), vh = getHeight();
        displayRect.set(ImageUtil.fitRect(srcW, srcH, vw, vh, fillCenter));
        for (int i = 0; i < 4; i++) {
            viewPts[i].set(
                    displayRect.left + quad[i].x / srcW * displayRect.width(),
                    displayRect.top + quad[i].y / srcH * displayRect.height());
        }

        Path poly = new Path();
        poly.moveTo(viewPts[0].x, viewPts[0].y);
        poly.lineTo(viewPts[1].x, viewPts[1].y);
        poly.lineTo(viewPts[2].x, viewPts[2].y);
        poly.lineTo(viewPts[3].x, viewPts[3].y);
        poly.close();

        if (mode == MODE_PREVIEW) {
            canvas.drawPath(poly, fillPaint);
            canvas.drawPath(poly, borderPaint);
            return;
        }

        // 编辑模式：四角外区域蒙黑
        Path full = new Path();
        full.addRect(0, 0, vw, vh, Path.Direction.CW);
        Path shade = new Path();
        shade.setFillType(Path.FillType.EVEN_ODD);
        shade.addPath(full);
        shade.addPath(poly);
        canvas.drawPath(shade, dimPaint);

        // 三分网格
        for (int i = 1; i <= 2; i++) {
            float t = i / 3f;
            float ax = viewPts[0].x + (viewPts[1].x - viewPts[0].x) * t;
            float ay = viewPts[0].y + (viewPts[1].y - viewPts[0].y) * t;
            float bx = viewPts[3].x + (viewPts[2].x - viewPts[3].x) * t;
            float by = viewPts[3].y + (viewPts[2].y - viewPts[3].y) * t;
            canvas.drawLine(ax, ay, bx, by, gridPaint);

            float cx = viewPts[0].x + (viewPts[3].x - viewPts[0].x) * t;
            float cy = viewPts[0].y + (viewPts[3].y - viewPts[0].y) * t;
            float dx = viewPts[1].x + (viewPts[2].x - viewPts[1].x) * t;
            float dy = viewPts[1].y + (viewPts[2].y - viewPts[1].y) * t;
            canvas.drawLine(cx, cy, dx, dy, gridPaint);
        }

        canvas.drawPath(poly, borderPaint);

        float r = activeIndex >= 0 ? handleRadiusPx * 1.15f : handleRadiusPx;
        for (int i = 0; i < 4; i++) {
            canvas.drawCircle(viewPts[i].x, viewPts[i].y, r, handleFill);
            canvas.drawCircle(viewPts[i].x, viewPts[i].y, r, handleStroke);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (mode != MODE_EDIT || quad == null) return false;
        float x = event.getX(), y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                int nearest = -1;
                float best = touchSlopPx;
                for (int i = 0; i < 4; i++) {
                    float dx = viewPts[i].x - x, dy = viewPts[i].y - y;
                    float d = (float) Math.hypot(dx, dy);
                    if (d < best) { best = d; nearest = i; }
                }
                if (nearest < 0) return false;
                activeIndex = nearest;
                getParent().requestDisallowInterceptTouchEvent(true);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (activeIndex < 0) return false;
                float left = displayRect.left, top = displayRect.top;
                float dw = displayRect.width(), dh = displayRect.height();
                if (dw <= 0 || dh <= 0) return true;
                float ix = (x - left) / dw * srcW;
                float iy = (y - top) / dh * srcH;
                ix = Math.max(0, Math.min(srcW, ix));
                iy = Math.max(0, Math.min(srcH, iy));
                quad[activeIndex].set(ix, iy);
                invalidate();
                if (listener != null) listener.onQuadChanged(getQuad());
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (activeIndex >= 0) {
                    activeIndex = -1;
                    invalidate();
                    if (listener != null) listener.onQuadChanged(getQuad());
                    performClick();
                }
                return true;
            }
        }
        return super.onTouchEvent(event);
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}
