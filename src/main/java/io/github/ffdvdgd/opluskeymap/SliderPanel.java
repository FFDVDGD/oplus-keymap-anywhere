package io.github.ffdvdgd.opluskeymap;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.Locale;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** Uses the assistant's controls and theme. The original toolbar is restored on editor exit. */
final class SliderPanel {
    private final ViewGroup settings, alpha;
    private final TextView restore;
    private final LinearLayout row, add, properties;
    private final View[] buttons;
    private final ViewGroup.LayoutParams[] params;
    private final int keyboardWidth;
    private final SeekBar step, time;
    final int accent;
    private SliderConfig selected;

    SliderPanel(View editor, Runnable create) {
        Context context = editor.getContext();
        settings = (ViewGroup) child(editor, "const_setting");
        alpha = (ViewGroup) child(editor, "const_alpha");
        restore = (TextView) child(settings, "tv_restore_default");
        int color = context.getResources().getIdentifier("couiColorPrimary", "attr", context.getPackageName());
        TypedValue value = new TypedValue();
        accent = context.getTheme().resolveAttribute(color, value, true) && value.isColorType()
                ? value.data : 0xff64bd0b;

        buttons = new View[] {child(settings, "ll_keyboard"), child(settings, "ll_directional_wheel"),
                child(settings, "line"), child(settings, "ll_mouse_left_key"),
                child(settings, "ll_mouse_right_key"), child(settings, "ll_mouse_move")};
        params = new ViewGroup.LayoutParams[buttons.length];
        for (int i = 0; i < buttons.length; i++) {
            if (buttons[i].getParent() != settings) throw new IllegalStateException("unexpected keyboard row");
            params[i] = buttons[i].getLayoutParams();
        }
        keyboardWidth = params[0].width;
        LinearLayout keyboard = (LinearLayout) buttons[0];
        TextView sample = (TextView) keyboard.getChildAt(1);
        row = new LinearLayout(context);
        add = new LinearLayout(context);
        add.setOrientation(LinearLayout.VERTICAL);
        add.setGravity(Gravity.CENTER_HORIZONTAL);
        add.setPadding(0, keyboard.getPaddingTop(), 0, keyboard.getPaddingBottom());
        if (keyboard.getBackground() != null && keyboard.getBackground().getConstantState() != null) {
            add.setBackground(keyboard.getBackground().getConstantState().newDrawable().mutate());
        }
        View icon = new View(context) {
            private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override protected void onDraw(Canvas canvas) {
                float unit = getWidth() / 36f;
                pen.setColor(accent);
                pen.setAlpha(add.isPressed() ? 85 : 32);
                canvas.drawCircle(18 * unit, 18 * unit, 17 * unit, pen);
                pen.setColor(accent);
                pen.setStyle(Paint.Style.STROKE);
                pen.setStrokeWidth(unit);
                canvas.drawCircle(18 * unit, 18 * unit, 17 * unit, pen);
                pen.setStyle(Paint.Style.FILL);
                pen.setStrokeWidth(1.8f * unit);
                pen.setStrokeCap(Paint.Cap.ROUND);
                canvas.drawLine(8 * unit, 18 * unit, 28 * unit, 18 * unit, pen);
                canvas.drawCircle(21 * unit, 18 * unit, 3.4f * unit, pen);
                canvas.drawLine(9 * unit, 11 * unit, 14 * unit, 11 * unit, pen);
                canvas.drawLine(21 * unit, 25 * unit, 26 * unit, 25 * unit, pen);
                canvas.drawLine(23.5f * unit, 22.5f * unit, 23.5f * unit, 27.5f * unit, pen);
            }
        };
        add.addView(icon, new LinearLayout.LayoutParams(keyboard.getChildAt(0).getLayoutParams()));
        TextView label = new TextView(context);
        label.setText("滑杆");
        label.setGravity(sample.getGravity());
        label.setTextColor(sample.getTextColors());
        label.setTypeface(sample.getTypeface());
        label.setTextSize(TypedValue.COMPLEX_UNIT_PX, sample.getTextSize());
        add.addView(label, new LinearLayout.LayoutParams((LinearLayout.LayoutParams) sample.getLayoutParams()));
        add.setOnClickListener(v -> create.run());

        properties = new LinearLayout(context);
        properties.setVisibility(View.GONE);
        step = control("点按步长", true, sample);
        time = control("全程用时", false, sample);
        alpha.addView(properties, MATCH_PARENT, WRAP_CONTENT);
        for (int i = 0; i < buttons.length; i++) {
            settings.removeView(buttons[i]);
            if (i == 2) {
                row.addView(add, new LinearLayout.LayoutParams(0, MATCH_PARENT, 0.8f));
                LinearLayout.LayoutParams divider = new LinearLayout.LayoutParams(params[i].width, params[i].height);
                divider.topMargin = ((ViewGroup.MarginLayoutParams) params[i]).topMargin;
                row.addView(buttons[i], divider);
            } else {
                row.addView(buttons[i], new LinearLayout.LayoutParams(0, MATCH_PARENT, 1));
            }
        }
        params[0].width = MATCH_PARENT;
        settings.addView(row, params[0]);
    }

    private static View child(View root, String name) {
        int id = root.getResources().getIdentifier(name, "id", root.getContext().getPackageName());
        return root.requireViewById(id);
    }

    boolean containsButton(int x, int y, android.graphics.Rect bounds) {
        return row.getGlobalVisibleRect(bounds) && bounds.contains(x, y);
    }

    private SeekBar control(String name, boolean percent, TextView sample) {
        Context context = sample.getContext();
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        TextView label = new TextView(context);
        label.setTextColor(sample.getTextColors());
        label.setTextSize(TypedValue.COMPLEX_UNIT_PX, sample.getTextSize());
        label.setGravity(Gravity.CENTER);
        SeekBar bar = new SeekBar(context);
        bar.setContentDescription(name);
        bar.setMax(10);
        bar.setMin(1);
        bar.setProgressTintList(ColorStateList.valueOf(accent));
        bar.setThumbTintList(ColorStateList.valueOf(accent));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) {}
            public void onStopTrackingTouch(SeekBar bar) {}
            public void onProgressChanged(SeekBar bar, int progress, boolean user) {
                label.setText(name + "  " + (percent ? progress + "%"
                        : String.format(Locale.CHINA, "%.1f 秒", progress / 2f)));
                if (user && selected != null) {
                    if (percent) selected.step = progress;
                    else selected.millis = progress * 500;
                }
            }
        });
        // Initialize the label even when the first selected value equals the minimum.
        bar.setProgress(2);
        column.addView(label, MATCH_PARENT, WRAP_CONTENT);
        column.addView(bar, MATCH_PARENT, Math.round(36 * sample.getResources().getDisplayMetrics().density));
        properties.addView(column, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        return bar;
    }

    void select(SliderConfig item) {
        selected = item;
        if (item != null) {
            step.setProgress(item.step);
            time.setProgress(item.millis / 500);
        }
        for (int i = 0; i < alpha.getChildCount(); i++) {
            View child = alpha.getChildAt(i);
            if (child != properties) child.setVisibility(item == null ? View.VISIBLE : View.INVISIBLE);
        }
        properties.setVisibility(item == null ? View.GONE : View.VISIBLE);
    }

    void refresh(boolean hasSliders) {
        add.setEnabled(buttons[1].isEnabled());
        add.setAlpha(add.isEnabled() ? 1 : 0.4f);
        if (hasSliders && !restore.isEnabled()) {
            restore.setEnabled(true);
            restore.setTextColor(accent);
        }
    }

    void remove() {
        select(null);
        alpha.removeView(properties);
        settings.removeView(row);
        row.removeAllViews();
        params[0].width = keyboardWidth;
        for (int i = 0; i < buttons.length; i++) settings.addView(buttons[i], params[i]);
    }
}
