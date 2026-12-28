package io.github.ffdvdgd.opluskeymap;

import android.graphics.PointF;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import io.github.libxposed.api.XposedInterface;

import static io.github.ffdvdgd.opluskeymap.DirectionalWheel.Direction;
import static io.github.ffdvdgd.opluskeymap.DirectionalWheel.Key;
import static io.github.ffdvdgd.opluskeymap.DirectionalWheel.Point;

final class WheelHook implements DirectionalWheel.Backend {
    private static final String BASE = "com.oplus.games.feature.keymousemapping.";
    private static final String TAG = "GameHubWheels";
    private static volatile WheelHook instance;
    private final XposedInterface xposed;
    private final boolean compact;
    private final Map<Object, DirectionalWheel> wheels = new IdentityHashMap<>();
    private final ThreadLocal<Boolean> adding = new ThreadLocal<>();
    private final ThreadLocal<Dispatch> dispatch = new ThreadLocal<>();
    private final Object touch;
    private final Object config;
    private final Object ban;
    private final Object conversion;
    private final Field contacts;
    private final Field configListField;
    private final Method configurations;
    private final Method type;
    private final Method combine;
    private final Method[] directions = new Method[5];
    private final Method keyCode;
    private final Method keyX;
    private final Method keyY;
    private final Method content;
    private final Method lookup;
    private final Method alternative;
    private final Method convertible;
    private final Method keyboardAllowed;
    private final Field keyboardAllowedField;
    private final Method contactId;
    private final Method contactCode;
    private final Method contactTool;
    private final Method contactPoint;
    private final Field contactIdField;
    private final Field contactCodeField;
    private final Field contactToolField;
    private final Field contactPointField;
    private final Constructor<?> point;
    private final Method convert;
    private final Method jitter;
    private final Method jitterOffset;
    private final Method down;
    private final Method move;
    private final Method up;
    private final Object inputService;
    private final Method inject;
    private final float fastOffset;
    private final Method getGameState;
    private final Field gamePkg;
    private final DirectionalWheel.Scheduler scheduler;
    private final HandlerThread worker;
    private final Handler handler;
    private SliderHook sliders;
    private volatile boolean ready;
    private boolean resetting;

    static void install(XposedInterface xposed, ClassLoader loader) {
        try {
            WheelHook hook = new WheelHook(xposed, loader);
            hook.ready = true;
            xposed.log(Log.INFO, TAG, "multiple directional wheels installed");
        } catch (Throwable error) {
            try {
                Thread worker = uninstall();
                if (worker != null) worker.join();
            } catch (Throwable cleanup) {
                error.addSuppressed(cleanup);
            }
            xposed.log(Log.ERROR, TAG, "multiple wheels unavailable; editor limit unchanged", error);
        }
    }

    private WheelHook(XposedInterface xposed, ClassLoader loader) throws ReflectiveOperationException {
        this.xposed = xposed;
        KeyboardHook.Layout layout = KeyboardHook.layout(loader);
        compact = layout.compact();
        boolean named = layout == KeyboardHook.Layout.NAMED;
        Class<?> touchType = KeyboardHook.touchControl(loader, layout);
        Class<?> configType = loader.loadClass(BASE + (compact ? "edit.manager.a" : "edit.manager.KeyMouseConfigManager"));
        Class<?> banType = compact ? loader.loadClass(layout.switches()) : loader.loadClass(BASE + (named ? "a" : "b"));
        Class<?> conversionType = compact ? null
                : loader.loadClass(named ? BASE + "util.KeyCodeConversion" : "wf0.a");
        Class<?> contactType = compact ? loader.loadClass(layout.contact())
                : loader.loadClass(BASE + "TouchControlManagerNew$" + (named ? "b" : "c"));
        Class<?> pointType = loader.loadClass(BASE + "PointF");
        Class<?> listener = loader.loadClass("android.hardware.input.OplusInputManager$InputFilterListener");
        touch = singleton(touchType);
        config = compact ? null : singleton(configType);
        ban = compact ? null : singleton(banType);
        conversion = compact ? null : singleton(conversionType);
        contacts = touchType.getDeclaredField("c");
        if (!List.class.isAssignableFrom(contacts.getType()) || !Modifier.isStatic(contacts.getModifiers())) {
            throw new NoSuchFieldException("touch contacts type changed");
        }
        contacts.setAccessible(true);
        if (compact) {
            configListField = configType.getDeclaredField("b");
            if (!List.class.isAssignableFrom(configListField.getType())
                    || !Modifier.isStatic(configListField.getModifiers())) {
                throw new NoSuchFieldException("compact config list changed");
            }
            configListField.setAccessible(true);
            configurations = null;
            lookup = staticMethod(configType, "h", int.class);
        } else {
            configListField = null;
            configurations = method(configType, "z");
            lookup = method(configType, "u", int.class);
        }
        Class<?> mappingType = lookup.getReturnType();
        type = method(mappingType, "getType");
        combine = method(mappingType, "getCombineContent");
        Class<?> combineType = combine.getReturnType();
        String[] names = {"getTop", "getBottom", "getLeft", "getRight", "getCenter"};
        for (int i = 0; i < names.length; i++) directions[i] = method(combineType, names[i]);
        Class<?> keyType = directions[0].getReturnType();
        keyCode = method(keyType, "getKeyCode");
        keyX = method(keyType, "getKeyX");
        keyY = method(keyType, "getKeyY");
        content = method(keyType, "getContent");
        point = pointType.getDeclaredConstructor(float.class, float.class);
        if (compact) {
            alternative = null;
            convertible = null;
            keyboardAllowed = null;
            keyboardAllowedField = staticVolatileField(banType, layout.keyboardFlag(), boolean.class);
            contactId = null;
            contactPoint = null;
            contactCode = null;
            contactTool = null;
            contactIdField = instanceField(contactType, "a", int.class);
            contactCodeField = instanceField(contactType, "b", int.class);
            contactPointField = instanceField(contactType, "c", pointType);
            contactToolField = instanceField(contactType, "d", int.class);
            convert = staticMethod(touchType, "i", pointType);
            jitter = staticMethod(touchType, "h", pointType);
            jitterOffset = staticMethod(touchType, "g", float.class);
            down = staticMethod(touchType, "n", int.class, pointType, int.class, boolean.class, Integer.class);
            move = staticMethod(touchType, "p", pointType, int.class, boolean.class);
            up = staticMethod(touchType, "q", touchType, int.class, pointType, int.class,
                    InputEvent.class, Integer.class, int.class);
            Class<?> gameState = loader.loadClass(layout.gameState());
            getGameState = staticMethod(gameState, "a");
            if (getGameState.getReturnType() != gameState) {
                throw new NoSuchMethodException("compact game state getter changed");
            }
            gamePkg = instanceField(gameState, "a", String.class);
            fastOffset = 650f;
        } else {
            alternative = method(conversionType, "a", int.class);
            convertible = method(conversionType, "e", int.class);
            keyboardAllowed = method(banType, named ? "a" : "b");
            keyboardAllowedField = null;
            contactId = method(contactType, "a");
            contactPoint = method(contactType, "b");
            contactCode = method(contactType, "c");
            contactTool = method(contactType, "d");
            contactIdField = null;
            contactCodeField = null;
            contactPointField = null;
            contactToolField = null;
            convert = method(touchType, named ? "F" : "H", pointType);
            jitter = method(touchType, named ? "y" : "A", pointType);
            jitterOffset = method(touchType, named ? "x" : "z", float.class);
            down = method(touchType, named ? "N" : "P", int.class, pointType, int.class,
                    boolean.class, Integer.class);
            move = method(touchType, named ? "P" : "R", pointType, int.class, boolean.class);
            up = method(touchType, named ? "Q" : "S", int.class, pointType, int.class,
                    boolean.class, InputEvent.class, Integer.class);
            Class<?> device = loader.loadClass("com.coloros.gamespaceui.utils." + (named ? "u" : "y"));
            Class<?> geometry = loader.loadClass(named ? "cc0.a" : "wf0.b");
            fastOffset = (Float) method(geometry,
                    (Boolean) method(device, "b").invoke(singleton(device)) ? "e" : "f")
                    .invoke(singleton(geometry));
            getGameState = null;
            gamePkg = null;
        }
        inputService = KeyboardHook.oplusInputService(loader, layout);
        inject = method(loader.loadClass("android.hardware.input.IOplusInputManager"),
                "injectShoulderTouchEvent", MotionEvent.class, int.class);

        worker = new HandlerThread("KeymapWheels");
        instance = this;
        worker.start();
        handler = new Handler(worker.getLooper());
        scheduler = new DirectionalWheel.Scheduler() {
            public void post(Runnable task) { handler.postDelayed(task, 1); }
            public void remove(Runnable task) { handler.removeCallbacks(task); }
        };

        // Extend native lookup/validation, but keep its direct-key and first-wheel priority.
        intercept(lookup, chain -> {
            Object result = chain.proceed();
            if (!ready || result != null) return result;
            return findWheel((Integer) chain.getArg(0));
        });
        if (compact) {
            installCompactHooks(loader, touchType, configType, mappingType, combineType, keyType, listener);
        } else {
            installLegacyHooks(loader, touchType, configType, listener, named);
        }
        try {
            sliders = new SliderHook(xposed, loader, layout, this, handler);
            xposed.log(Log.INFO, TAG, "two-key sliders installed");
        } catch (Exception error) {
            xposed.log(Log.ERROR, TAG, "slider editor unavailable; keeping native mappings", error);
        }
    }

    private void installLegacyHooks(ClassLoader loader, Class<?> touchType, Class<?> configType,
            Class<?> listener, boolean named) throws ReflectiveOperationException {
        intercept(method(configType, "i", String.class), chain -> {
            Object result = chain.proceed();
            if (!ready || Boolean.TRUE.equals(result)) return result;
            for (Object mapping : mappings()) {
                if ((Integer) type.invoke(mapping) != 2) continue;
                Object keys = combine.invoke(mapping);
                if (keys == null) continue;
                for (int i = 0; i < 4; i++) {
                    Object key = directions[i].invoke(keys);
                    if (key != null && chain.getArg(0).equals(content.invoke(key))) return true;
                }
            }
            return false;
        });
        Method editing = method(configType, "K");
        Method label = method(conversion.getClass(), "f", int.class);
        // Leave screen/game/edit/ban guards in the original key handler.
        intercept(method(touchType, named ? "E" : "G", listener, KeyEvent.class, int.class), chain -> {
            if (!ready) return chain.proceed();
            synchronized (KeyboardHook.INPUT_LOCK) {
                if (!ready) return chain.proceed();
                if (sliders != null && sliders.binding() && (Boolean) editing.invoke(config)) {
                    KeyEvent event = (KeyEvent) chain.getArg(1);
                    if (event.getAction() == KeyEvent.ACTION_UP) {
                        int code = event.getKeyCode();
                        String text = (String) label.invoke(conversion, code);
                        if (text != null && !text.isEmpty() && sliders.bind(code, text)) return null;
                    }
                }
                Dispatch previous = dispatch.get();
                dispatch.set(new Dispatch(null));
                try {
                    return chain.proceed();
                } finally {
                    dispatch.set(previous);
                    checkKeyboard();
                }
            }
        });
        intercept(method(touchType, named ? "w" : "y", KeyEvent.class, Boolean.class), chain -> {
            Dispatch current = dispatch.get();
            if (!ready || current == null) return chain.proceed();
            KeyEvent event = (KeyEvent) chain.getArg(0);
            int code = event.getKeyCode();
            if (sliders != null && sliders.key(event, resetting)) {
                current.handled = true;
                return null;
            }
            Object mapping = lookup.invoke(config, code);
            if (mapping == null && (Boolean) convertible.invoke(conversion, code)) {
                Integer other = (Integer) alternative.invoke(conversion, code);
                if (other != null) {
                    code = other;
                    mapping = lookup.invoke(config, code);
                }
            }
            if (mapping == null || (Integer) type.invoke(mapping) != 2 || mapping == firstWheel()) {
                return chain.proceed();
            }
            // Native repeats are forwarded, without modifying the wheel's pressed-key list.
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() != 0) return null;
            current.handled = true;
            if (resetting) return null;
            handleWheelKey(mapping, code, event.getAction());
            return null;
        });
        intercept(method(touchType, named ? "n" : "p", listener, InputEvent.class, int.class), chain -> {
            Dispatch current = dispatch.get();
            return ready && current != null && current.handled ? null : chain.proceed();
        });
        // A native mouse/keyboard callback can recycle a slot on another dispatcher.
        // Serialize contact replacement with our identity check and MOVE injection.
        for (Method mutation : new Method[] {down, up, method(touchType, named ? "o" : "q", int.class)}) {
            intercept(mutation, chain -> {
                if (!ready) return chain.proceed();
                synchronized (KeyboardHook.INPUT_LOCK) {
                    return chain.proceed();
                }
            });
        }
        intercept(method(configType, "O", boolean.class), chain -> {
            synchronized (KeyboardHook.INPUT_LOCK) {
                if (ready && (Boolean) chain.getArg(0)) stopAll();
                return chain.proceed();
            }
        });
        Class<?> feature = loader.loadClass(BASE + "KeyMouseMappingFeature");
        for (Method stop : new Method[] {method(configType, "f"),
                method(touchType, named ? "q" : "s"), method(feature, "unSetInputFilter")}) {
            intercept(stop, chain -> {
                synchronized (KeyboardHook.INPUT_LOCK) {
                    if (ready) stopAll();
                    return chain.proceed();
                }
            });
        }

        // Remove the editor restriction only after runtime hooks are all in place.
        Class<?> editor = loader.loadClass(BASE + "edit.KeyMouseMappingMainView");
        Class<?> views = loader.loadClass(BASE + "edit.manager.MappingViewManager");
        Method initialized = method(configType, "B");
        intercept(method(views, named ? "f" : "j", int.class), chain ->
                ready && Boolean.TRUE.equals(adding.get()) && (Integer) chain.getArg(0) == 2
                        ? null : chain.proceed());
        intercept(method(editor, named ? "o" : "p", loader.loadClass("kotlin.Pair"), int.class, int.class), chain -> {
            if (!ready || (Integer) chain.getArg(1) != 2) return chain.proceed();
            Object[] args = chain.getArgs().toArray();
            if (firstWheel() != null) {
                args[2] = nextWheelId();
            }
            Boolean previous = adding.get();
            adding.set(true);
            try {
                return chain.proceed(args);
            } finally {
                adding.set(previous);
            }
        });
        intercept(method(editor, "setDirectionalWheelEnableState", boolean.class), chain -> {
            if (!ready || !(Boolean) initialized.invoke(config)) return chain.proceed();
            return chain.proceed(new Object[] {true});
        });
    }

    private void installCompactHooks(ClassLoader loader, Class<?> touchType, Class<?> configType,
            Class<?> mappingType, Class<?> combineType, Class<?> keyType, Class<?> listener)
            throws ReflectiveOperationException {
        Class<?> inputListener = KeyboardHook.inputListener(loader, touchType, KeyboardHook.Layout.COMPACT);
        Method onInputEvent = method(inputListener, "onInputEvent", InputEvent.class, int.class);
        Method resolvePoint = staticMethod(touchType, "f", int.class, Boolean.class);
        Method forward = staticMethod(touchType, "c", listener, InputEvent.class, int.class);
        Method removeContact = staticMethod(touchType, "d", int.class);
        Method stopTasks = staticMethod(touchType, "e");
        Class<?> floatView = loader.loadClass(BASE + "KeyMouseFloatView");
        Method enterEdit = method(floatView, "c");
        Class<?> keyListenerType = floatView.getDeclaredField("e").getType();
        Method onEditorKey = method(keyListenerType, "onKeyEvent", int.class, String.class);
        Method keyUsed = staticMethod(configType, "b", int.class);
        Class<?> feature = loader.loadClass(BASE + "KeyMouseMappingFeature");
        Method unsetFilter = method(feature, "unSetInputFilter");
        Method gameStop = method(feature, "gameStop", String.class, boolean.class);
        Class<?> views = loader.loadClass(BASE + "edit.manager.b");
        Method cancelEdit = staticMethod(views, "c");
        Method unselectOthers = staticMethod(views, "h", mappingType);
        Class<?> mainView = loader.loadClass(BASE + "edit.KeyMouseMainView");
        Class<?> editor = method(mainView, "getKeyMouseMappingMainView").getReturnType();
        Class<?> pairType = loader.loadClass("kotlin.Pair");
        Method pairFirst = method(pairType, "getFirst");
        Method pairSecond = method(pairType, "getSecond");
        Method addKey = method(editor, "h", pairType, int.class, int.class);
        Method addConfigView = staticMethod(editor, "g", mappingType);
        Method setWheelEnabled = method(editor, "setDirectionalWheelEnableState", boolean.class);
        Field initFinish = staticVolatileField(configType, "d", boolean.class);
        Constructor<?> mappingCtor = mappingType.getDeclaredConstructor(
                int.class, String.class, float.class, float.class, combineType);
        mappingCtor.setAccessible(true);
        Method setKeyCode = method(keyType, "setKeyCode", int.class);
        if (keyUsed.getReturnType() != boolean.class || addKey.getReturnType() != boolean.class) {
            throw new NoSuchMethodException("compact wheel signatures changed");
        }

        // Extend inlined content-based duplicate check (e.g. Left/Right Shift/Ctrl/Alt) across all wheels.
        intercept(onEditorKey, chain -> {
            if (ready) {
                int code = (Integer) chain.getArg(0);
                String label = (String) chain.getArg(1);
                if (sliders != null && sliders.bind(code, label)) return null;
                if (label != null) {
                    int duplicate = findWheelDirectionKeyCodeByContent(label);
                    if (duplicate > 0 && duplicate != code && (Boolean) keyUsed.invoke(null, duplicate)) {
                        return chain.proceed(new Object[] {duplicate, label});
                    }
                }
            }
            return chain.proceed();
        });
        // Leave screen/game/edit/ban guards in the native listener.
        intercept(onInputEvent, chain -> {
            Object raw = chain.getArg(0);
            if (!ready || !(raw instanceof KeyEvent)) return chain.proceed();
            synchronized (KeyboardHook.INPUT_LOCK) {
                if (!ready) return chain.proceed();
                Dispatch previous = dispatch.get();
                dispatch.set(new Dispatch((KeyEvent) raw));
                try {
                    return chain.proceed();
                } finally {
                    dispatch.set(previous);
                    checkKeyboard();
                }
            }
        });
        // Called inside lyf.onInputEvent only after game/screen/edit/ban guards pass (with keyCode >= 0).
        intercept(resolvePoint, chain -> {
            Dispatch current = dispatch.get();
            if (!ready || current == null || current.event == null) return chain.proceed();
            if (current.handled || current.repeated) return null;
            int code = (Integer) chain.getArg(0);
            if (code < 0) return chain.proceed();
            if (sliders != null && sliders.key(current.event, resetting)) {
                current.handled = true;
                return null;
            }
            Object mapping = lookup.invoke(null, code);
            if (mapping == null || (Integer) type.invoke(mapping) != 2 || mapping == firstWheel()) {
                return chain.proceed();
            }
            KeyEvent event = current.event;
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() != 0) {
                current.repeated = true;
                return null;
            }
            current.handled = true;
            if (resetting) return null;
            handleWheelKey(mapping, code, event.getAction());
            return null;
        });
        intercept(forward, chain -> {
            Dispatch current = dispatch.get();
            return ready && current != null && current.handled ? null : chain.proceed();
        });
        // A native mouse/keyboard callback can recycle a slot on another dispatcher.
        // Serialize contact replacement with our identity check and MOVE injection.
        for (Method mutation : new Method[] {down, up, removeContact}) {
            intercept(mutation, chain -> {
                if (!ready) return chain.proceed();
                synchronized (KeyboardHook.INPUT_LOCK) {
                    return chain.proceed();
                }
            });
        }
        for (Method stop : new Method[] {enterEdit, stopTasks, unsetFilter, gameStop, cancelEdit}) {
            intercept(stop, chain -> {
                synchronized (KeyboardHook.INPUT_LOCK) {
                    if (ready) stopAll();
                    return chain.proceed();
                }
            });
        }

        // Remove the editor restriction only after runtime hooks are all in place.
        intercept(addKey, chain -> {
            if (!ready || (Integer) chain.getArg(1) != 2 || firstWheel() == null) {
                return chain.proceed();
            }
            String pkg = (String) gamePkg.get(getGameState.invoke(null));
            if (pkg == null) return Boolean.FALSE;
            Object pair = chain.getArg(0);
            float x = ((Number) pairFirst.invoke(pair)).intValue() / 2.0f;
            float y = ((Number) pairSecond.invoke(pair)).intValue() / 2.0f;
            Object mapping = mappingCtor.newInstance(2, pkg, x, y, null);
            setKeyCode.invoke(mapping, nextWheelId());
            addConfigView.invoke(null, mapping);
            unselectOthers.invoke(null, mapping);
            return Boolean.TRUE;
        });
        intercept(setWheelEnabled, chain -> {
            if (!ready || !initFinish.getBoolean(null)) return chain.proceed();
            return chain.proceed(new Object[] {true});
        });
    }

    private void handleWheelKey(Object mapping, int code, int action) {
        try {
            List<Key> keys = keys(mapping);
            DirectionalWheel wheel = wheels.get(mapping);
            if (wheel == null) {
                Point left = keys.stream().filter(k -> k.direction() == Direction.LEFT)
                        .findFirst().get().point();
                Point right = keys.stream().filter(k -> k.direction() == Direction.RIGHT)
                        .findFirst().get().point();
                wheel = new DirectionalWheel((Integer) keyCode.invoke(mapping), left.midpoint(right),
                        currentFastOffset(), this, scheduler, KeyboardHook.INPUT_LOCK);
                wheels.put(mapping, wheel);
            }
            for (Key key : keys) {
                if (key.code() != code) continue;
                if (action == KeyEvent.ACTION_DOWN) wheel.down(key);
                else if (action == KeyEvent.ACTION_UP) wheel.up(key.direction());
                break;
            }
        } catch (Exception error) {
            failed(error);
        }
    }

    private float currentFastOffset() throws ReflectiveOperationException {
        if (!compact) return fastOffset;
        String pkg = (String) gamePkg.get(getGameState.invoke(null));
        return "com.tencent.tmgp.cod".equals(pkg) ? 750f : 650f;
    }

    private int nextWheelId() throws ReflectiveOperationException {
        int id = -2000;
        List<Integer> used = new ArrayList<>();
        for (Object mapping : mappings()) used.add((Integer) keyCode.invoke(mapping));
        while (used.contains(id)) id--;
        return id;
    }

    private int findWheelDirectionKeyCodeByContent(String label) throws ReflectiveOperationException {
        for (Object mapping : mappings()) {
            if ((Integer) type.invoke(mapping) != 2) continue;
            Object keys = combine.invoke(mapping);
            if (keys == null) continue;
            for (int i = 0; i < 4; i++) {
                Object key = directions[i].invoke(keys);
                if (key != null && label.equals(content.invoke(key))) {
                    return (Integer) keyCode.invoke(key);
                }
            }
        }
        return -1;
    }

    boolean isKeyboardAllowed() throws ReflectiveOperationException {
        return compact ? keyboardAllowedField.getBoolean(null) : (Boolean) keyboardAllowed.invoke(ban);
    }

    private void checkKeyboard() throws ReflectiveOperationException {
        boolean allowed = isKeyboardAllowed();
        if (!allowed) stopAll();
        if (sliders != null) sliders.keyboard(allowed);
    }

    // Called from the guarded mouse input listener with INPUT_LOCK held.
    static boolean scroll(float delta, boolean editing) throws ReflectiveOperationException {
        WheelHook hook = instance;
        return hook != null && hook.ready && hook.sliders != null
                && hook.sliders.scroll(delta, editing, hook.resetting);
    }

    static boolean canReload() {
        if (instance == null) return true;
        if (instance.resetting) return false;
        if (instance.sliders != null && !instance.sliders.canReload()) return false;
        return instance.wheels.values().stream().allMatch(DirectionalWheel::isIdle);
    }

    // Called with INPUT_LOCK held; join the returned thread only after releasing it.
    static Thread uninstall() throws ReflectiveOperationException {
        if (instance == null) return null;
        WheelHook old = instance;
        old.ready = false;
        old.stopAll();
        if (old.sliders != null) old.sliders.uninstall();
        if (old.handler != null) old.handler.removeCallbacksAndMessages(null);
        old.worker.quit();
        instance = null;
        return old.worker;
    }

    static void beginReset() throws ReflectiveOperationException {
        if (instance == null || instance.resetting) return;
        instance.resetting = true;
        instance.stopAll();
    }

    static void finishReset() {
        if (instance != null) instance.resetting = false;
    }

    private void stopAll() throws ReflectiveOperationException {
        ReflectiveOperationException failure = null;
        if (sliders != null) {
            try {
                sliders.stop();
            } catch (ReflectiveOperationException error) {
                failure = error;
            }
        }
        for (DirectionalWheel wheel : wheels.values()) {
            try {
                wheel.stop();
            } catch (ReflectiveOperationException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
        }
        if (failure != null) throw failure;
        wheels.clear();
    }

    private List<?> mappings() throws ReflectiveOperationException {
        return compact ? (List<?>) configListField.get(null) : (List<?>) configurations.invoke(config);
    }

    private Object firstWheel() throws ReflectiveOperationException {
        for (Object mapping : mappings()) if ((Integer) type.invoke(mapping) == 2) return mapping;
        return null;
    }

    private Object findWheel(int code) throws ReflectiveOperationException {
        for (Object mapping : mappings()) {
            if ((Integer) type.invoke(mapping) != 2) continue;
            for (Key key : keys(mapping)) if (key.code() == code) return mapping;
        }
        return null;
    }

    private List<Key> keys(Object mapping) throws ReflectiveOperationException {
        List<Key> result = new ArrayList<>();
        Object values = combine.invoke(mapping);
        if (values == null) return result;
        for (int i = 0; i < directions.length; i++) {
            Object key = directions[i].invoke(values);
            if (key != null) result.add(new Key((Integer) keyCode.invoke(key), Direction.values()[i],
                    new Point((Float) keyX.invoke(key), (Float) keyY.invoke(key))));
        }
        return result;
    }

    private Object nativePoint(Point value) throws ReflectiveOperationException {
        return point.newInstance(value.x(), value.y());
    }

    private Point position(Object value) {
        PointF point = (PointF) value;
        return new Point(point.x, point.y);
    }

    private int contactId(Object contact) throws ReflectiveOperationException {
        return compact ? contactIdField.getInt(contact) : (Integer) contactId.invoke(contact);
    }

    private int contactCode(Object contact) throws ReflectiveOperationException {
        return compact ? contactCodeField.getInt(contact) : (Integer) contactCode.invoke(contact);
    }

    private int contactTool(Object contact) throws ReflectiveOperationException {
        return compact ? contactToolField.getInt(contact) : (Integer) contactTool.invoke(contact);
    }

    private Object contactPoint(Object contact) throws ReflectiveOperationException {
        return compact ? contactPointField.get(contact) : contactPoint.invoke(contact);
    }

    public Point convert(Point value) throws ReflectiveOperationException {
        return position(convert.invoke(compact ? null : touch, nativePoint(value)));
    }

    public Point jitter(Point value) throws ReflectiveOperationException {
        return position(jitter.invoke(compact ? null : touch, nativePoint(value)));
    }

    public float jitterOffset(float value) throws ReflectiveOperationException {
        return (Float) jitterOffset.invoke(compact ? null : touch, value);
    }

    public Object down(int pointer, Point value, int key) throws ReflectiveOperationException {
        down.invoke(compact ? null : touch, pointer, nativePoint(value), -1, false, key);
        for (Object contact : (List<?>) contacts.get(null)) {
            if (contactCode(contact) == pointer && contactTool(contact) == -1) {
                return contact;
            }
        }
        return null;
    }

    public boolean alive(Object contact) throws ReflectiveOperationException {
        if (contact == null) return false;
        for (Object value : (List<?>) contacts.get(null)) if (value == contact) return true;
        return false;
    }

    public void move(Object contact, Point value) throws ReflectiveOperationException {
        move.invoke(compact ? null : touch, nativePoint(value), contactId(contact), false);
        // Native UP reads the stored DOWN point. Sliders must release at the last MOVE.
        if (contactCode(contact) <= SliderHook.FIRST_POINTER) {
            ((PointF) contactPoint(contact)).set(value.x(), value.y());
        }
    }

    public void up(Object contact, boolean force) throws ReflectiveOperationException {
        if (!force) {
            if (compact) {
                up.invoke(null, touch, contactCode(contact), contactPoint(contact), -1, null, null, 56);
            } else {
                up.invoke(touch, contactCode(contact), contactPoint(contact), -1, false, null, null);
            }
            return;
        }
        // The OEM wrapper drops UP outside game mode. Release only this exact owned contact.
        PointF value = (PointF) contactPoint(contact);
        long now = SystemClock.uptimeMillis();
        MotionEvent event = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, value.x, value.y, 0);
        event.setSource(0x1002);
        try {
            inject.invoke(inputService, event, contactId(contact) + 11);
        } finally {
            event.recycle();
        }
        ((List<?>) contacts.get(null)).removeIf(valueInList -> valueInList == contact);
    }

    public void failed(Exception error) {
        xposed.log(Log.ERROR, TAG, "mapped touch input failed", error);
    }

    private void intercept(Method method, XposedInterface.Hooker hooker) {
        xposed.hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(hooker);
    }

    private static Object singleton(Class<?> type) throws ReflectiveOperationException {
        Field field = type.getDeclaredField("a");
        if (field.getType() != type || !Modifier.isStatic(field.getModifiers())) {
            throw new NoSuchFieldException(type.getName() + ".a type changed");
        }
        field.setAccessible(true);
        return field.get(null);
    }

    private static Field staticVolatileField(Class<?> type, String name, Class<?> expected)
            throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        if (field.getType() != expected || !Modifier.isStatic(field.getModifiers())
                || !Modifier.isVolatile(field.getModifiers())) {
            throw new NoSuchFieldException(type.getName() + "." + name + " type changed");
        }
        field.setAccessible(true);
        return field;
    }

    private static Field instanceField(Class<?> type, String name, Class<?> expected)
            throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        if (field.getType() != expected || Modifier.isStatic(field.getModifiers())) {
            throw new NoSuchFieldException(type.getName() + "." + name + " type changed");
        }
        field.setAccessible(true);
        return field;
    }

    private static Method method(Class<?> type, String name, Class<?>... args)
            throws ReflectiveOperationException {
        Method method = type.getDeclaredMethod(name, args);
        method.setAccessible(true);
        return method;
    }

    private static Method staticMethod(Class<?> type, String name, Class<?>... args)
            throws ReflectiveOperationException {
        Method method = method(type, name, args);
        if (!Modifier.isStatic(method.getModifiers())) {
            throw new NoSuchMethodException(type.getName() + "." + name);
        }
        return method;
    }

    private static final class Dispatch {
        final KeyEvent event;
        boolean handled;
        boolean repeated;

        Dispatch(KeyEvent event) {
            this.event = event;
        }
    }
}
