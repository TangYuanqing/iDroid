// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.content.pm.ActivityInfo;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Synchronizes Android's MainActivity rotation lock state with iOS's SpringBoard
 * orientation lock without requesting WRITE_SETTINGS.
 */
final class OrientationLockSync {
    interface Listener {
        void onRequestedOrientation(int requestedOrientation);
    }

    private static final String FILE_NAME = "orientation-lock";
    private static final Object STATE_LOCK = new Object();

    private static BootStats syncedBoot;
    private static Device syncedDevice;
    private static OrientationLockSyncState sharedState;
    private static long pushSeq;

    static void forget(Context c) {
        new File(Kernel.home(c), FILE_NAME).delete();
    }

    private final Context app;
    private final Device device;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ContentObserver settingsObserver;
    private FileObserver fileObserver;
    private Runnable pendingPushTask;
    private boolean started;

    OrientationLockSync(Context context, Device device, Listener listener) {
        this.app = context.getApplicationContext();
        this.device = device;
        this.listener = listener;
    }

    int initialRequestedOrientation() {
        boolean androidLocked = readAndroidLocked();
        synchronized (STATE_LOCK) {
            if (sharedState != null && syncedDevice == device) {
                return toRequestedOrientation(sharedState.activityMode());
            }
        }
        OrientationLockSyncState preview = new OrientationLockSyncState(device == Device.PAD, androidLocked);
        return toRequestedOrientation(preview.activityMode());
    }

    int currentRequestedOrientation() {
        synchronized (STATE_LOCK) {
            if (sharedState != null && syncedDevice == device) {
                return toRequestedOrientation(sharedState.activityMode());
            }
        }
        return initialRequestedOrientation();
    }

    @SuppressWarnings("deprecation")  // FileObserver(File, int) requires API 29
    void start() {
        Uri uri = Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION);
        File dir = device.home(app);
        dir.mkdirs();

        ContentObserver so = new ContentObserver(mainHandler) {
            @Override
            public void onChange(boolean selfChange) {
                onAndroidSettingChanged();
            }
        };
        FileObserver fo = new FileObserver(dir.getPath(), FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO) {
            @Override
            public void onEvent(int event, String path) {
                if (FILE_NAME.equals(path)) onGuestFileChanged();
            }
        };

        synchronized (STATE_LOCK) {
            if (started) return;
            started = true;
            settingsObserver = so;
            fileObserver = fo;
        }
        if (uri != null) {
            app.getContentResolver().registerContentObserver(uri, false, so);
        }
        fo.startWatching();
    }

    void stop() {
        ContentObserver so;
        FileObserver fo;
        synchronized (STATE_LOCK) {
            started = false;
            so = settingsObserver;
            settingsObserver = null;
            fo = fileObserver;
            fileObserver = null;
            if (pendingPushTask != null && sharedState != null) {
                sharedState.onPushFailed();
            }
            cancelPendingPushLocked();
        }
        if (so != null) app.getContentResolver().unregisterContentObserver(so);
        if (fo != null) fo.stopWatching();
    }

    void onBootObserved(BootStats boot, boolean fresh) {
        boolean androidLocked = readAndroidLocked();
        int guestReport = fresh ? -1 : readGuestFile();
        long now = SystemClock.uptimeMillis();
        OrientationLockSyncState state;
        OrientationLockSyncState.Decision decision;
        long seq;
        synchronized (STATE_LOCK) {
            if (fresh || sharedState == null || syncedBoot != boot || syncedDevice != device) {
                cancelPendingPushLocked();
                sharedState = new OrientationLockSyncState(device == Device.PAD, androidLocked);
                syncedBoot = boot;
                syncedDevice = device;
                decision = sharedState.onFreshBoot(androidLocked);
            } else {
                decision = sharedState.onResumeRunning(androidLocked, guestReport, now);
            }
            state = sharedState;
            seq = decision.shouldPush ? ++pushSeq : pushSeq;
        }
        applyDecision(state, decision, seq);
    }

    void onHomeReady(boolean isLandscape) {
        long now = SystemClock.uptimeMillis();
        OrientationLockSyncState state;
        OrientationLockSyncState.Decision decision;
        long seq;
        synchronized (STATE_LOCK) {
            if (sharedState == null || syncedDevice != device) {
                sharedState = new OrientationLockSyncState(device == Device.PAD, readAndroidLocked());
                syncedDevice = device;
            }
            cancelPendingPushLocked();
            state = sharedState;
            decision = state.onHomeReady(isLandscape, now);
            seq = decision.shouldPush ? ++pushSeq : pushSeq;
        }
        applyDecision(state, decision, seq);
    }

    private void onAndroidSettingChanged() {
        boolean androidLocked = readAndroidLocked();
        long now = SystemClock.uptimeMillis();
        OrientationLockSyncState state;
        OrientationLockSyncState.Decision decision;
        long seq;
        synchronized (STATE_LOCK) {
            if (!started || sharedState == null || syncedDevice != device) return;
            cancelPendingPushLocked();
            state = sharedState;
            decision = state.onAndroidChanged(androidLocked, now);
            seq = decision.shouldPush ? ++pushSeq : pushSeq;
        }
        applyDecision(state, decision, seq);
    }

    private void onGuestFileChanged() {
        int guestReport = readGuestFile();
        if (guestReport == -1) return;
        long now = SystemClock.uptimeMillis();
        OrientationLockSyncState state;
        OrientationLockSyncState.Decision decision;
        long seq;
        synchronized (STATE_LOCK) {
            if (!started || sharedState == null || syncedDevice != device) return;
            state = sharedState;
            boolean hadPending = state.hasPendingPush();
            decision = state.onGuestReport(guestReport == 1, now);
            if (hadPending && !state.hasPendingPush()) {
                cancelPendingPushLocked();
            }
            seq = pushSeq;
        }
        applyDecision(state, decision, seq);
    }

    private void applyDecision(OrientationLockSyncState state,
                               OrientationLockSyncState.Decision decision,
                               long seq) {
        listener.onRequestedOrientation(toRequestedOrientation(decision.activityMode));
        if (!decision.shouldPush) return;
        if (decision.pushDelayMs > 0L) {
            synchronized (STATE_LOCK) {
                if (!started || seq != pushSeq || sharedState != state) return;
                pendingPushTask = () -> sendPush(seq, state, decision.pushLocked);
                mainHandler.postDelayed(pendingPushTask, decision.pushDelayMs);
            }
        } else {
            sendPush(seq, state, decision.pushLocked);
        }
    }

    private void sendPush(long seq, OrientationLockSyncState state, boolean locked) {
        synchronized (STATE_LOCK) {
            pendingPushTask = null;
            if (!started || seq != pushSeq || sharedState != state || !state.hasPendingPush()) {
                return;
            }
        }
        boolean ok = Installer.setOrientationLocked(app, device, locked);
        if (!ok) {
            synchronized (STATE_LOCK) {
                if (seq == pushSeq && sharedState == state) {
                    state.onPushFailed();
                }
            }
        }
    }

    private void cancelPendingPushLocked() {
        ++pushSeq;
        if (pendingPushTask != null) {
            mainHandler.removeCallbacks(pendingPushTask);
            pendingPushTask = null;
        }
    }

    private boolean readAndroidLocked() {
        return Settings.System.getInt(app.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, 0) == 0;
    }

    private int readGuestFile() {
        File f = new File(device.home(app), FILE_NAME);
        if (!f.isFile()) return -1;
        byte[] buf = new byte[32];
        int total = 0;
        try (FileInputStream in = new FileInputStream(f)) {
            while (total < buf.length) {
                int n = in.read(buf, total, buf.length - total);
                if (n < 0) break;
                total += n;
            }
        } catch (IOException ignored) {
            return -1;
        }
        return OrientationLockSyncState.parseReport(new String(buf, 0, total, StandardCharsets.UTF_8));
    }

    private static int toRequestedOrientation(int mode) {
        switch (mode) {
            case OrientationLockSyncState.MODE_UNLOCKED_OVERRIDE:
                return ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR;
            case OrientationLockSyncState.MODE_LOCKED_PORTRAIT:
                return ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
            case OrientationLockSyncState.MODE_LOCKED_CURRENT:
                return ActivityInfo.SCREEN_ORIENTATION_LOCKED;
            default:
                return ActivityInfo.SCREEN_ORIENTATION_FULL_USER;
        }
    }
}
