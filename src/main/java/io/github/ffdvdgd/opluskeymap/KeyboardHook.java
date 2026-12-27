package io.github.ffdvdgd.opluskeymap;

import android.app.Application;
import android.app.KeyguardManager;
import android.content.Context;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyEvent;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

public final class KeyboardHook extends XposedModule {
    enum Layout {
        LEGACY, NAMED, COMPACT, COMPACT_112;

        boolean compact() { return this == COMPACT || this == COMPACT_112; }
        String gameState() { return this == COMPACT_112 ? "kb3" : "q63"; }
        String contact() { return this == COMPACT_112 ? "p6g" : "kyf"; }
        String switches() { return this == COMPACT_112 ? "wn4" : "pjh"; }
        String keyboardFlag() { return this == COMPACT_112 ? "q" : "i"; }
    }

    private static final String TARGET = "com.oplus.games";
    static final String BASE = "com.oplus.games.feature.keymousemapping.";
    // Keep the same monitor across generations, including in-flight native callbacks.
    static Object INPUT_LOCK = new Object();
    private Context targetContext;
    private ClassLoader targetLoader;
    private Handler main;
    private volatile boolean initialized;

    @Override
    public void onPackageReady(PackageReadyParam pkg) {
        if (!TARGET.equals(pkg.getPackageName()) || !TARGET.equals(Application.getProcessName())) {
            return;
        }

        try {
            Method attach = Application.class.getDeclaredMethod("attach", Context.class);
            hook(attach).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                Context context = (Context) chain.getArg(0);
                install(context, pkg.getClassLoader(), null);
                return result;
            });
        } catch (Throwable error) {
            log(Log.ERROR, "GameHubKeyboard", "cannot hook Application.attach", error);
        }
    }

    @Override
    public boolean onHotReloading(HotReloadingParam param) {
        try {
            Thread worker;
            synchronized (INPUT_LOCK) {
                if (!initialized || !MouseIdleHook.canReload() || !WheelHook.canReload()) {
                    log(Log.INFO, "GameHubKeyboard", "hot reload refused; module or input is not ready");
                    return false;
                }
                // Only framework/app objects cross classloaders, never module instances.
                param.setSavedInstanceState(new Object[] {
                        targetContext, targetLoader, INPUT_LOCK, MouseIdleHook.reloadState()});
                initialized = false;
                if (main != null) main.removeCallbacksAndMessages(null);
                MouseIdleHook.uninstall();
                worker = WheelHook.uninstall();
            }
            // A dequeued animation may still be waiting for INPUT_LOCK.
            if (worker != null) worker.join();
            return true;
        } catch (Throwable error) {
            log(Log.ERROR, "GameHubKeyboard", "hot reload cleanup failed", error);
            return false;
        }
    }

    @Override
    public void onHotReloaded(HotReloadedParam param) {
        Object[] state = (Object[]) param.getSavedInstanceState();
        INPUT_LOCK = state[2];
        synchronized (INPUT_LOCK) {
            param.getOldHookHandles().forEach(HookHandle::unhook);
            // Application.attach has already run; install directly in the live app.
            install((Context) state[0], (ClassLoader) state[1], (boolean[]) state[3]);
        }
        log(Log.INFO, "GameHubKeyboard", "hot reload completed");
    }

    private void install(Context context, ClassLoader loader, boolean[] mouseState) {
        targetContext = context;
        targetLoader = loader;
        main = new Handler(Looper.getMainLooper());
        Layout layout = null;
        try {
            long version = context.getPackageManager()
                    .getPackageInfo(TARGET, 0).getLongVersionCode();
            layout = layout(loader);
            Class<?> manager = keyboardManager(loader, layout);
            Method official = manager.getDeclaredMethod(
                    layout.compact() ? "c" : "i", InputDevice.class);
            Method external = InputDevice.class.getDeclaredMethod("isExternal");
            if (official.getReturnType() != boolean.class
                    || Modifier.isStatic(official.getModifiers()) != layout.compact()) {
                log(Log.WARN, "GameHubKeyboard", "keyboard check signature changed in version "
                        + version + "; no changes applied");
                return;
            }
            hook(official).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(check -> {
                Object original = check.proceed();
                InputDevice device = (InputDevice) check.getArg(0);
                return device != null && isAttachedKeyboard(device) ? Boolean.TRUE : original;
            });
            // OPlus classifies scrcpy's BUS_VIRTUAL UHID device as
            // internal. Normalize attached full keyboards only in
            // the game assistant, never in system_server or the game.
            hook(external).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(check -> {
                Object original = check.proceed();
                InputDevice device = (InputDevice) check.getThisObject();
                return isAttachedKeyboard(device) ? Boolean.TRUE : original;
            });
            log(Log.INFO, "GameHubKeyboard", "vendor gate removed for " + TARGET + " " + version);
        } catch (Throwable error) {
            log(Log.ERROR, "GameHubKeyboard", "hook not installed", error);
        }
        installFunctionKeys(context, loader, layout);
        MouseIdleHook.install(this, loader, context, mouseState);
        WheelHook.install(this, loader);
        initialized = true;
    }

    static Layout layout(ClassLoader loader) throws ClassNotFoundException {
        try {
            loader.loadClass(BASE + "TouchControlManagerNew");
        } catch (ClassNotFoundException ignored) {
            loader.loadClass(BASE + "c");
            // In the newer compact layout zl9 is an unrelated interface, not the keyboard manager.
            if (loader.loadClass("zl9").isInterface()) {
                loader.loadClass("yq9");
                return Layout.COMPACT_112;
            }
            return Layout.COMPACT;
        }
        try {
            loader.loadClass(BASE + "KeyboardManager");
            return Layout.NAMED;
        } catch (ClassNotFoundException ignored) {
            return Layout.LEGACY;
        }
    }

    static Class<?> keyboardManager(ClassLoader loader, Layout layout) throws ReflectiveOperationException {
        if (layout == Layout.NAMED) return loader.loadClass(BASE + "KeyboardManager");
        if (layout == Layout.LEGACY) return loader.loadClass(BASE + "c");
        Class<?> manager = loader.loadClass(layout == Layout.COMPACT_112 ? "yq9" : "zl9");
        // Verify structure without triggering <clinit>, which accesses the application context.
        Field input = manager.getDeclaredField("c");
        Method attached = manager.getDeclaredMethod("a");
        if (!Modifier.isStatic(input.getModifiers())
                || !InputManager.class.isAssignableFrom(input.getType())
                || !Modifier.isStatic(attached.getModifiers())
                || attached.getReturnType() != boolean.class) {
            throw new NoSuchMethodException("compact keyboard manager changed");
        }
        return manager;
    }

    static Class<?> touchControl(ClassLoader loader, Layout layout) throws ClassNotFoundException {
        return loader.loadClass(BASE + (layout.compact() ? "c" : "TouchControlManagerNew"));
    }

    static Class<?> inputListener(ClassLoader loader, Class<?> touch, Layout layout)
            throws ReflectiveOperationException {
        if (!layout.compact()) return loader.loadClass(BASE + "TouchControlManagerNew$d");
        Class<?> listenerType = loader.loadClass("android.hardware.input.OplusInputManager$InputFilterListener");
        Field field = touch.getDeclaredField("j");
        if (!Modifier.isStatic(field.getModifiers()) || !listenerType.isAssignableFrom(field.getType())) {
            throw new NoSuchFieldException("compact input filter listener changed");
        }
        field.setAccessible(true);
        Object listener = field.get(null);
        if (listener == null || !listenerType.isInstance(listener)) {
            throw new IllegalStateException("compact input filter listener unavailable");
        }
        return listener.getClass();
    }

    static Object oplusInputService(ClassLoader loader, Layout layout) throws ReflectiveOperationException {
        Object inputManager;
        if (layout.compact()) {
            inputManager = loader.loadClass("android.hardware.input.OplusInputManager")
                    .getConstructor().newInstance();
        } else {
            Class<?> shoulder = loader.loadClass("com.oplus.games.shoulderkey.ShoulderKeyLibUtil");
            Field singleton = shoulder.getDeclaredField("a");
            if (singleton.getType() != shoulder || !Modifier.isStatic(singleton.getModifiers())) {
                throw new NoSuchFieldException(shoulder.getName() + ".a type changed");
            }
            singleton.setAccessible(true);
            Method getter = shoulder.getDeclaredMethod("c");
            if (getter.getReturnType() != Object.class) {
                throw new NoSuchMethodException(shoulder.getName() + ".c");
            }
            getter.setAccessible(true);
            inputManager = getter.invoke(singleton.get(null));
        }
        Field serviceField = inputManager.getClass().getDeclaredField("mIOplusInputManager");
        serviceField.setAccessible(true);
        Object inputService = serviceField.get(inputManager);
        if (inputService == null) throw new IllegalStateException("OPlus input service unavailable");
        return inputService;
    }

    private void installFunctionKeys(Context context, ClassLoader loader, Layout layout) {
        try {
            if (layout == null) layout = layout(loader);
            if (layout.compact()) {
                installCompactFunctionKeys(context, loader, layout);
                return;
            }
            boolean named = layout == Layout.NAMED;
            Class<?> conversion = loader.loadClass(named ? BASE + "util.KeyCodeConversion" : "wf0.a");
            Class<?> touch = loader.loadClass(BASE + "TouchControlManagerNew");
            Class<?> listener = loader.loadClass("android.hardware.input.OplusInputManager$InputFilterListener");
            Method label = conversion.getDeclaredMethod("f", int.class);
            Method code = conversion.getDeclaredMethod("b", String.class);
            Method input = touch.getDeclaredMethod(named ? "E" : "G", listener, KeyEvent.class, int.class);
            Method forward = touch.getDeclaredMethod(named ? "n" : "p", listener, InputEvent.class, int.class);
            if (label.getReturnType() != String.class || code.getReturnType() != Integer.class
                    || input.getReturnType() != void.class || forward.getReturnType() != void.class) {
                throw new NoSuchMethodException("function key signatures changed");
            }
            for (Method method : new Method[] {label, code, input, forward}) method.setAccessible(true);

            ThreadLocal<KeyEvent> reserved = new ThreadLocal<>();
            hook(forward).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                KeyEvent event = reserved.get();
                return event != null && event == chain.getArg(1) ? null : chain.proceed();
            });
            // The native listener has already checked game/screen scope here.
            // Run mapping normally, suppressing only its fallback forwarding.
            hook(input).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                KeyEvent event = (KeyEvent) chain.getArg(1);
                if (!FunctionKeys.contains(event.getKeyCode())) return chain.proceed();
                KeyEvent previous = reserved.get();
                reserved.set(event);
                try {
                    return chain.proceed();
                } finally {
                    reserved.set(previous);
                }
            });
            hook(label).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                String value = FunctionKeys.label((Integer) chain.getArg(0));
                return value != null ? value : chain.proceed();
            });
            hook(code).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Integer value = FunctionKeys.code((String) chain.getArg(0));
                return value != null ? value : chain.proceed();
            });
            log(Log.INFO, "GameHubKeyboard", "F1-F12 mapping and game-only interception installed");
        } catch (Throwable error) {
            log(Log.ERROR, "GameHubKeyboard", "function key hooks not installed", error);
        }
    }

    private void installCompactFunctionKeys(Context context, ClassLoader loader, Layout layout)
            throws ReflectiveOperationException {
        Class<?> touch = touchControl(loader, layout);
        Class<?> listener = loader.loadClass("android.hardware.input.OplusInputManager$InputFilterListener");
        Class<?> inputListener = inputListener(loader, touch, layout);
        Method onInputEvent = inputListener.getDeclaredMethod("onInputEvent", InputEvent.class, int.class);
        Method forward = touch.getDeclaredMethod("c", listener, InputEvent.class, int.class);
        Field keyListeners = touch.getDeclaredField("d");
        Class<?> floatView = loader.loadClass(BASE + "KeyMouseFloatView");
        Class<?> keyListenerType = floatView.getDeclaredField("e").getType();
        Method dispatchKey = keyListenerType.getDeclaredMethod("onKeyEvent", int.class, String.class);
        Class<?> config = loader.loadClass(BASE + "edit.manager.a");
        Field editing = config.getDeclaredField("c");
        Method lookup = config.getDeclaredMethod("h", int.class);
        Class<?> combineType = lookup.getReturnType().getDeclaredMethod("getCombineContent").getReturnType();
        Method center = combineType.getDeclaredMethod("getCenter");
        Method keyContent = center.getReturnType().getDeclaredMethod("getContent");
        Method combineContains = config.getDeclaredMethod("a", int.class, combineType);
        Class<?> gameState = loader.loadClass(layout.gameState());
        Method getGameState = gameState.getDeclaredMethod("a");
        Field playing = gameState.getDeclaredField("i");
        PowerManager power = context.getSystemService(PowerManager.class);
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        if (power == null || keyguard == null) {
            throw new IllegalStateException("screen services unavailable");
        }
        if (onInputEvent.getReturnType() != void.class
                || forward.getReturnType() != void.class || !Modifier.isStatic(forward.getModifiers())
                || !Modifier.isStatic(keyListeners.getModifiers())
                || !Iterable.class.isAssignableFrom(keyListeners.getType())
                || dispatchKey.getReturnType() != void.class
                || !Modifier.isStatic(editing.getModifiers()) || editing.getType() != boolean.class
                || keyContent.getReturnType() != String.class
                || combineContains.getReturnType() != boolean.class
                || !Modifier.isStatic(combineContains.getModifiers())
                || getGameState.getReturnType() != gameState
                || !Modifier.isStatic(getGameState.getModifiers())
                || Modifier.isStatic(playing.getModifiers()) || playing.getType() != boolean.class) {
            throw new NoSuchMethodException("compact function key signatures changed");
        }
        for (Method method : new Method[] {onInputEvent, forward, dispatchKey, center, keyContent,
                combineContains, getGameState}) {
            method.setAccessible(true);
        }
        for (Field field : new Field[] {keyListeners, editing, playing}) field.setAccessible(true);

        ThreadLocal<KeyEvent> reserved = new ThreadLocal<>();
        hook(forward).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            KeyEvent event = reserved.get();
            return event != null && event == chain.getArg(1) ? null : chain.proceed();
        });
        // Run after shortcut interception, matching the 10.x onInputEvent -> E ordering.
        hook(onInputEvent).setPriority(XposedInterface.PRIORITY_DEFAULT + 10)
                .setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object raw = chain.getArg(0);
            if (!(raw instanceof KeyEvent)) return chain.proceed();
            KeyEvent event = (KeyEvent) raw;
            if (!FunctionKeys.contains(event.getKeyCode())) return chain.proceed();
            if (!playing.getBoolean(getGameState.invoke(null))
                    || !power.isInteractive() || keyguard.isKeyguardLocked()) {
                return chain.proceed();
            }
            if (editing.getBoolean(null)) {
                // 11.x inlined KeyCodeConversion into the editor callback lambda; dispatch F1-F12 directly.
                if (event.getAction() == KeyEvent.ACTION_UP) {
                    int keyCode = event.getKeyCode();
                    String label = FunctionKeys.label(keyCode);
                    main.post(() -> {
                        try {
                            synchronized (INPUT_LOCK) {
                                if (!initialized) return;
                            }
                            for (Object item : (Iterable<?>) keyListeners.get(null)) {
                                if (keyListenerType.isInstance(item)) {
                                    dispatchKey.invoke(item, keyCode, label);
                                }
                            }
                        } catch (Throwable error) {
                            log(Log.ERROR, "GameHubKeyboard", "cannot dispatch F-key in editor", error);
                        }
                    });
                }
                return null;
            }
            KeyEvent previous = reserved.get();
            reserved.set(event);
            try {
                return chain.proceed();
            } finally {
                reserved.set(previous);
            }
        });
        hook(combineContains).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object original = chain.proceed();
            if (Boolean.TRUE.equals(original)) return original;
            int keyCode = (Integer) chain.getArg(0);
            Object combine = chain.getArg(1);
            if (combine != null && FunctionKeys.contains(keyCode)) {
                Object key = center.invoke(combine);
                if (key != null && FunctionKeys.label(keyCode).equals(keyContent.invoke(key))) {
                    return Boolean.TRUE;
                }
            }
            return original;
        });
        log(Log.INFO, "GameHubKeyboard", "F1-F12 mapping and game-only interception installed");
    }

    private static boolean isAttachedKeyboard(InputDevice device) {
        // Public equivalent of isFullKeyboard(), excluding Android's SDK
        // injection keyboard (device id -1), but allowing real UHID devices.
        return !device.isVirtual()
                && device.supportsSource(InputDevice.SOURCE_KEYBOARD)
                && device.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC;
    }
}
