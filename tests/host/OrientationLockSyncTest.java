// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/**
 * Host JVM unit tests for OrientationLockSyncState bidirectional synchronization.
 */
public final class OrientationLockSyncTest {
    private static int failures;

    private static void check(boolean cond, String msg) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            failures++;
        } else {
            System.out.println("ok " + msg);
        }
    }

    private static void testColdBootPhone() {
        // Android auto-rotate OFF (locked): iPhone locks activity to portrait, pushes lock on HomeReady.
        OrientationLockSyncState s = new OrientationLockSyncState(false, true);
        OrientationLockSyncState.Decision boot = s.onFreshBoot(true);
        check(boot.activityMode == OrientationLockSyncState.MODE_LOCKED_PORTRAIT && !boot.shouldPush,
                "phone cold boot locked uses MODE_LOCKED_PORTRAIT without pre-ready push");

        OrientationLockSyncState.Decision ready = s.onHomeReady(false, 1000L);
        check(ready.shouldPush && ready.pushLocked && ready.pushDelayMs == 0L,
                "phone cold boot locked pushes lock immediately on HomeReady");

        OrientationLockSyncState.Decision echo = s.onGuestReport(true, 1100L);
        check(echo.activityMode == OrientationLockSyncState.MODE_LOCKED_PORTRAIT && !s.hasPendingPush(),
                "phone locked echo clears pending push");

        // Android auto-rotate ON (unlocked): iPhone follows Android, pushes unlock on HomeReady.
        OrientationLockSyncState u = new OrientationLockSyncState(false, false);
        OrientationLockSyncState.Decision uBoot = u.onFreshBoot(false);
        check(uBoot.activityMode == OrientationLockSyncState.MODE_FOLLOW_ANDROID && !uBoot.shouldPush,
                "phone cold boot unlocked uses MODE_FOLLOW_ANDROID");
        OrientationLockSyncState.Decision uReady = u.onHomeReady(false, 2000L);
        check(uReady.shouldPush && !uReady.pushLocked && uReady.pushDelayMs == 0L,
                "phone cold boot unlocked pushes unlock on HomeReady");
    }

    private static void testColdBootPadLandscapeAndPortrait() {
        OrientationLockSyncState padLandscape = new OrientationLockSyncState(true, true);
        OrientationLockSyncState.Decision boot = padLandscape.onFreshBoot(true);
        check(boot.activityMode == OrientationLockSyncState.MODE_FOLLOW_ANDROID && !boot.shouldPush,
                "iPad cold boot with Android locked keeps MODE_FOLLOW_ANDROID for landscape boot");

        OrientationLockSyncState.Decision readyLand = padLandscape.onHomeReady(true, 1000L);
        check(readyLand.shouldPush && readyLand.pushLocked
                        && readyLand.pushDelayMs == OrientationLockSyncState.IPAD_LANDSCAPE_BOOT_LOCK_DELAY_MS,
                "iPad landscape cold boot delays lock push until landscape rotation settles");

        OrientationLockSyncState padPortrait = new OrientationLockSyncState(true, true);
        padPortrait.onFreshBoot(true);
        OrientationLockSyncState.Decision readyPort = padPortrait.onHomeReady(false, 1000L);
        check(readyPort.shouldPush && readyPort.pushLocked && readyPort.pushDelayMs == 0L,
                "iPad portrait cold boot pushes lock with zero delay");
    }

    private static void testLiveAndroidToggle() {
        // iPhone: unlocked -> locked -> unlocked.
        OrientationLockSyncState phone = new OrientationLockSyncState(false, false);
        phone.onHomeReady(false, 100L);
        phone.onGuestReport(false, 150L);

        OrientationLockSyncState.Decision lock = phone.onAndroidChanged(true, 200L);
        check(lock.shouldPush && lock.pushLocked && lock.pushDelayMs == 0L
                        && lock.activityMode == OrientationLockSyncState.MODE_LOCKED_PORTRAIT,
                "phone live Android lock pushes lock and uses MODE_LOCKED_PORTRAIT");
        phone.onGuestReport(true, 250L);

        OrientationLockSyncState.Decision unlock = phone.onAndroidChanged(false, 300L);
        check(unlock.shouldPush && !unlock.pushLocked && unlock.pushDelayMs == 0L
                        && unlock.activityMode == OrientationLockSyncState.MODE_FOLLOW_ANDROID,
                "phone live Android unlock pushes unlock and uses MODE_FOLLOW_ANDROID");

        // iPad: unlocked -> locked -> unlocked.
        OrientationLockSyncState pad = new OrientationLockSyncState(true, false);
        pad.onHomeReady(true, 100L);
        pad.onGuestReport(false, 150L);

        OrientationLockSyncState.Decision padLock = pad.onAndroidChanged(true, 200L);
        check(padLock.shouldPush && padLock.pushLocked
                        && padLock.activityMode == OrientationLockSyncState.MODE_FOLLOW_ANDROID,
                "iPad live Android lock pushes lock and uses MODE_FOLLOW_ANDROID");
        pad.onGuestReport(true, 250L);

        OrientationLockSyncState.Decision padUnlock = pad.onAndroidChanged(false, 300L);
        check(padUnlock.shouldPush && !padUnlock.pushLocked
                        && padUnlock.activityMode == OrientationLockSyncState.MODE_FOLLOW_ANDROID,
                "iPad live Android unlock pushes unlock and uses MODE_FOLLOW_ANDROID");
    }

    private static void testLiveIosUnlockWhileAndroidLocked() {
        OrientationLockSyncState s = new OrientationLockSyncState(false, true);
        s.onHomeReady(false, 100L);
        s.onGuestReport(true, 150L);

        OrientationLockSyncState.Decision d = s.onGuestReport(false, 500L);
        check(!d.shouldPush && d.activityMode == OrientationLockSyncState.MODE_UNLOCKED_OVERRIDE,
                "iOS Control Center unlock while Android locked enables MODE_UNLOCKED_OVERRIDE without pushback");
    }

    private static void testLiveIosLockWhileAndroidUnlocked() {
        OrientationLockSyncState phone = new OrientationLockSyncState(false, false);
        phone.onHomeReady(false, 100L);
        phone.onGuestReport(false, 150L);
        OrientationLockSyncState.Decision pd = phone.onGuestReport(true, 500L);
        check(!pd.shouldPush && pd.activityMode == OrientationLockSyncState.MODE_LOCKED_PORTRAIT,
                "iOS Control Center lock on iPhone while Android unlocked locks activity to portrait");

        OrientationLockSyncState pad = new OrientationLockSyncState(true, false);
        pad.onHomeReady(true, 100L);
        pad.onGuestReport(false, 150L);
        OrientationLockSyncState.Decision id = pad.onGuestReport(true, 500L);
        check(!id.shouldPush && id.activityMode == OrientationLockSyncState.MODE_LOCKED_CURRENT,
                "iOS Control Center lock on iPad while Android unlocked freezes current orientation");
    }

    private static void testEchoWindowAndDeadlineExpiry() {
        // Stale opposite report ignored inside echo window; matching report clears immediately;
        // report after deadline expiry is adopted.
        OrientationLockSyncState s = new OrientationLockSyncState(false, false);
        s.onHomeReady(false, 100L);
        s.onGuestReport(false, 150L);

        // Push lock at t=200 (deadline = 200 + 1500 = 1700).
        s.onAndroidChanged(true, 200L);
        OrientationLockSyncState.Decision stale = s.onGuestReport(false, 500L);
        check(stale.activityMode == OrientationLockSyncState.MODE_LOCKED_PORTRAIT && s.hasPendingPush(),
                "stale in-flight unlock report is ignored during echo window");

        // Matching echo clears pending immediately, allowing an immediate subsequent CC unlock.
        s.onGuestReport(true, 600L);
        check(!s.hasPendingPush(), "matching echo clears pending push");
        OrientationLockSyncState.Decision ccUnlock = s.onGuestReport(false, 650L);
        check(ccUnlock.activityMode == OrientationLockSyncState.MODE_UNLOCKED_OVERRIDE,
                "guest unlock right after confirmation echo takes effect immediately");

        // Push lock at t=1000 (deadline = 2500), never gets matching echo; after deadline, opposite is adopted.
        s.onAndroidChanged(true, 1000L);
        OrientationLockSyncState.Decision expired = s.onGuestReport(false, 2600L);
        check(!s.hasPendingPush() && expired.activityMode == OrientationLockSyncState.MODE_UNLOCKED_OVERRIDE,
                "guest report after expired push deadline clears pending and adopts guest state");
    }

    private static void testPushFailureRetry() {
        OrientationLockSyncState s = new OrientationLockSyncState(false, true);
        OrientationLockSyncState.Decision first = s.onHomeReady(false, 1000L);
        check(first.shouldPush && first.pushLocked, "initial HomeReady requests lock push");
        s.onPushFailed();
        check(s.hasPendingPush(), "onPushFailed retains pending push");

        OrientationLockSyncState.Decision retry = s.onHomeReady(false, 2000L);
        check(retry.shouldPush && retry.pushLocked, "subsequent HomeReady retries failed push");
    }

    private static void testResumeRunning() {
        // Unchanged Android setting preserves iOS override.
        OrientationLockSyncState s1 = new OrientationLockSyncState(false, true);
        s1.onHomeReady(false, 100L);
        s1.onGuestReport(true, 150L);
        s1.onGuestReport(false, 200L);  // iOS unlocked -> MODE_UNLOCKED_OVERRIDE
        OrientationLockSyncState.Decision r1 = s1.onResumeRunning(true, 0, 500L);
        check(!r1.shouldPush && r1.activityMode == OrientationLockSyncState.MODE_UNLOCKED_OVERRIDE,
                "resume with unchanged Android setting preserves iOS override");

        // Changed Android setting while away pushes new Android state to iOS.
        OrientationLockSyncState.Decision r2 = s1.onResumeRunning(false, 0, 600L);
        check(r2.shouldPush && !r2.pushLocked && r2.activityMode == OrientationLockSyncState.MODE_FOLLOW_ANDROID,
                "resume with changed Android setting pushes Android state to iOS");

        // Interrupted pending push retries on resume.
        OrientationLockSyncState s2 = new OrientationLockSyncState(true, true);
        s2.onHomeReady(true, 100L);
        s2.onPushFailed();
        OrientationLockSyncState.Decision r3 = s2.onResumeRunning(true, 0, 500L);
        check(r3.shouldPush && r3.pushLocked, "resume retries interrupted pending push");
    }

    private static void testParseReport() {
        check(OrientationLockSyncState.parseReport("0") == 0, "parse '0' -> 0");
        check(OrientationLockSyncState.parseReport("1") == 1, "parse '1' -> 1");
        check(OrientationLockSyncState.parseReport("0\n") == 0, "parse '0\\n' -> 0");
        check(OrientationLockSyncState.parseReport("1\n") == 1, "parse '1\\n' -> 1");
        check(OrientationLockSyncState.parseReport("") == -1, "parse '' -> -1");
        check(OrientationLockSyncState.parseReport(null) == -1, "parse null -> -1");
        check(OrientationLockSyncState.parseReport("2") == -1, "parse '2' -> -1");
        check(OrientationLockSyncState.parseReport("abc") == -1, "parse 'abc' -> -1");
    }

    public static void main(String[] args) {
        testColdBootPhone();
        testColdBootPadLandscapeAndPortrait();
        testLiveAndroidToggle();
        testLiveIosUnlockWhileAndroidLocked();
        testLiveIosLockWhileAndroidUnlocked();
        testEchoWindowAndDeadlineExpiry();
        testPushFailureRetry();
        testResumeRunning();
        testParseReport();
        if (failures != 0) {
            System.err.println(failures + " OrientationLockSyncTest failure(s)");
            System.exit(1);
        }
        System.out.println("OrientationLockSyncTest: ok");
    }
}
