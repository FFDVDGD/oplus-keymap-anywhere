package io.github.ffdvdgd.opluskeymap;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.PointF;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

import io.github.libxposed.api.XposedInterface;

final class MouseIdleHook {
    private static final String TAG = "GameHubMouse";
    private static final String BASE = "com.oplus.games.feature.keymousemapping.";
    private static MouseIdleHook instance;

    private final XposedInterface xposed;
    private final SharedPreferences preferences;
    private final Object lock = KeyboardHook.INPUT_LOCK;
    private final WeakHashMap<Object, TimerState> timers = new WeakHashMap<>();
    private final ShortcutKeys shortcuts = new ShortcutKeys();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SharedPreferences.OnSharedPreferenceChangeListener listener;
    private final boolean compact;
    private final Field touchInstance;
    private final Field contacts;
    private final Field configInstance;
    private final Field banInstance;
    private final Method contactCode;
    private final Method contactTool;
    private final Field contactCodeField;
    private final Field contactToolField;
    private final Method mapping;
    private final Method mappingPackage;
    private final Method editing;
    private final Field editingField;
    private final Method mouseAllowed;
    private final Field mouseAllowedField;
    private final Method endMouse;
    private Set<String> games = Collections.emptySet();
    private int releaseKey = KeyEvent.KEYCODE_UNKNOWN;
    private int resetKey = KeyEvent.KEYCODE_UNKNOWN;
    private TimerState held;
    private boolean installed;
    private boolean filterActive;
    private boolean mouseEnabled;
    private Runnable forceReset;
    private Context receiverContext;
    private BroadcastReceiver receiver;
    private boolean disposed;
    private int pendingResets;

    static void install(XposedInterface xposed, ClassLoader loader, Context context, boolean[] state) {
        try {
            if ((xposed.getFrameworkProperties() & XposedInterface.PROP_CAP_REMOTE) == 0) {
                xposed.log(Log.WARN, TAG, "remote preferences unavailable; mouse behavior unchanged");
                return;
            }
            new MouseIdleHook(xposed, loader, context, state);
        } catch (Throwable error) {
            uninstall();
            xposed.log(Log.ERROR, TAG, "500 ms feature unavailable; keyboard hooks unchanged", error);
        }
    }

    private MouseIdleHook(XposedInterface xposed, ClassLoader loader, Context context, boolean[] savedState)
            throws Throwable {
        this.xposed = xposed;
        instance = this;
        preferences = xposed.getRemotePreferences(SettingsApp.GROUP);
        KeyboardHook.Layout layout = KeyboardHook.layout(loader);
        compact = layout.compact();
        boolean namedKeyboard = layout == KeyboardHook.Layout.NAMED;
        Class<?> devices = KeyboardHook.keyboardManager(loader, layout);
        Class<?> touch = KeyboardHook.touchControl(loader, layout);
        Class<?> point = loader.loadClass(BASE + "PointF");
        Class<?> contact = compact ? loader.loadClass(layout.contact())
                : loader.loadClass(BASE + "TouchControlManagerNew$" + (namedKeyboard ? "b" : "c"));
        Class<?> config = loader.loadClass(BASE + (compact ? "edit.manager.a" : "edit.manager.KeyMouseConfigManager"));
        Class<?> ban = compact ? loader.loadClass(layout.switches()) : loader.loadClass(BASE + (namedKeyboard ? "a" : "b"));
        Class<?> feature = loader.loadClass(BASE + "KeyMouseMappingFeature");
        Class<?> timer = loader.loadClass(BASE + "TouchControlManagerNew$mouseMove$1");
        touchInstance = singleton(touch);
        contacts = touch.getDeclaredField("c");
        if (!List.class.isAssignableFrom(contacts.getType()) || !Modifier.isStatic(contacts.getModifiers())) {
            throw new NoSuchFieldException("touch contacts type changed");
        }
        contacts.setAccessible(true);
        if (compact) {
            contactCode = null;
            contactTool = null;
            contactCodeField = instanceField(contact, "b", int.class);
            contactToolField = instanceField(contact, "d", int.class);
            instanceField(contact, "a", int.class);
            instanceField(contact, "c", point);
            configInstance = null;
            banInstance = null;
            mapping = config.getDeclaredMethod("h", int.class);
            if (!Modifier.isStatic(mapping.getModifiers())) {
                throw new NoSuchMethodException(config.getName() + ".h");
            }
            mapping.setAccessible(true);
            mappingPackage = method(mapping.getReturnType(), "getPkg", String.class);
            editing = null;
            editingField = staticField(config, "c", boolean.class);
            mouseAllowed = null;
            staticVolatileField(ban, layout.keyboardFlag(), boolean.class);
            mouseAllowedField = staticVolatileField(ban, layout == KeyboardHook.Layout.COMPACT_112 ? "r" : "j", boolean.class);
            endMouse = staticMethod(touch, "l", void.class);
        } else {
            contactCode = method(contact, "c", int.class);
            contactTool = method(contact, "d", int.class);
            contactCodeField = null;
            contactToolField = null;
            configInstance = singleton(config);
            banInstance = singleton(ban);
            mapping = config.getDeclaredMethod("u", int.class);
            mappingPackage = method(mapping.getReturnType(), "getPkg", String.class);
            editing = method(config, "K", boolean.class);
            editingField = null;
            mouseAllowed = method(ban, namedKeyboard ? "b" : "c", boolean.class);
            mouseAllowedField = null;
            endMouse = method(touch, namedKeyboard ? "J" : "L", void.class, int.class);
        }
        Method resume = method(timer, "invokeSuspend", Object.class, Object.class);
        Field label = timer.getDeclaredField("label");
        if (label.getType() != int.class) throw new NoSuchFieldException("timer label is not int");
        label.setAccessible(true);
        Method setFilter = method(feature, "setInputFilter", void.class);
        Method unsetFilter = method(feature, "unSetInputFilter", void.class);
        Method disposition = method(feature, "setMouseDisposition", void.class, boolean.class);
        Method stop = method(feature, "gameStop", void.class, String.class, boolean.class);
        Method switchMapping = method(feature, "keyMouseMappingSwitchOpen", void.class,
                boolean.class, boolean.class, boolean.class);
        Method edit = compact
                ? method(loader.loadClass(BASE + "KeyMouseFloatView"), "c", void.class)
                : method(config, "O", void.class, boolean.class);
        Method enabled = method(feature, "getKeyMouseMappingSwitch", boolean.class);
        Method inGame = method(feature.getSuperclass(), "getMInGameMode", boolean.class);
        Field deviceInstance = compact ? null : singleton(devices);
        Method attached = compact
                ? staticMethod(devices, "a", boolean.class)
                : method(devices, "g", boolean.class);

        // Capture the target-loader Unit and exact gesture when the timer starts.
        // Skip only its successful delayed completion; cancellation still runs normally.
        intercept(resume, chain -> {
            synchronized (lock) {
                Object task = chain.getThisObject();
                int phase = label.getInt(task);
                String current = currentGame();
                if (phase == 0) timers.put(task, new TimerState(current, currentContact(), chain.getArg(0)));
                TimerState state = timers.get(task);
                try {
                    if (installed && phase == 1 && state != null && state.unit == chain.getArg(0)
                            && state.contact != null && state.contact == currentContact()
                            && state.pkg != null && state.pkg.equals(current) && games.contains(state.pkg)
                            && filterActive && mouseEnabled && !isEditing() && isMouseAllowed()) {
                        // Skip both UP and the flag that would force a new DOWN next time.
                        held = state;
                        return state.unit;
                    }
                    return chain.proceed();
                } finally {
                    if (phase != 0) timers.remove(task);
                }
            }
        });
        intercept(setFilter, chain -> {
            synchronized (lock) {
                Object result = chain.proceed();
                boolean keyboardAttached = compact
                        ? (Boolean) attached.invoke(null)
                        : (Boolean) attached.invoke(deviceInstance.get(null));
                filterActive = (Boolean) enabled.invoke(chain.getThisObject())
                        && (Boolean) inGame.invoke(chain.getThisObject())
                        && keyboardAttached;
                return result;
            }
        });
        intercept(unsetFilter, chain -> {
            synchronized (lock) {
                filterActive = false;
                shortcuts.clear();
                releaseHeldMouse();
                return chain.proceed();
            }
        });
        intercept(disposition, chain -> {
            synchronized (lock) {
                mouseEnabled = (Boolean) chain.getArg(0);
                if (!mouseEnabled) releaseHeldMouse();
                return chain.proceed();
            }
        });
        intercept(stop, chain -> {
            synchronized (lock) {
                filterActive = false;
                shortcuts.clear();
                releaseHeldMouse();
                return chain.proceed();
            }
        });
        intercept(switchMapping, chain -> {
            synchronized (lock) {
                if (!(Boolean) chain.getArg(0)) {
                    filterActive = false;
                    shortcuts.clear();
                    releaseHeldMouse();
                }
                return chain.proceed();
            }
        });
        intercept(edit, chain -> {
            synchronized (lock) {
                if (compact || (Boolean) chain.getArg(0)) releaseHeldMouse();
                return chain.proceed();
            }
        });
        listener = (prefs, key) -> {
            if (SettingsApp.GAMES.equals(key) || SettingsApp.RELEASE_KEY.equals(key)
                    || SettingsApp.RESET_KEY.equals(key) || key == null) {
                synchronized (lock) {
                    if (disposed) return;
                    main.post(() -> {
                        synchronized (lock) {
                            if (disposed) return;
                            readSettings();
                            if (held != null && !games.contains(held.pkg)) {
                                try {
                                    releaseHeldMouse();
                                } catch (Throwable error) {
                                    xposed.log(Log.ERROR, TAG, "cannot release mouse after list change", error);
                                }
                            }
                        }
                    });
                }
            }
        };
        preferences.registerOnSharedPreferenceChangeListener(listener);
        synchronized (lock) {
            readSettings();
            if (savedState != null) {
                filterActive = savedState[0];
                mouseEnabled = savedState[1];
            }
            installed = true;
        }
        xposed.log(Log.INFO, TAG, "500 ms hooks installed; initial 20+80 ms task unchanged");
        try {
            Method savedSpeed = method(feature, "setSystemPointerSpeed", void.class, int.class);
            intercept(disposition, chain -> {
                synchronized (lock) {
                    // The OEM getter returns the temporary speed too. Re-entering mapping
                    // can therefore save -6 as the restore value. Use the user's setting
                    // without changing either the setting or the native in-game speed.
                    int speed = Settings.System.getInt(context.getContentResolver(), "pointer_speed", 0);
                    savedSpeed.invoke(chain.getThisObject(), speed);
                    return chain.proceed();
                }
            });
            xposed.log(Log.INFO, TAG, "mouse speed restore uses system setting");
        } catch (Throwable error) {
            xposed.log(Log.ERROR, TAG, "mouse speed restore unavailable; existing hooks unchanged", error);
        }
        try {
            installTouchReset(context, loader, touch, contact, point, layout);
        } catch (Throwable error) {
            xposed.log(Log.ERROR, TAG, "touch reset unavailable; existing hooks unchanged", error);
        }
        // Intercept before the native handler can forward BACK/FORWARD to the game.
        // Match its game/screen guards; never reserve keys in unrelated applications.
        try {
            Class<?> gameState = loader.loadClass(compact ? layout.gameState() : (namedKeyboard ? "xc0.a" : "wg0.a"));
            Method getGameState = compact
                    ? staticMethod(gameState, "a", gameState)
                    : method(gameState, namedKeyboard ? "m" : "j", gameState);
            Method playingMethod = compact ? null : method(gameState, namedKeyboard ? "s" : "n", boolean.class);
            Field playingField = compact ? instanceVolatileField(gameState, "i", boolean.class) : null;
            PowerManager power = context.getSystemService(PowerManager.class);
            KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
            if (power == null || keyguard == null) throw new IllegalStateException("screen services unavailable");
            BooleanSupplier active = () -> {
                try {
                    Object state = getGameState.invoke(null);
                    boolean playing = compact ? playingField.getBoolean(state)
                            : (Boolean) playingMethod.invoke(state);
                    return filterActive && playing
                            && power.isInteractive() && !keyguard.isKeyguardLocked();
                } catch (ReflectiveOperationException error) {
                    xposed.log(Log.ERROR, TAG, "cannot determine shortcut game scope", error);
                    return false;
                }
            };
            Class<?> inputListener = KeyboardHook.inputListener(loader, touch, layout);
            Method input = method(inputListener, "onInputEvent", void.class, InputEvent.class, int.class);
            intercept(input, XposedInterface.PRIORITY_DEFAULT + 20, chain -> {
                synchronized (lock) {
                    InputEvent event = (InputEvent) chain.getArg(0);
                    // The native mouse handler skips the editor and games without mouse-look.
                    // Capture only vertical wheel events claimed by a slider, before that split.
                    if (event instanceof MotionEvent mouse && mouse.getActionMasked() == MotionEvent.ACTION_SCROLL
                            && (mouse.isFromSource(InputDevice.SOURCE_MOUSE)
                            || mouse.getToolType(mouse.getActionIndex()) == MotionEvent.TOOL_TYPE_MOUSE)) {
                        float delta = mouse.getAxisValue(MotionEvent.AXIS_VSCROLL);
                        if (delta != 0 && Float.isFinite(delta) && active.getAsBoolean() && isMouseAllowed()
                                && WheelHook.scroll(delta, isEditing())) return null;
                        return chain.proceed();
                    }
                    ShortcutKeys.Action action = shortcuts.handle(event, releaseKey, resetKey, active);
                    if (action == ShortcutKeys.Action.PASS) return chain.proceed();
                    try {
                        if (action == ShortcutKeys.Action.RESET) {
                            if (forceReset == null) throw new IllegalStateException("touch reset unavailable");
                            forceReset.run();
                        } else if (action == ShortcutKeys.Action.RELEASE && mouseEnabled
                                && games.contains(currentGame())
                                && !isEditing() && isMouseAllowed()
                                && currentContact() != null) {
                            invokeEndMouse();
                            held = null;
                            xposed.log(Log.INFO, TAG, "manual mouse release");
                        }
                    } catch (Throwable error) {
                        // A failed operation must not leak its bound navigation key.
                        xposed.log(Log.ERROR, TAG, "shortcut operation failed", error);
                    }
                    return null;
                }
            });
            xposed.log(Log.INFO, TAG, "exclusive release/reset shortcuts installed; active games only");
        } catch (Throwable error) {
            xposed.log(Log.ERROR, TAG, "shortcuts unavailable; 500 ms hooks unchanged", error);
        }
    }

    private void installTouchReset(Context context, ClassLoader loader, Class<?> touch, Class<?> contact,
            Class<?> point, KeyboardHook.Layout layout)
            throws ReflectiveOperationException {
        boolean namedKeyboard = layout == KeyboardHook.Layout.NAMED;
        Class<?> jobType = loader.loadClass("kotlinx.coroutines.Job");
        Method cancel = method(jobType, "cancel", void.class, CancellationException.class);
        Method completed = method(jobType, "isCompleted", boolean.class);
        Method stopTasks = compact
                ? staticMethod(touch, "e", void.class)
                : method(touch, namedKeyboard ? "q" : "s", void.class);
        Method resetMouse = compact ? null : method(touch, namedKeyboard ? "p" : "r", void.class);
        Field mouseStartMove = compact ? staticVolatileField(touch, "k", boolean.class) : null;
        Field mouseMoveDowning = compact ? staticVolatileField(touch, "l", boolean.class) : null;
        Method contactIdMethod = compact ? null : method(contact, "a", int.class);
        Method positionMethod = compact ? null : method(contact, "b", point);
        Field contactIdField = compact ? instanceField(contact, "a", int.class) : null;
        Field positionField = compact ? instanceField(contact, "c", point) : null;
        Class<?> inputServiceType = loader.loadClass("android.hardware.input.IOplusInputManager");
        Object inputService = KeyboardHook.oplusInputService(loader, layout);
        Method inject = method(inputServiceType, "injectShoulderTouchEvent", void.class,
                MotionEvent.class, int.class);
        String[] jobNames = compact ? new String[] {"m", "n", "o"} : new String[] {"n", "o", "p", "q"};
        String[] pointNames = compact ? new String[] {"e", "f", "i"} : new String[] {"e", "f"};
        Field[] jobFields = new Field[jobNames.length];
        for (int i = 0; i < jobNames.length; i++) jobFields[i] = staticField(touch, jobNames[i], jobType);
        Field[] pointFields = new Field[pointNames.length];
        for (int i = 0; i < pointNames.length; i++) pointFields[i] = staticField(touch, pointNames[i], point);
        class ResetReceiver extends BroadcastReceiver {
            @Override
            public void onReceive(Context context, Intent intent) {
                synchronized (lock) {
                    if (disposed) return;
                }
                if (!isOrderedBroadcast()) return;
                if (SettingsApp.RELEASE_MOUSE.equals(intent.getAction())) {
                    int result = Activity.RESULT_OK;
                    try {
                        synchronized (lock) {
                            if (disposed) {
                                setResultCode(Activity.RESULT_CANCELED);
                                return;
                            }
                            Object mouse = currentContact();
                            // The module UI may be outside game mode, where the OEM
                            // wrapper drops UP. Release this known mouse contact directly.
                            if (mouse != null) {
                                PointF location = compact
                                        ? (PointF) positionField.get(mouse)
                                        : (PointF) positionMethod.invoke(mouse);
                                int id = compact
                                        ? contactIdField.getInt(mouse)
                                        : (Integer) contactIdMethod.invoke(mouse);
                                long now = SystemClock.uptimeMillis();
                                MotionEvent up = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP,
                                        location.x, location.y, 0);
                                up.setSource(0x1002);
                                try {
                                    inject.invoke(inputService, up, id + 11);
                                } finally {
                                    up.recycle();
                                }
                            }
                            invokeEndMouse();
                            held = null;
                            xposed.log(Log.INFO, TAG, "manual mouse release from module UI");
                        }
                    } catch (Throwable error) {
                        xposed.log(Log.ERROR, TAG, "manual mouse release from module UI failed", error);
                        result = Activity.RESULT_FIRST_USER;
                    }
                    setResultCode(result);
                    return;
                }
                if (!SettingsApp.RESET_TOUCHES.equals(intent.getAction())) return;
                PendingResult pending = goAsync();
                reset(code -> {
                    pending.setResultCode(code);
                    pending.finish();
                });
            }

            void reset(IntConsumer completion) {
                synchronized (lock) {
                    if (disposed) {
                        completion.accept(Activity.RESULT_CANCELED);
                        return;
                    }
                    pendingResets++;
                }
                reset(completion, new ArrayList<>(), SystemClock.uptimeMillis() + 2000);
            }

            private void reset(IntConsumer completion, List<Object> jobs, long deadline) {
                int result = Activity.RESULT_OK;
                try {
                    synchronized (lock) {
                        WheelHook.beginReset();
                        for (Field field : jobFields) {
                            Object job = field.get(null);
                            if (job != null && !jobs.contains(job)) {
                                jobs.add(job);
                                cancel.invoke(job, (Object) null);
                            }
                        }
                        for (Object job : jobs) {
                            if (!(Boolean) completed.invoke(job)) {
                                if (SystemClock.uptimeMillis() >= deadline) {
                                    throw new IllegalStateException("touch tasks did not finish cancellation");
                                }
                                // Cancellation is asynchronous on the OEM IO/SINGLE dispatchers.
                                // Wait without blocking the main thread before resetting flags.
                                main.postDelayed(() -> reset(completion, jobs, deadline), 10);
                                return;
                            }
                        }
                        Object manager = compact ? null : touchInstance.get(null);
                        stopTasks.invoke(manager);
                        held = null;
                        timers.clear();
                        List<?> active = (List<?>) contacts.get(null);
                        int released = active.size();
                        // Native merge state can outlive the game's contact list/process.
                        // Use the OEM service directly: the game wrapper drops UP outside
                        // game mode. Only release the mapping namespace (LX keys start at 30).
                        long now = SystemClock.uptimeMillis();
                        MotionEvent up = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, 0, 0, 0);
                        up.setSource(0x1002);
                        try {
                            for (Object item : active) {
                                PointF location = compact
                                        ? (PointF) positionField.get(item)
                                        : (PointF) positionMethod.invoke(item);
                                int id = compact
                                        ? contactIdField.getInt(item)
                                        : (Integer) contactIdMethod.invoke(item);
                                up.setLocation(location.x, location.y);
                                inject.invoke(inputService, up, id + 11);
                            }
                            up.setLocation(0, 0);
                            for (int id = 11; id < 30; id++) inject.invoke(inputService, up, id);
                        } finally {
                            up.recycle();
                        }
                        active.clear();
                        if (compact) {
                            mouseStartMove.setBoolean(null, true);
                            mouseMoveDowning.setBoolean(null, false);
                        } else {
                            resetMouse.invoke(manager);
                        }
                        for (Field field : jobFields) field.set(null, null);
                        for (Field field : pointFields) field.set(null, null);
                        WheelHook.finishReset();
                        xposed.log(Log.INFO, TAG, "force touch reset completed; released " + released
                                + " mapping contacts; native mapping UP sweep sent");
                    }
                } catch (Throwable error) {
                    xposed.log(Log.ERROR, TAG, "force touch reset failed", error);
                    result = Activity.RESULT_FIRST_USER;
                }
                synchronized (lock) {
                    pendingResets--;
                }
                completion.accept(result);
            }
        }
        ResetReceiver receiver = new ResetReceiver();
        IntentFilter actions = new IntentFilter(SettingsApp.RESET_TOUCHES);
        actions.addAction(SettingsApp.RELEASE_MOUSE);
        Runnable register = () -> {
            synchronized (lock) {
                if (disposed) return;
                try {
                    Context appContext = context.getApplicationContext();
                    Context target = appContext != null ? appContext : context;
                    target.registerReceiver(receiver, actions,
                            SettingsApp.RESET_PERMISSION, main,
                            Build.VERSION.SDK_INT >= 33 ? Context.RECEIVER_EXPORTED : 0);
                    this.receiverContext = target;
                    this.receiver = receiver;
                    xposed.log(Log.INFO, TAG, "signature-protected touch reset receiver installed");
                } catch (Throwable error) {
                    xposed.log(Log.ERROR, TAG, "touch reset receiver unavailable; existing hooks unchanged", error);
                }
            }
        };
        if (context.getApplicationContext() != null) {
            register.run();
        } else {
            // Application.attach runs before LoadedApk calls setOuterContext(app).
            // Registering before that keys the receiver under ContextImpl and makes
            // later unregisterReceiver fail during hot reload.
            main.post(register);
        }
        forceReset = () -> receiver.reset(code -> {});
    }

    static boolean canReload() throws ReflectiveOperationException {
        return instance == null || instance.pendingResets == 0 && instance.shortcuts.isIdle()
                && instance.timers.isEmpty() && ((List<?>) instance.contacts.get(null)).isEmpty();
    }

    static boolean[] reloadState() {
        return instance == null ? null : new boolean[] {instance.filterActive, instance.mouseEnabled};
    }

    static void uninstall() {
        if (instance == null) return;
        synchronized (instance.lock) {
            MouseIdleHook old = instance;
            old.disposed = true;
            old.installed = false;
            if (old.receiver != null) {
                old.receiverContext.unregisterReceiver(old.receiver);
                old.receiver = null;
                old.receiverContext = null;
            }
            if (old.preferences != null && old.listener != null) {
                old.preferences.unregisterOnSharedPreferenceChangeListener(old.listener);
            }
            old.main.removeCallbacksAndMessages(null);
            old.forceReset = null;
            old.held = null;
            old.timers.clear();
            old.shortcuts.clear();
            instance = null;
        }
    }

    private void readSettings() {
        games = new HashSet<>(preferences.getStringSet(SettingsApp.GAMES, Collections.emptySet()));
        releaseKey = preferences.getInt(SettingsApp.RELEASE_KEY, KeyEvent.KEYCODE_UNKNOWN);
        resetKey = preferences.getInt(SettingsApp.RESET_KEY, KeyEvent.KEYCODE_UNKNOWN);
    }

    private String currentGame() throws ReflectiveOperationException {
        Object value = compact
                ? mapping.invoke(null, -1002)
                : mapping.invoke(configInstance.get(null), -1002);
        return value == null ? null : (String) mappingPackage.invoke(value);
    }

    private boolean isEditing() throws ReflectiveOperationException {
        return compact ? editingField.getBoolean(null) : (Boolean) editing.invoke(configInstance.get(null));
    }

    private boolean isMouseAllowed() throws ReflectiveOperationException {
        return compact ? mouseAllowedField.getBoolean(null) : (Boolean) mouseAllowed.invoke(banInstance.get(null));
    }

    private void invokeEndMouse() throws ReflectiveOperationException {
        if (compact) endMouse.invoke(null);
        else endMouse.invoke(touchInstance.get(null), 2);
    }

    private Object currentContact() throws ReflectiveOperationException {
        for (Object contact : (List<?>) contacts.get(null)) {
            int code = compact ? contactCodeField.getInt(contact) : (Integer) contactCode.invoke(contact);
            int tool = compact ? contactToolField.getInt(contact) : (Integer) contactTool.invoke(contact);
            if (code == 2 && tool == 3) {
                return contact;
            }
        }
        return null;
    }

    private void releaseHeldMouse() throws ReflectiveOperationException {
        if (held == null) return;
        // The OEM mouse reset cancels the pending 500 ms job, releases only pointer 2 /
        // tool type 3 at its last position, and makes the next movement create a DOWN.
        // Do not release a replacement gesture after a normal boundary reset.
        if (held.contact == currentContact()) {
            invokeEndMouse();
            xposed.log(Log.INFO, TAG, "released held mouse for " + held.pkg);
        }
        held = null;
    }

    private void intercept(Method method, XposedInterface.Hooker hooker) {
        intercept(method, XposedInterface.PRIORITY_DEFAULT, hooker);
    }

    private void intercept(Method method, int priority, XposedInterface.Hooker hooker) {
        xposed.hook(method).setPriority(priority)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
            synchronized (lock) {
                if (!disposed) return hooker.intercept(chain);
            }
            return chain.proceed();
        });
    }

    private static Field singleton(Class<?> type) throws ReflectiveOperationException {
        return staticField(type, "a", type);
    }

    private static Field staticField(Class<?> type, String name, Class<?> expected)
            throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        if (field.getType() != expected || !Modifier.isStatic(field.getModifiers())) {
            throw new NoSuchFieldException(type.getName() + "." + name + " type changed");
        }
        field.setAccessible(true);
        return field;
    }

    private static Field staticVolatileField(Class<?> type, String name, Class<?> expected)
            throws ReflectiveOperationException {
        Field field = staticField(type, name, expected);
        if (!Modifier.isVolatile(field.getModifiers())) {
            throw new NoSuchFieldException(type.getName() + "." + name + " is not volatile");
        }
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

    private static Field instanceVolatileField(Class<?> type, String name, Class<?> expected)
            throws ReflectiveOperationException {
        Field field = instanceField(type, name, expected);
        if (!Modifier.isVolatile(field.getModifiers())) {
            throw new NoSuchFieldException(type.getName() + "." + name + " is not volatile");
        }
        return field;
    }

    private static Method method(Class<?> type, String name, Class<?> result, Class<?>... args)
            throws ReflectiveOperationException {
        Method method = type.getDeclaredMethod(name, args);
        if (method.getReturnType() != result) throw new NoSuchMethodException(type.getName() + "." + name);
        method.setAccessible(true);
        return method;
    }

    private static Method staticMethod(Class<?> type, String name, Class<?> result, Class<?>... args)
            throws ReflectiveOperationException {
        Method method = method(type, name, result, args);
        if (!Modifier.isStatic(method.getModifiers())) throw new NoSuchMethodException(type.getName() + "." + name);
        return method;
    }

    private static final class TimerState {
        final String pkg;
        final Object contact;
        final Object unit;

        TimerState(String pkg, Object contact, Object unit) {
            this.pkg = pkg;
            this.contact = contact;
            this.unit = unit;
        }
    }
}
