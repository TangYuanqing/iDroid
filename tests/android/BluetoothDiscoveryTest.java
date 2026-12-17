// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.util.Arrays;

public final class BluetoothDiscoveryTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) {
        BluetoothDiscovery d = new BluetoothDiscovery();
        check(!d.recent(0));
        check(!d.reserve(0));  // boot
        d.input(123);
        check(!d.recent(122));
        check(d.recent(123) && d.recent(2123) && !d.recent(2124));
        check(!d.reserve(122));  // already queued before the touch
        check(d.reserve(124));
        check(!d.recent(125));
        check(!d.reserve(125));
        d.input(5000);
        d.pause();
        check(!d.recent(5001));
        check(!d.reserve(5001));
        d.input(6000);
        check(d.reserve(6001));  // switch from Settings straight to an app
        d.input(10010);
        check(d.reserve(10011));
        d.input(29000);
        check(!d.reserve(30123));  // no fourth start within thirty seconds
        check(!d.reserve(30124));  // that input was consumed
        d.input(30124);
        check(d.reserve(30124));   // first slot recovered
        d.input(30125);
        check(!d.reserve(30125));  // the other slots are still occupied
        d.input(36000);
        check(d.reserve(36001));
        check(!d.reserve(60000));  // idle reconfiguration
        d.input(60001);
        check(!d.reserve(62002));
        d.input(63000);
        d.pause();
        check(!d.reserve(63001));  // a gesture does not survive focus loss
        d.input(64000);
        check(d.reserve(64001));
        check(!d.reserve(95000));  // never auto-renew

        byte[] address = {1,2,3,4,5,6};
        byte[] ad = {2,1,6};
        check(Arrays.equals(BluetoothDiscovery.record(address, 1, true, -59, ad),
                new byte[]{1,2,3,4,5,6,1,1,-59,2,1,6}));
        check(BluetoothDiscovery.record(address, 0, false, 127, new byte[62]).length == 71);
        check(BluetoothDiscovery.record(address, 0, false, -50, new byte[63]) == null);
        check(BluetoothDiscovery.record(address, 0, false, -50, null) == null);
        check(BluetoothDiscovery.record(address, 0, false, 128, ad) == null);
        check(BluetoothDiscovery.record(address, 0, false, -128, ad) == null);
        check(BluetoothDiscovery.record(address, 255, false, -50, ad) == null);
        check(BluetoothDiscovery.record(new byte[5], 0, true, -50, ad) == null);
        check(BluetoothDiscovery.record(null, 0, false, -50, ad) == null);
        System.out.println("BluetoothDiscoveryTest: ok");
    }
}
