// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

/** Timing and wire format for the optional foreground scanner. */
final class BluetoothDiscovery {
    static final int SCAN_MS = 10_000;

    // bluetoothd reprograms the same LE scan at boot and periodically when
    // idle. Only a request following panel input can start a scan. Consume
    // that input once, even if the guest immediately changes its filters.
    private long interaction = -1;
    private long nextScan;

    synchronized void input(long now) {
        interaction = now;
    }

    synchronized void pause() {
        interaction = -1;
    }

    synchronized boolean reserve(long request) {
        if (interaction < 0 || request < interaction || request - interaction > 2000) return false;
        interaction = -1;
        if (request < nextScan) return false;
        nextScan = request + SCAN_MS;
        return true;
    }

    // One SOCK_SEQPACKET record. Six address bytes in network order,
    // address type, connectable, signed dBm, then up to two 31-byte PDUs.
    static byte[] record(byte[] address, int addressType, boolean connectable, int rssi, byte[] ad) {
        if (address.length != 6 || (addressType != 0 && addressType != 1)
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
