package io.github.ffdvdgd.opluskeymap;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;

import java.util.List;

import static io.github.ffdvdgd.opluskeymap.DirectionalWheel.Point;
import static io.github.ffdvdgd.opluskeymap.SliderConfig.End;

/** One non-focusable child of KeyMouseFloatView. Only editor handles consume touches. */
final class SliderView extends View {
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp = getResources().getDisplayMetrics().density;
    private final int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
    private final View main, toolbar;
    private final Runnable changed;
    private final Rect bounds = new Rect();
    private final Path buttons = new Path();
    private final Drawable keyBackground, close;
    private final List<SliderConfig> items;
    private SliderConfig selected;
    private volatile End binding;
    private End handle;
    private boolean deleting, dragging;
    private long sliderDown = -1;
    private float lastX, lastY;
    private SliderPanel panel;

    SliderView(Context context, View main, List<SliderConfig> items, Runnable changed) {
        super(context);
        this.main = main;
        toolbar = main.requireViewById(getResources().getIdentifier("include_center", "id", context.getPackageName()));
        this.items = items;
        this.changed = changed;
        keyBackground = drawable("mapping_edit_bg");
        close = drawable("combine_mapping_close");
        pen.setTextAlign(Paint.Align.CENTER);
        pen.setStrokeCap(Paint.Cap.ROUND);
    }

    private Drawable drawable(String name) {
        int id = getResources().getIdentifier(name, "drawable", getContext().getPackageName());
        return id == 0 ? null : getContext().getDrawable(id).mutate();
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

    MappingPlacement placement(View added) {
        MappingPlacement space = new MappingPlacement(getWidth(), getHeight(), Math.round(6 * dp));
        if (toolbar.getGlobalVisibleRect(bounds)) {
            space.avoid(bounds.left, bounds.top, bounds.right, bounds.bottom);
        }
        ViewGroup window = (ViewGroup) getParent();
        for (int i = 0; i < window.getChildCount(); i++) {
            View child = window.getChildAt(i);
            if (child == this || child == main || child == added || child.getVisibility() != VISIBLE) continue;
            // Use margins even before the next frame, e.g. when adding two wheels in succession.
            if (child.getLayoutParams() instanceof ViewGroup.MarginLayoutParams p) {
                space.avoid(p.leftMargin, p.topMargin, p.leftMargin + child.getMeasuredWidth(),
                        p.topMargin + child.getMeasuredHeight());
            }
        }
        for (SliderConfig item : items) {
            Point a = point(item.minus), b = point(item.plus);
            // Follow a diagonal track in short sections rather than blocking the entire diagonal's box.
            float dx = b.x() - a.x(), dy = b.y() - a.y(), r = 18 * dp;
            int count = Math.max(1, (int) Math.ceil(Math.min(Math.abs(dx), Math.abs(dy)) / (32 * dp)));
            for (int i = 0; i < count; i++) {
                float x = a.x() + dx * i / count, y = a.y() + dy * i / count;
                space.avoid(x + Math.min(0, dx / count) - r, y + Math.min(0, dy / count) - r,
                        x + Math.max(0, dx / count) + r, y + Math.max(0, dy / count) + r);
            }
            for (End end : new End[] {item.minus, item.plus}) {
                Point p = point(end), cap = beside(p, a, b, 52);
                float half = end.code == 0 ? 31 * dp : capWidth(end, a, b) / 2;
                for (Point center : new Point[] {p, cap}) {
                    float x = clamp(center.x(), half, getWidth() - half);
                    space.avoid(x - half, center.y() - r, x + half, center.y() + r);
                }
            }
            Point remove = beside(a.midpoint(b), a, b, -42);
            space.avoid(remove.x() - r, remove.y() - r, remove.x() + r, remove.y() + r);
        }
        return space;
    }

    private void add() {
        if (getHeight() == 0 || getWidth() == 0) return;
        float half = Math.min(82 * dp, 0.21f * getHeight());
        // Keep the delete handle on the left and leave room for a full-width wheel label on the right.
        int left = Math.round(63 * dp), right = Math.round(83 * dp), top = Math.round(half + 21 * dp);
        Point slot = placement(null).find(getWidth() / 2 - left, getHeight() / 2 - top,
                left + right, 2 * top, 0, 0);
        float x = (slot.x() + left) / getWidth(), y = (slot.y() + top) / getHeight();
        half /= getHeight();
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
        boolean active = item == selected;
        buttons.rewind();
        if (panel != null) {
            button(canvas, a, "−", 15 * dp, 15 * dp, 20, active);
            button(canvas, b, "+", 15 * dp, 15 * dp, 20, active);
            if (active) {
                Point middle = a.midpoint(b);
                button(canvas, middle, "⋮", 10 * dp, 10 * dp, 14, true);
                Point delete = beside(middle, a, b, -42);
                if (close != null) {
                    int x = Math.round(delete.x()), y = Math.round(delete.y()), r = Math.round(12 * dp);
                    close.setBounds(x - r, y - r, x + r, y + r);
                    close.draw(canvas);
                } else button(canvas, delete, "×", 12 * dp, 12 * dp, 16, true);
            }
        }
        cap(canvas, item.minus, a, a, b);
        cap(canvas, item.plus, b, a, b);

        // Clip at the rims, not the centres: the host's key backgrounds are translucent.
        canvas.save();
        canvas.clipOutPath(buttons);
        pen.setColor(0x66000000);
        pen.setStrokeWidth((active ? 4 : 3) * dp);
        canvas.drawLine(a.x(), a.y(), b.x(), b.y(), pen);
        pen.setColor(active ? panel.accent : Color.WHITE);
        pen.setStrokeWidth((active ? 2.4f : 1.6f) * dp);
        canvas.drawLine(a.x(), a.y(), b.x(), b.y(), pen);
        canvas.restore();
    }

    private float capWidth(End end, Point a, Point b) {
        pen.setTextSize(14 * dp);
        float width = pen.measureText(binding == end ? "按键" : end.label) + 20 * dp;
        float space = (float) Math.hypot(b.x() - a.x(), b.y() - a.y()) - 10 * dp;
        return clamp(width, 36 * dp, Math.min(space, 62 * dp));
    }

    private void cap(Canvas canvas, End end, Point p, Point a, Point b) {
        if (panel == null && end.code == 0) {
            pen.setColor(Color.WHITE);
            canvas.drawCircle(p.x(), p.y(), 3 * dp, pen);
            return;
        }
        float half = capWidth(end, a, b) / 2;
        String label = binding == end ? "按键" : end.code == 0 ? "?" : end.label;
        button(canvas, panel == null ? p : beside(p, a, b, 52), label, half, 18 * dp, 14, binding == end);
    }

    private void button(Canvas canvas, Point p, String text, float half, float radius, int size, boolean active) {
        float x = clamp(p.x(), half, getWidth() - half), y = clamp(p.y(), radius, getHeight() - radius);
        bounds.set(Math.round(x - half), Math.round(y - radius), Math.round(x + half), Math.round(y + radius));
        buttons.addRoundRect(bounds.left, bounds.top, bounds.right, bounds.bottom, radius, radius, Path.Direction.CW);
        if (keyBackground != null) {
            keyBackground.setState(active ? ENABLED_STATE_SET : EMPTY_STATE_SET);
            keyBackground.setBounds(bounds);
            keyBackground.draw(canvas);
        } else {
            pen.setColor(0x66000000);
            canvas.drawRoundRect(x - half, y - radius, x + half, y + radius, radius, radius, pen);
            pen.setStyle(Paint.Style.STROKE);
            pen.setStrokeWidth(1.6f * dp);
            pen.setColor(active ? panel.accent : Color.WHITE);
            canvas.drawRoundRect(x - half, y - radius, x + half, y + radius, radius, radius, pen);
            pen.setStyle(Paint.Style.FILL);
        }
        pen.setColor(Color.WHITE);
        pen.setTextSize(size * dp);
        float width = pen.measureText(text);
        float maxWidth = 2 * half - 10 * dp;
        if (width > maxWidth) pen.setTextSize(pen.getTextSize() * maxWidth / width);
        canvas.drawText(text, x, y - (pen.ascent() + pen.descent()) / 2, pen);
    }

    private boolean hit(Point p, float x, float y) {
        return Math.hypot(p.x() - x, p.y() - y) <= 21 * dp;
    }

    private boolean hitCap(End end, Point p, Point a, Point b, float x, float y) {
        Point center = beside(p, a, b, 52);
        float half = capWidth(end, a, b) / 2;
        float dx = Math.abs(x - clamp(center.x(), half, getWidth() - half));
        return Math.hypot(Math.max(0, dx - half + 18 * dp), center.y() - y) <= 21 * dp;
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
        } else if (hitCap(item.minus, a, a, b, x, y)) {
            select(item);
            binding = item.minus;
        } else if (hitCap(item.plus, b, a, b, x, y)) {
            select(item);
            binding = item.plus;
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
