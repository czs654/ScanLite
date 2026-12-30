package com.czs.scanlite;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PointF;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/** 计数标记叠加层：自动/手动标记点，点空白添加、点已有标记移除。 */
public class CountOverlayView extends View {

    public static class Marker {
        public PointF p;
        public boolean manual;

        public Marker(float x, float y, boolean manual) {
            this.p = new PointF(x, y);
            this.manual = manual;
        }
    }

    public interface Listener {
        void onMarkersChanged(List<Marker> markers);

        default void onBeforeChange() { }
    }

    private final List<Marker> markers = new ArrayList<>();
    private int imgW = 0, imgH = 0;
    private Listener listener;

    private final Paint fillAuto = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillManual = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float density;
    private float radiusPx;

    public CountOverlayView(Context c) {
        this(c, null);
    }

    public CountOverlayView(Context c, AttributeSet attrs) {
        super(c, attrs);
        density = c.getResources().getDisplayMetrics().density;
        radiusPx = 13 * density;
        fillAuto.setStyle(Paint.Style.FILL);
        fillAuto.setColor(0xCC5B7A68);
        fillManual.setStyle(Paint.Style.FILL);
        fillManual.setColor(0xCCC96A4B);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(1.6f * density);
        ring.setColor(Color.WHITE);
        textPaint.setColor(Color.WHITE);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(10 * density);
        textPaint.setFakeBoldText(true);
    }

    public void setImageSize(int w, int h) {
        imgW = w;
        imgH = h;
        invalidate();
    }

    public void setMarkers(List<Marker> list) {
        markers.clear();
        if (list != null) {
            for (Marker m : list) markers.add(new Marker(m.p.x, m.p.y, m.manual));
        }
        invalidate();
    }

    public void addMarker(float x, float y, boolean manual) {
        markers.add(new Marker(x, y, manual));
        invalidate();
    }

    public List<Marker> getMarkers() {
        return markers;
    }

    public void clear() {
        markers.clear();
        invalidate();
    }

    public void setListener(Listener l) {
        listener = l;
    }

    private RectF rect() {
        return ImageUtil.fitRect(imgW, imgH, getWidth(), getHeight(), false);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (imgW <= 0 || imgH <= 0) return;
        RectF r = rect();
        for (int i = 0; i < markers.size(); i++) {
            Marker m = markers.get(i);
            float vx = r.left + m.p.x / imgW * r.width();
            float vy = r.top + m.p.y / imgH * r.height();
            canvas.drawCircle(vx, vy, radiusPx, m.manual ? fillManual : fillAuto);
            canvas.drawCircle(vx, vy, radiusPx, ring);
            canvas.drawText(String.valueOf(i + 1), vx, vy + 3.6f * density, textPaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (imgW <= 0 || imgH <= 0) return false;
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            RectF r = rect();
            if (event.getX() < r.left || event.getX() > r.right || event.getY() < r.top || event.getY() > r.bottom) {
                return false;
            }
            float wx = (event.getX() - r.left) / r.width() * imgW;
            float wy = (event.getY() - r.top) / r.height() * imgH;
            // 命中已有标记？命中则移除
            float hitViewPx = radiusPx * 1.6f;
            float scale = r.width() / imgW;
            int hit = -1;
            float best = hitViewPx;
            for (int i = 0; i < markers.size(); i++) {
                float dx = (markers.get(i).p.x - wx) * scale;
                float dy = (markers.get(i).p.y - wy) * scale;
                float d = (float) Math.hypot(dx, dy);
                if (d < best) {
                    best = d;
                    hit = i;
                }
            }
            if (listener != null) listener.onBeforeChange();
            if (hit >= 0) markers.remove(hit);
            else markers.add(new Marker(wx, wy, true));
            invalidate();
            if (listener != null) listener.onMarkersChanged(markers);
            performClick();
            return true;
        }
        return super.onTouchEvent(event);
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}
