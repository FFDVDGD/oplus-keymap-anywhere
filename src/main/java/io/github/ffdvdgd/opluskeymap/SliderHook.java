package io.github.ffdvdgd.opluskeymap;

import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import org.json.JSONException;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.api.XposedInterface;

import static io.github.ffdvdgd.opluskeymap.DirectionalWheel.Point;
import static io.github.ffdvdgd.opluskeymap.KeyboardHook.BASE;
import static io.github.ffdvdgd.opluskeymap.KeyboardHook.INPUT_LOCK;

/** The float window owns the editor draft. Only saved bindings reach the input worker. */
final class SliderHook {
    static final int FIRST_POINTER = -1000000;
    private final XposedInterface xposed;
    private final WheelHook backend;
    private final Handler worker;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable frame = this::animate;
    private final Field feature;
    private final Method getPackage, getAlpha, getEnabled, getMain, getEditor, restoreStatus;
    private final List<SliderConfig> items = new ArrayList<>();
    private final List<LinearSlider> sliders = new ArrayList<>();
    private SharedPreferences prefs;
    private String pkg;
    private ViewGroup window;
    private View editor;
    private SliderView view;
    private boolean installed, editing, enabled, allowed;

    SliderHook(XposedInterface xposed, ClassLoader loader, KeyboardHook.Layout layout,
            WheelHook backend, Handler worker) throws ReflectiveOperationException {
        this.xposed = xposed;
        this.backend = backend;
        this.worker = worker;
        Class<?> root = loader.loadClass(BASE + "KeyMouseFloatView");
        Class<?> mapping = loader.loadClass(BASE + "KeyMouseMappingFeature");
        Class<?> manager = loader.loadClass(BASE + (layout.compact() ? "edit.manager.b" : "edit.manager.MappingViewManager"));
        feature = mapping.getDeclaredField("INSTANCE");
        getPackage = mapping.getDeclaredMethod("getPkgName");
        getAlpha = mapping.getDeclaredMethod("getKeyIconAlpha");
        getEnabled = mapping.getDeclaredMethod("getKeyMouseMappingSwitch");
        getMain = root.getDeclaredMethod("getMainView");
        getEditor = getMain.getReturnType().getDeclaredMethod("getKeyMouseMappingMainView");
        Class<?> panel = getEditor.getReturnType();
        restoreStatus = panel.getDeclaredMethod("setRestoreDefaultStatus");
        after(root.getDeclaredMethod("onAttachedToWindow"), (target, arg) -> attach((ViewGroup) target));
        after(root.getDeclaredMethod("onDetachedFromWindow"), (target, arg) -> {
            if (target == window) detach();
        });
        after(getMain.getReturnType().getDeclaredMethod("setVisible", boolean.class), (target, arg) -> {
            if (((View) target).getParent() instanceof ViewGroup parent && root.isInstance(parent)) {
                if (parent != window && parent.isAttachedToWindow()) attach(parent);
                if (parent == window) edit((Boolean) arg);
            }
        });
        after(root.getDeclaredMethod("dispatchTouchEvent", MotionEvent.class), (target, arg) -> {
            if (target == window && editing && arg != null) view.afterDispatch((MotionEvent) arg);
        });
        // Only toolbar additions pass through this method. Restore and cancel use the view manager directly.
        try {
            Class<?> config = loader.loadClass("com.coloros.gamespaceui.gamefunction.model.MappingConfig");
            Method setX = config.getDeclaredMethod("setPanelX", float.class);
            Method setY = config.getDeclaredMethod("setPanelY", float.class);
            String add = layout.compact() ? "g" : layout == KeyboardHook.Layout.NAMED ? "n" : "o";
            after(panel.getDeclaredMethod(add, config), (target, draft) -> {
                if (!editing || (target != null && target != editor) || !view.isLaidOut()) return;
                View child = window.getChildAt(window.getChildCount() - 1);
                if (!(child.getLayoutParams() instanceof ViewGroup.MarginLayoutParams p)
                        || child.getClass().getMethod("getConfig").invoke(child) != draft) return;
                Integer edgeX = (Integer) child.getClass().getMethod("getEdgeLimitHorizontal").invoke(child);
                Integer edgeY = (Integer) child.getClass().getMethod("getEdgeLimitVertical").invoke(child);
                child.measure(0, 0);
                Point slot = view.placement(child).find(p.leftMargin, p.topMargin,
                        child.getMeasuredWidth(), child.getMeasuredHeight(),
                        edgeX == null ? 0 : edgeX, edgeY == null ? 0 : edgeY);
                if (p.leftMargin == slot.x() && p.topMargin == slot.y()) return;
                // Native onMeasure derives the actual key and wheel contacts from the panel origin.
                setX.invoke(draft, slot.x());
                setY.invoke(draft, slot.y());
                p.leftMargin = (int) slot.x();
                p.topMargin = (int) slot.y();
                child.setLayoutParams(p);
            });
        } catch (ReflectiveOperationException error) {
            backend.failed(error);
        }
        // Both generations commit opacity only on Done, before hiding the editor. Cancel
        // takes the same hide path without the setter, so reloading always rolls back drafts.
        after(mapping.getDeclaredMethod("setKeyIconAlpha", int.class), (target, arg) -> {
            if (editing && pkg.equals(getPackage.invoke(target))) SliderConfig.save(prefs, pkg, items);
        });
        after(mapping.getDeclaredMethod("setKeyMouseMappingSwitch", boolean.class), (target, arg) -> {
            enabled = (Boolean) arg;
            if (!enabled) stop();
            updateVisibility();
        });
        for (String method : new String[] {"disableInputFilter", "enableInputFilter"}) {
            after(mapping.getDeclaredMethod(method), (target, arg) -> {
                keyboard(backend.isKeyboardAllowed());
                if (!allowed) stop();
            });
        }
        for (Method method : new Method[] {restoreStatus, panel.getDeclaredMethod("setKeymouseEnableState"),
                panel.getDeclaredMethod("setDirectionalWheelEnableState", boolean.class)}) {
            after(method, (target, arg) -> {
                if (target == editor && editing) view.refresh();
            });
        }
        if (layout == KeyboardHook.Layout.COMPACT_112) {
            Class<?> confirm = loader.loadClass("jq9").asSubclass(DialogInterface.OnClickListener.class);
            after(confirm.getDeclaredMethod("onClick", DialogInterface.class, int.class),
                    (target, arg) -> { if (editing) view.clear(); });
        } else if (layout.compact()) {
            // removeAllView also runs on switch changes. Only the confirmation dialog
            // clears a draft; the generic native "default" event fires on ordinary deletes.
            after(manager.getDeclaredMethod("g"), (target, arg) -> {
                if (!editing) return;
                for (StackTraceElement caller : Thread.currentThread().getStackTrace()) {
                    if (caller.getMethodName().equals("onClick") && DialogInterface.OnClickListener.class
                            .isAssignableFrom(loader.loadClass(caller.getClassName()))) {
                        view.clear();
                        break;
                    }
                }
            });
        } else {
            after(loader.loadClass(BASE + "edit.manager.KeyMouseConfigManager").getDeclaredMethod("L"),
                    (target, arg) -> { if (editing) view.clear(); });
        }
        installed = true;
        // A hot reload can happen with an idle, already attached float window.
        main.post(() -> {
            synchronized (INPUT_LOCK) {
                if (!installed || window != null) return;
                try {
                    Field current = manager.getDeclaredField(layout.compact() ? "a" : "b");
                    if (current.getType() != root) return;
                    current.setAccessible(true);
                    ViewGroup live = (ViewGroup) current.get(null);
                    if (live != null && live.isAttachedToWindow()) attach(live);
                } catch (Exception error) {
                    backend.failed(error);
                }
            }
        });
    }

    private interface Callback {
        void invoke(Object target, Object arg) throws ReflectiveOperationException, JSONException;
    }

    private void after(Method method, Callback callback) {
        xposed.hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object result = chain.proceed();
            synchronized (INPUT_LOCK) {
                if (installed) callback.invoke(chain.getThisObject(), chain.getArgs().isEmpty() ? null : chain.getArg(0));
            }
            return result;
        });
    }

    private void attach(ViewGroup root) throws ReflectiveOperationException, JSONException {
        if (window == root) return;
        if (window != null) detach();
        Context context = root.getContext();
        pkg = (String) getPackage.invoke(feature.get(null));
        if (pkg == null || pkg.isEmpty()) return;
        prefs = context.getSharedPreferences("opluskeymap.sliders", Context.MODE_PRIVATE);
        View mainView = (View) getMain.invoke(root);
        editor = (View) getEditor.invoke(mainView);
        allowed = backend.isKeyboardAllowed();
        enabled = (Boolean) getEnabled.invoke(feature.get(null));
        items.addAll(SliderConfig.load(prefs, pkg));
        view = new SliderView(context, mainView, items, () -> {
            try {
                restoreStatus.invoke(editor);
            } catch (ReflectiveOperationException error) {
                backend.failed(error);
            }
        });
        window = root;
        view.setAlpha((Integer) getAlpha.invoke(feature.get(null)) / 100f);
        view.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            synchronized (INPUT_LOCK) {
                if (installed && view == v && !editing && (r - l != or - ol || b - t != ob - ot)) {
                    try {
                        rebuild();
                    } catch (ReflectiveOperationException error) {
                        backend.failed(error);
                    }
                }
            }
        });
        root.addView(view, 0, new ViewGroup.LayoutParams(-1, -1));
        edit(mainView.getVisibility() == View.VISIBLE);
        updateVisibility();
    }

    private void edit(boolean visible) throws ReflectiveOperationException, JSONException {
        if (visible == editing) return;
        if (visible) {
            stop();
            view.edit(editor);
            editing = true;
            view.setAlpha(1);
        } else {
            view.finish();
            editing = false;
            items.clear();
            items.addAll(SliderConfig.load(prefs, pkg));
            allowed = backend.isKeyboardAllowed();
            enabled = (Boolean) getEnabled.invoke(feature.get(null));
            view.setAlpha((Integer) getAlpha.invoke(feature.get(null)) / 100f);
            rebuild();
        }
        updateVisibility();
    }

    private void rebuild() throws ReflectiveOperationException {
        stop();
        sliders.clear();
        int w = view.getWidth(), h = view.getHeight();
        if (w == 0 || h == 0) return;
        for (SliderConfig item : items) {
            sliders.add(new LinearSlider(FIRST_POINTER - sliders.size(), item.minus.point(w, h),
                    item.plus.point(w, h), item.step, item.millis, backend));
        }
    }

    private void detach() throws ReflectiveOperationException {
        stop();
        view.finish();
        window.removeView(view);
        view = null;
        editor = null;
        window = null;
        editing = false;
        sliders.clear();
        items.clear();
    }

    void keyboard(boolean value) {
        if (allowed == value) return;
        allowed = value;
        updateVisibility();
    }

    private void updateVisibility() {
        if (view == null) return;
        SliderView current = view;
        int visibility = enabled && (editing || allowed) ? View.VISIBLE : View.INVISIBLE;
        if (Looper.myLooper() == main.getLooper()) current.setVisibility(visibility);
        else main.post(() -> current.setVisibility(visibility));
    }

    boolean binding() {
        return installed && editing && enabled && view.binding();
    }

    boolean bind(int code, String label) {
        return binding() && view.bind(code, label);
    }

    boolean scroll(float delta, boolean nativeEditing, boolean resetting) throws ReflectiveOperationException {
        if (!installed || !enabled || nativeEditing != editing) return false;
        int code = delta > 0 ? SliderConfig.WHEEL_UP : SliderConfig.WHEEL_DOWN;
        if (editing) return bind(code, delta > 0 ? "滚轮上" : "滚轮下");
        return allowed && dispatch(code, null, Math.abs(delta), resetting);
    }

    boolean key(KeyEvent event, boolean resetting) throws ReflectiveOperationException {
        int code = event.getKeyCode();
        return installed && !editing && enabled && code > 0 && dispatch(code, event, 0, resetting);
    }

    private boolean dispatch(int code, KeyEvent event, float notches, boolean resetting)
            throws ReflectiveOperationException {
        for (int i = 0; i < sliders.size(); i++) {
            SliderConfig item = items.get(i);
            if (item.plus.code != code && item.minus.code != code) continue;
            if (!pkg.equals(getPackage.invoke(feature.get(null)))) return false;
            if (resetting) return true;
            LinearSlider slider = sliders.get(i);
            boolean increase = item.plus.code == code;
            long now = SystemClock.uptimeMillis();
            if (event == null) {
                slider.scroll(increase, notches, now);
            } else {
                boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
                if (down && event.getRepeatCount() > 0) return true;
                slider.key(increase, down, code, now);
            }
            if (slider.needsTick() && !worker.hasCallbacks(frame)) worker.postDelayed(frame, 8);
            return true;
        }
        return false;
    }

    private void animate() {
        synchronized (INPUT_LOCK) {
            if (!installed || editing || !enabled || sliders.isEmpty()) return;
            try {
                if (!backend.isKeyboardAllowed() || !pkg.equals(getPackage.invoke(feature.get(null)))) {
                    stop();
                    return;
                }
                long now = SystemClock.uptimeMillis();
                boolean more = false;
                for (LinearSlider slider : sliders) more |= slider.tick(now);
                if (more && !worker.hasCallbacks(frame)) worker.postDelayed(frame, 8);
            } catch (Exception error) {
                backend.failed(error);
                try {
                    stop();
                } catch (ReflectiveOperationException failure) {
                    backend.failed(failure);
                }
            }
        }
    }

    void stop() throws ReflectiveOperationException {
        worker.removeCallbacks(frame);
        ReflectiveOperationException failure = null;
        for (LinearSlider slider : sliders) {
            try {
                slider.stop();
            } catch (ReflectiveOperationException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
        }
        if (failure != null) throw failure;
    }

    boolean canReload() {
        return !editing && sliders.stream().allMatch(LinearSlider::isIdle);
    }

    void uninstall() {
        installed = false;
        main.removeCallbacksAndMessages(null);
        if (window != null) main.post(() -> window.removeView(view));
    }
}
