// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/**
 * Pure state machine for bidirectional orientation-lock synchronization between
 * Android's system auto-rotate setting and iOS's SpringBoard orientation lock.
 *
 * <p>Android's setting is pushed to iOS when it changes (and once per boot, when the Home
 * Screen is up); iOS's own lock (Control Center) only moves the app's window. A push waits
 * for iOS to echo it: a report from before the command arrived is ignored for
 * {@link #PUSH_ECHO_WINDOW_MS}, and when that window ends without the echo, what iOS last
 * reported is taken ({@link #onEchoWindowExpired}).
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
    /** iPadOS locked the orientation it shows: the window keeps its current one (LOCKED). */
    static final int MODE_LOCKED_CURRENT = 3;

    /** idroid-installd answers a command from a helper process it starts for it, in well under this. */
    static final long PUSH_ECHO_WINDOW_MS = 3000L;
    /**
     * A tablet that is not upright is locked only once the panel has re-sent its orientation
     * to SpringBoard (PanelView's resync after the Home Screen appears, #1360), and this long
     * after it, for SpringBoard to turn.
     */
    static final long IPAD_ORIENTATION_SETTLE_MS = 1000L;
    /** The longest such a lock waits for that re-send. */
    static final long IPAD_ORIENTATION_FALLBACK_MS = 8000L;

    static final class Decision {
        final int activityMode;
        final boolean shouldPush;
        final boolean pushLocked;
        final long pushDelayMs;
        /**
         * Unlock iOS now, ahead of the delayed lock: a lock iOS already holds (it keeps one
         * across a respring) would otherwise hold SpringBoard upright while the panel turns it.
         */
        final boolean unlockFirst;

        Decision(int activityMode, boolean shouldPush, boolean pushLocked, long pushDelayMs, boolean unlockFirst) {
            this.activityMode = activityMode;
            this.shouldPush = shouldPush;
            this.pushLocked = pushLocked;
            this.pushDelayMs = pushDelayMs;
            this.unlockFirst = unlockFirst;
        }
    }

    private final boolean isPad;
    private boolean androidLocked;
    private boolean effectiveLocked;
    private boolean guestReady;
    // Android's setting on its way to iOS. Not sent: waiting for the Home Screen, for the
    // panel's orientation (awaitingOrientation) or its delay, or the last try failed.
    private boolean hasPendingPush;
    private boolean pendingPushLocked;
    private boolean pushSent;
    private boolean awaitingOrientation;
    // Sent: until when a report that differs is taken for one from before the command.
    // Scheduled: until when it is due with its echo window. 0: no time set.
    private long pendingPushDeadlineMs;

    OrientationLockSyncState(boolean isPad, boolean initialAndroidLocked) {
        this.isPad = isPad;
        onFreshBoot(initialAndroidLocked);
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
        // Until Android's lock has reached iPadOS, the window takes Android's own rotation (a
        // tablet that boots in landscape, #1360). Then it keeps the one iPadOS locked: Android's
        // rotation button must not turn the window away from it.
        return hasPendingPush ? MODE_FOLLOW_ANDROID : MODE_LOCKED_CURRENT;
    }

    boolean hasPendingPush() {
        return hasPendingPush;
    }

    /** When the pending push's echo window ends (uptime ms), or 0 when none is under way. */
    long pendingDeadlineMs() {
        return hasPendingPush ? pendingPushDeadlineMs : 0L;
    }

    /**
     * Android's setting as iOS has confirmed it for this boot (1 locked, 0 not), or -1 while
     * a push is pending. Kept beside the guest's report, so an app process that finds the
     * system running can tell iOS's own lock from a change Android made meanwhile.
     */
    int syncedAndroid() {
        return hasPendingPush ? -1 : (androidLocked ? 1 : 0);
    }

    Decision onFreshBoot(boolean currentAndroidLocked) {
        guestReady = false;
        androidLocked = currentAndroidLocked;
        setPending(currentAndroidLocked);
        return noPush();
    }

    /**
     * A system an earlier app process booted: `syncedAndroid` is what that process last
     * recorded (syncedAndroid(), -1 for none), `guestReport` iOS's lock as it says.
     */
    Decision onReattach(boolean currentAndroidLocked, int syncedAndroid, int guestReport) {
        if (syncedAndroid == -1 || guestReport == -1 || (syncedAndroid == 1) != currentAndroidLocked) {
            // Never synced for this boot, iOS has said nothing, or Android's setting changed
            // while no app process watched it: Android's setting goes to iOS.
            return onFreshBoot(currentAndroidLocked);
        }
        guestReady = false;
        androidLocked = currentAndroidLocked;
        clearPending();
        effectiveLocked = guestReport == 1;  // what iOS has, Control Center's choice included
        return noPush();
    }

    Decision onResumeRunning(boolean currentAndroidLocked, int currentGuestReport,
                             boolean orientationSettled, long nowMs) {
        if (currentAndroidLocked != androidLocked) {
            return onAndroidChanged(currentAndroidLocked, orientationSettled, nowMs);
        }
        if (hasPendingPush) {
            if (pushSent) {
                if (currentGuestReport != -1 && currentGuestReport == (pendingPushLocked ? 1 : 0)) {
                    confirm();
                    return noPush();
                }
                if (nowMs < pendingPushDeadlineMs) return noPush();  // still on its way
                Decision expired = onEchoWindowExpired(currentGuestReport, nowMs);
                if (!hasPendingPush) return expired;  // iOS's own state taken
            }
            return guestReady ? push(nowMs, orientationSettled) : noPush();
        }
        if (currentGuestReport != -1) effectiveLocked = currentGuestReport == 1;
        return noPush();
    }

    Decision onAndroidChanged(boolean currentAndroidLocked, boolean orientationSettled, long nowMs) {
        if (currentAndroidLocked == androidLocked) {
            return noPush();  // not a change: iOS's own choice stays
        }
        androidLocked = currentAndroidLocked;
        setPending(currentAndroidLocked);
        return guestReady ? push(nowMs, orientationSettled) : noPush();
    }

    Decision onHomeReady(boolean orientationSettled, long nowMs) {
        guestReady = true;
        if (!hasPendingPush) {
            return noPush();
        }
        return push(nowMs, orientationSettled);
    }

    /** The panel re-sent its orientation to SpringBoard: a lock waiting for it follows. */
    Decision onOrientationSettled(long nowMs) {
        if (!hasPendingPush || !awaitingOrientation) {
            return noPush();
        }
        awaitingOrientation = false;
        pendingPushDeadlineMs = nowMs + IPAD_ORIENTATION_SETTLE_MS + PUSH_ECHO_WINDOW_MS;
        return new Decision(activityMode(), true, pendingPushLocked, IPAD_ORIENTATION_SETTLE_MS, false);
    }

    Decision onGuestReport(boolean guestLocked, long nowMs) {
        if (hasPendingPush) {
            if (pushSent && guestLocked == pendingPushLocked) {
                confirm();
                return noPush();
            }
            // Before the command went (the Home Screen's first report, the echo of an unlock
            // ahead of a lock), or a report from before it arrived.
            if (!pushSent || nowMs < pendingPushDeadlineMs) {
                return noPush();
            }
            clearPending();
        }
        effectiveLocked = guestLocked;
        return noPush();
    }

    /**
     * The pending push's echo window has ended without its echo: take what iOS last reported
     * (`guestReport`), or, with no report at all, keep the push to send again.
     */
    Decision onEchoWindowExpired(int guestReport, long nowMs) {
        if (!hasPendingPush || pendingPushDeadlineMs == 0L || nowMs < pendingPushDeadlineMs) {
            return noPush();
        }
        if (!pushSent || guestReport == -1) {
            onPushFailed();
            return noPush();
        }
        if (guestReport == (pendingPushLocked ? 1 : 0)) {
            confirm();
        } else {
            clearPending();
            effectiveLocked = guestReport == 1;
        }
        return noPush();
    }

    /** The pending push's command was written to iOS at `nowMs`. */
    void onPushSent(long nowMs) {
        pushSent = true;
        awaitingOrientation = false;
        pendingPushDeadlineMs = nowMs + PUSH_ECHO_WINDOW_MS;
    }

    /** The pending push did not reach iOS: it is sent again on the next Home Screen or resume. */
    void onPushFailed() {
        if (!hasPendingPush) return;
        pushSent = false;
        awaitingOrientation = false;
        pendingPushDeadlineMs = 0L;
    }

    private Decision push(long nowMs, boolean orientationSettled) {
        pushSent = false;
        if (isPad && pendingPushLocked && !orientationSettled) {
            awaitingOrientation = true;
            pendingPushDeadlineMs = nowMs + IPAD_ORIENTATION_FALLBACK_MS + PUSH_ECHO_WINDOW_MS;
            return new Decision(activityMode(), true, true, IPAD_ORIENTATION_FALLBACK_MS, true);
        }
        awaitingOrientation = false;
        pendingPushDeadlineMs = nowMs + PUSH_ECHO_WINDOW_MS;
        return new Decision(activityMode(), true, pendingPushLocked, 0L, false);
    }

    private void setPending(boolean locked) {
        effectiveLocked = locked;
        hasPendingPush = true;
        pendingPushLocked = locked;
        pushSent = false;
        awaitingOrientation = false;
        pendingPushDeadlineMs = 0L;
    }

    private void confirm() {
        effectiveLocked = pendingPushLocked;
        clearPending();
    }

    private void clearPending() {
        hasPendingPush = false;
        pushSent = false;
        awaitingOrientation = false;
        pendingPushDeadlineMs = 0L;
    }

    private Decision noPush() {
        return new Decision(activityMode(), false, false, 0L, false);
    }
}
