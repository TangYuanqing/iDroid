// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/** Timing and wire format for the foreground scanner. */
final class BluetoothDiscovery {
    static final int SCAN_MS = 10_000;

    // bluetoothd reprograms the same LE scan at boot and periodically when
    // idle. Only a request following panel input can start a scan. Consume
    // that input once, even if the guest immediately changes its filters.
    private long interaction = -1;
    // Allow a scan in Settings followed immediately by a scan in an app.
    // Each of three slots can be used once per rolling thirty seconds.
    private final long[] available = new long[3];
    private int next;

    synchronized void input(long now) {
        interaction = now;
    }

    synchronized void pause() {
        interaction = -1;
    }

    synchronized boolean recent(long request) {
        return interaction >= 0 && request >= interaction && request - interaction <= 2000;
    }

    synchronized boolean reserve(long request) {
        if (!recent(request)) return false;
        interaction = -1;
        if (request < available[next]) return false;
        available[next] = request + 30_000;
        next = (next + 1) % available.length;
        return true;
    }

    // One SOCK_SEQPACKET record. Six address bytes in network order,
    // address type, connectable, signed dBm, then up to two 31-byte PDUs.
    static byte[] record(byte[] address, int addressType, boolean connectable, int rssi, byte[] ad) {
        if (address == null || address.length != 6 || (addressType != 0 && addressType != 1)
                || rssi < -127 || (rssi > 20 && rssi != 127)
                || ad == null || ad.length == 0 || ad.length > 62) return null;
        byte[] packet = new byte[9 + ad.length];
        System.arraycopy(address, 0, packet, 0, 6);
        packet[6] = (byte) addressType;
        packet[7] = (byte) (connectable ? 1 : 0);
        packet[8] = (byte) rssi;
        System.arraycopy(ad, 0, packet, 9, ad.length);
        return packet;
    }
}
