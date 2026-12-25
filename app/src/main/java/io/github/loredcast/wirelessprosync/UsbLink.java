package io.github.loredcast.wirelessprosync;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.io.Closeable;
import java.io.IOException;

import io.github.loredcast.wirelessprosync.core.BulkLink;

/** Talks to the mass-storage interface of a RØDE device through Android's USB host API. */
final class UsbLink implements BulkLink, Closeable {
    final String deviceName;
    private final UsbDeviceConnection conn;
    private final UsbInterface intf;
    private final UsbEndpoint in, out;
    private volatile boolean closed;

    UsbLink(UsbManager usb, UsbDevice dev) throws IOException {
        deviceName = dev.getDeviceName();
        intf = storageInterface(dev);
        if (intf == null) throw new IOException("No storage on this device");
        UsbEndpoint i = null, o = null;
        for (int k = 0; k < intf.getEndpointCount(); k++) {
            UsbEndpoint e = intf.getEndpoint(k);
            if (e.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
            if (e.getDirection() == UsbConstants.USB_DIR_IN) i = e;
            else o = e;
        }
        conn = i == null || o == null ? null : usb.openDevice(dev);
        if (conn == null) throw new IOException("Could not open the USB device");
        in = i;
        out = o;
        // "true" takes the interface over from Android's own storage driver.
        if (!conn.claimInterface(intf, true)) {
            conn.close();
            throw new IOException("Another app is using the transmitter");
        }
    }

    /** The SCSI bulk-only interface, or null while the device only offers its control channel. */
    static UsbInterface storageInterface(UsbDevice dev) {
        for (int k = 0; k < dev.getInterfaceCount(); k++) {
            UsbInterface i = dev.getInterface(k);
            if (i.getInterfaceClass() == UsbConstants.USB_CLASS_MASS_STORAGE
                    && i.getInterfaceSubclass() == 6 && i.getInterfaceProtocol() == 0x50) return i;
        }
        return null;
    }

    /** The storage half of a charge case (Charge Case, Charge Case+). */
    static boolean isCaseStorage(UsbDevice d) {
        return (d.getProductId() == 0x005E || d.getProductId() == 0x007C) && storageInterface(d) != null;
    }

    /** The control half of a charge case, which connects separately from the storage. */
    static boolean isCaseControl(UsbDevice d) {
        return d.getProductId() == 0x005A || d.getProductId() == 0x007A;
    }

    @Override
    public int out(byte[] buf, int off, int len, int timeoutMs) {
        return closed ? -1 : conn.bulkTransfer(out, buf, off, len, timeoutMs);
    }

    @Override
    public int in(byte[] buf, int off, int len, int timeoutMs) {
        return closed ? -1 : conn.bulkTransfer(in, buf, off, len, timeoutMs);
    }

    @Override
    public void clearHalt(boolean input) {
        if (!closed) conn.controlTransfer(0x02, 0x01, 0, (input ? in : out).getAddress(), null, 0, 1000);
    }

    @Override
    public void massStorageReset() {
        if (!closed) conn.controlTransfer(0x21, 0xFF, 0, intf.getId(), null, 0, 1000);
    }

    @Override
    public int maxLun() {
        byte[] b = new byte[1];
        int n = closed ? -1 : conn.controlTransfer(0xA1, 0xFE, 0, intf.getId(), b, 1, 1000);
        return n == 1 && b[0] > 0 && b[0] < 16 ? b[0] : 0;
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    /** Marks the device as gone so that a running transfer stops retrying. */
    void abandon() {
        closed = true;
    }

    /** Commands hold this lock too, so the connection is never closed under a running transfer. */
    @Override
    public synchronized void close() {
        closed = true;
        conn.releaseInterface(intf);
        conn.close();
    }
}
