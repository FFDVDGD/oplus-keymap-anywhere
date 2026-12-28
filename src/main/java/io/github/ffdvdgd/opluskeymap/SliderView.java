package io.github.ffdvdgd.opluskeymap;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.List;

import static io.github.ffdvdgd.opluskeymap.DirectionalWheel.Point;
import static io.github.ffdvdgd.opluskeymap.SliderConfig.End;

/** One non-focusable child of KeyMouseFloatView. Only editor handles consume touches. */
final class SliderView extends View {
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp = getResources().getDisplayMetrics().density;
    private final int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
    private final View toolbar;
    private final Runnable changed;
    private final Rect bounds = new Rect();
    private final List<SliderConfig> items;
    private SliderConfig selected;
    private volatile End binding;
    private End handle;
    private boolean deleting, dragging;
    private long sliderDown = -1;
    private float lastX, lastY;
    private SliderPanel panel;

    SliderView(Context context, View toolbar, List<SliderConfig> items, Runnable changed) {
        super(context);
        this.toolbar = toolbar;
        this.items = items;
        this.changed = changed;
        pen.setTextAlign(Paint.Align.CENTER);
        pen.setTypeface(Typeface.DEFAULT_BOLD);
        pen.setStrokeCap(Paint.Cap.ROUND);
    }

    void edit(View editor) {
        panel = new SliderPanel(editor, this::add);
        refresh();
        invalidate();
    }

    void refresh() {
        if (panel != null) panel.refresh(!items.isEmpty());
    }

    void finish() {
        if (panel == null) return;
        panel.remove();
        panel = null;
        selected = null;
        binding = handle = null;
        invalidate();
    }

    private void add() {
        if (getHeight() == 0 || getWidth() == 0) return;
        float x = 0.5f, y = 0.5f;
        float half = Math.min(82 * dp / getHeight(), 0.21f);
        // The assistant opens a draggable panel at the top centre. Keep new handles accessible.
        if (toolbar.getGlobalVisibleRect(bounds) && bounds.bottom > (y - half) * getHeight()) {
            if (bounds.right + 120 * dp < getWidth()) x = (bounds.right + 60 * dp) / getWidth();
            else if (bounds.left > 120 * dp) x = (bounds.left - 60 * dp) / getWidth();
            else y = Math.min(1 - half - 24 * dp / getHeight(), bounds.bottom / (float) getHeight() + half + 24 * dp / getHeight());
        }
        // If another slider still occupies the insertion point, try the next free column.
        float spacing = 96 * dp / getWidth();
        float direction = x < 0.5f ? -1 : 1;
        for (SliderConfig other : items) {
            if (Math.abs(other.minus.x - x) >= spacing || Math.abs(other.plus.x - x) >= spacing) continue;
            float next = x + direction * spacing;
            if (next < spacing / 2 || next > 1 - spacing / 2) break;
            x = next;
        }
        SliderConfig item = new SliderConfig(new End(x, y + half), new End(x, y - half));
        items.add(item);
        select(item);
        changed.run();
    }

    void clear() {
        items.clear();
        select(null);
        changed.run();
    }

    private void select(SliderConfig item) {
        binding = handle = null;
        deleting = dragging = false;
        selected = item;
        if (panel != null) panel.select(item);
        invalidate();
    }

    void afterDispatch(MotionEvent event) {
        if (selected == null || event.getActionMasked() != MotionEvent.ACTION_DOWN
                || sliderDown == event.getDownTime()) return;
        // Native mappings sit above this view and receive their touches first.
        int x = (int) event.getX(), y = (int) event.getY();
        if (!toolbar.getGlobalVisibleRect(bounds) || !bounds.contains(x, y) || panel.containsButton(x, y, bounds)) {
            select(null);
        }
    }

    boolean binding() {
        return binding != null;
    }

    boolean bind(int code, String label) {
        End target = binding;
        if (target == null) return false;
        // The 10.x input filter can run off the UI thread. A tap elsewhere cancels the bind.
        if (Looper.myLooper() != Looper.getMainLooper()) {
            post(() -> { if (binding == target) bind(code, label); });
            return true;
        }
        if ((code > 0 || code == SliderConfig.WHEEL_UP || code == SliderConfig.WHEEL_DOWN)
                && label != null && !label.isEmpty()) {
            target.code = code;
            target.label = label;
            binding = null;
            invalidate();
        }
        return true;
    }

    private Point point(End end) {
        return end.point(getWidth(), getHeight());
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    // Place the caps perpendicular to the track, flipping them inward near the edge.
    private Point beside(Point p, Point a, Point b, float offset) {
        float dx = b.x() - a.x(), dy = b.y() - a.y();
        float scale = offset * dp / Math.max(1, (float) Math.hypot(dx, dy));
        float x = p.x() - dy * scale, y = p.y() + dx * scale;
        float edge = 21 * dp;
        if (x < edge || x > getWidth() - edge || y < edge || y > getHeight() - edge) {
            x = p.x() + dy * scale;
            y = p.y() - dx * scale;
        }
        return new Point(clamp(x, edge, getWidth() - edge), clamp(y, edge, getHeight() - edge));
    }

    @Override protected void onDraw(Canvas canvas) {
        for (SliderConfig item : items) if (item != selected) drawSlider(canvas, item);
        if (selected != null) drawSlider(canvas, selected);
    }

    private void drawSlider(Canvas canvas, SliderConfig item) {
        Point a = point(item.minus), b = point(item.plus);
        if (panel != null) {
            int color = item == selected ? panel.accent : 0xbbffffff;
            pen.setColor(0x990d1823);
            pen.setStrokeWidth(7 * dp);
            canvas.drawLine(a.x(), a.y(), b.x(), b.y(), pen);
            pen.setColor(color);
            pen.setStrokeWidth(3 * dp);
            canvas.drawLine(a.x(), a.y(), b.x(), b.y(), pen);
            button(canvas, a, "−", 15, color, 0xe6203043);
            button(canvas, b, "+", 15, color, 0xe6203043);
            if (item == selected) {
                Point middle = a.midpoint(b);
                button(canvas, middle, "⋮", 10, color, 0xee203043);
                button(canvas, beside(middle, a, b, -42), "×", 12, Color.WHITE, 0xffdc4348);
            }
        }
        cap(canvas, item.minus, panel == null ? a : beside(a, a, b, 44));
        cap(canvas, item.plus, panel == null ? b : beside(b, a, b, 44));
    }

    private void cap(Canvas canvas, End end, Point p) {
        if (panel == null && end.code == 0) return;
        String label = binding == end ? "按键" : end.code == 0 ? "?" : end.label;
        button(canvas, p, label, 19, binding == end ? panel.accent : 0xd9ffffff,
                binding == end ? 0xff25313b : 0xb5242b33);
    }

    private void button(Canvas canvas, Point p, String text, int radius, int border, int fill) {
        pen.setColor(border);
        canvas.drawCircle(p.x(), p.y(), radius * dp, pen);
        pen.setColor(fill);
        canvas.drawCircle(p.x(), p.y(), (radius - 1.5f) * dp, pen);
        pen.setColor(Color.WHITE);
        pen.setTextSize((radius == 19 ? 15 : radius == 10 ? 14 : 19) * dp);
        float width = pen.measureText(text);
        float maxWidth = (radius * 2 - 12) * dp;
        if (width > maxWidth) pen.setTextSize(pen.getTextSize() * maxWidth / width);
        canvas.drawText(text, p.x(), p.y() - (pen.ascent() + pen.descent()) / 2, pen);
    }

    private boolean hit(Point p, float x, float y) {
        return Math.hypot(p.x() - x, p.y() - y) <= 21 * dp;
    }

    private boolean begin(SliderConfig item, float x, float y) {
        Point a = point(item.minus), b = point(item.plus);
        if (item == selected && hit(beside(a.midpoint(b), a, b, -42), x, y)) {
            deleting = true;
            return true;
        }
        float dx = b.x() - a.x(), dy = b.y() - a.y();
        float t = clamp(((x - a.x()) * dx + (y - a.y()) * dy) / Math.max(1, dx * dx + dy * dy), 0, 1);
        if (hit(a, x, y) || hit(b, x, y)) {
            select(item);
            handle = t < 0.5f ? item.minus : item.plus;
        } else if (hit(beside(a, a, b, 44), x, y) || hit(beside(b, a, b, 44), x, y)) {
            select(item);
            binding = hit(beside(a, a, b, 44), x, y) ? item.minus : item.plus;
        } else if (Math.hypot(x - a.x() - t * dx, y - a.y() - t * dy) < 15 * dp) {
            select(item);
        } else return false;
        return true;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (panel == null) return false;
        float x = event.getX(), y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                sliderDown = event.getDownTime();
                lastX = x;
                lastY = y;
                if (selected != null && begin(selected, x, y)) return true;
                for (int i = items.size() - 1; i >= 0; i--) {
                    SliderConfig item = items.get(i);
                    if (item != selected && begin(item, x, y)) return true;
                }
                select(null);
                return false;
            }
            case MotionEvent.ACTION_MOVE -> {
                if (selected == null || binding != null || deleting) return true;
                if (!dragging && Math.hypot(x - lastX, y - lastY) < slop) return true;
                dragging = true;
                float dx = (x - lastX) / getWidth(), dy = (y - lastY) / getHeight();
                float mx = 15 * dp / getWidth(), my = 15 * dp / getHeight();
                End a = selected.minus, b = selected.plus;
                if (handle != null) {
                    float nx = clamp(handle.x + dx, mx, 1 - mx), ny = clamp(handle.y + dy, my, 1 - my);
                    End other = handle == a ? b : a;
                    if (Math.hypot((nx - other.x) * getWidth(), (ny - other.y) * getHeight()) < 52 * dp) return true;
                    handle.x = nx;
                    handle.y = ny;
                } else {
                    dx = clamp(dx, mx - Math.min(a.x, b.x), 1 - mx - Math.max(a.x, b.x));
                    dy = clamp(dy, my - Math.min(a.y, b.y), 1 - my - Math.max(a.y, b.y));
                    a.x += dx;
                    b.x += dx;
                    a.y += dy;
                    b.y += dy;
                }
                lastX = x;
                lastY = y;
                invalidate();
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (deleting && event.getActionMasked() == MotionEvent.ACTION_UP
                        && Math.hypot(x - lastX, y - lastY) <= slop) {
                    items.remove(selected);
                    select(null);
                    changed.run();
                }
                deleting = dragging = false;
                handle = null;
            }
        }
        return true;
    }
}
