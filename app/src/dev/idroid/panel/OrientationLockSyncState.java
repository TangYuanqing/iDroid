// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/**
 * Pure state machine for bidirectional orientation-lock synchronization between
 * Android's system auto-rotate setting and iOS's SpringBoard orientation lock.
 *
 * <p>Kept free of Android framework dependencies so host JVM tests can verify
 * every transition directly.
 */
final class OrientationLockSyncState {
    /** Android auto-rotate controls the activity (FULL_USER). */
    static final int MODE_FOLLOW_ANDROID = 0;
    /** Android auto-rotate is off, but iOS unlocked rotation (FULL_SENSOR). */
    static final int MODE_UNLOCKED_OVERRIDE = 1;
    /** Locked in portrait on iPhone (PORTRAIT). */
    static final int MODE_LOCKED_PORTRAIT = 2;
    /** Locked to the current orientation on iPad while Android auto-rotate is on (LOCKED). */
    static final int MODE_LOCKED_CURRENT = 3;

    static final long PUSH_ECHO_WINDOW_MS = 1500L;
    static final long IPAD_LANDSCAPE_BOOT_LOCK_DELAY_MS = 1000L;

    static final class Decision {
        final int activityMode;
        final boolean shouldPush;
        final boolean pushLocked;
        final long pushDelayMs;

        Decision(int activityMode, boolean shouldPush, boolean pushLocked, long pushDelayMs) {
            this.activityMode = activityMode;
            this.shouldPush = shouldPush;
            this.pushLocked = pushLocked;
            this.pushDelayMs = pushDelayMs;
        }
    }

    private final boolean isPad;
    private boolean androidLocked;
    private boolean effectiveLocked;
    private boolean guestReady;
    private boolean hasPendingPush;
    private boolean pendingPushLocked;
    private long pendingPushDeadlineMs;

    OrientationLockSyncState(boolean isPad, boolean initialAndroidLocked) {
        this.isPad = isPad;
        this.androidLocked = initialAndroidLocked;
        this.effectiveLocked = initialAndroidLocked;
        this.hasPendingPush = true;
        this.pendingPushLocked = initialAndroidLocked;
    }

    static int parseReport(String text) {
        if (text == null) return -1;
        String trimmed = text.trim();
        if ("1".equals(trimmed)) return 1;
        if ("0".equals(trimmed)) return 0;
        return -1;
    }

    int activityMode() {
        if (!effectiveLocked) {
            return androidLocked ? MODE_UNLOCKED_OVERRIDE : MODE_FOLLOW_ANDROID;
        }
        if (!isPad) {
            return MODE_LOCKED_PORTRAIT;
        }
        return androidLocked ? MODE_FOLLOW_ANDROID : MODE_LOCKED_CURRENT;
    }

    boolean hasPendingPush() {
        return hasPendingPush;
    }

    Decision onFreshBoot(boolean currentAndroidLocked) {
        guestReady = false;
        androidLocked = currentAndroidLocked;
        effectiveLocked = currentAndroidLocked;
        hasPendingPush = true;
        pendingPushLocked = currentAndroidLocked;
        pendingPushDeadlineMs = 0L;
        return noPush();
    }

    Decision onResumeRunning(boolean currentAndroidLocked, int currentGuestReport, long nowMs) {
        if (currentAndroidLocked != androidLocked) {
            return onAndroidChanged(currentAndroidLocked, nowMs);
        }
        if (hasPendingPush && guestReady) {
            if (currentGuestReport != -1 && currentGuestReport == (pendingPushLocked ? 1 : 0)) {
                hasPendingPush = false;
                pendingPushDeadlineMs = 0L;
                effectiveLocked = pendingPushLocked;
                return noPush();
            }
            pendingPushDeadlineMs = nowMs + PUSH_ECHO_WINDOW_MS;
            return new Decision(activityMode(), true, pendingPushLocked, 0L);
        }
        if (currentGuestReport != -1
                && !(hasPendingPush && (pendingPushDeadlineMs == 0L || nowMs < pendingPushDeadlineMs))) {
            hasPendingPush = false;
            pendingPushDeadlineMs = 0L;
            effectiveLocked = (currentGuestReport == 1);
        }
        return noPush();
    }

    Decision onAndroidChanged(boolean currentAndroidLocked, long nowMs) {
        if (currentAndroidLocked == androidLocked
                && effectiveLocked == currentAndroidLocked
                && !hasPendingPush) {
            return noPush();
        }
        androidLocked = currentAndroidLocked;
        effectiveLocked = currentAndroidLocked;
        hasPendingPush = true;
        pendingPushLocked = currentAndroidLocked;
        if (!guestReady) {
            pendingPushDeadlineMs = 0L;
            return noPush();
        }
        pendingPushDeadlineMs = nowMs + PUSH_ECHO_WINDOW_MS;
        return new Decision(activityMode(), true, currentAndroidLocked, 0L);
    }

    Decision onHomeReady(boolean isLandscape, long nowMs) {
        guestReady = true;
        if (!hasPendingPush) {
            return noPush();
        }
        long delay = (isPad && pendingPushLocked && isLandscape)
                ? IPAD_LANDSCAPE_BOOT_LOCK_DELAY_MS : 0L;
        pendingPushDeadlineMs = nowMs + delay + PUSH_ECHO_WINDOW_MS;
        return new Decision(activityMode(), true, pendingPushLocked, delay);
    }

    Decision onGuestReport(boolean guestLocked, long nowMs) {
        if (hasPendingPush) {
            if (guestLocked == pendingPushLocked) {
                hasPendingPush = false;
                pendingPushDeadlineMs = 0L;
                effectiveLocked = guestLocked;
                return noPush();
            }
            if (pendingPushDeadlineMs == 0L || nowMs < pendingPushDeadlineMs) {
                return noPush();
            }
            hasPendingPush = false;
            pendingPushDeadlineMs = 0L;
        }
        effectiveLocked = guestLocked;
        return noPush();
    }

    void onPushFailed() {
        hasPendingPush = true;
        pendingPushDeadlineMs = 0L;
    }

    private Decision noPush() {
        return new Decision(activityMode(), false, false, 0L);
    }
}
