package io.github.loredcast.wirelessprosync;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.hardware.usb.UsbRequest;

import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.TimeoutException;

import io.github.loredcast.wirelessprosync.core.EraseCommand;

/** The control channel of a transmitter. Opened only to erase it. */
final class HidLink implements EraseCommand.Hid, Closeable {
    private static final int PRODUCT_TRANSMITTER = 0x0056;

    private final UsbManager usb;
    private final String deviceName;
    private final UsbDeviceConnection conn;
    private final UsbInterface intf;
    private final UsbEndpoint in;
    private final UsbRequest request = new UsbRequest();
    private final ByteBuffer reply = ByteBuffer.allocateDirect(64);
    private boolean waiting;

    HidLink(UsbManager usb, UsbDevice dev) throws IOException {
        this.usb = usb;
        deviceName = dev.getDeviceName();
        intf = controlInterface(dev);
        in = intf == null || intf.getEndpointCount() == 0 ? null : intf.getEndpoint(0);
        conn = in == null ? null : usb.openDevice(dev);
        if (conn == null) throw new IOException("Could not open the transmitter");
        if (!conn.claimInterface(intf, true)) {
            conn.close();
            throw new IOException("Another app is using the transmitter");
        }
        if (!request.initialize(conn, in)) {
            close();
            throw new IOException("Could not listen to the transmitter");
        }
    }

    static boolean isTransmitter(UsbDevice d) {
        return d.getProductId() == PRODUCT_TRANSMITTER && controlInterface(d) != null;
    }

    private static UsbInterface controlInterface(UsbDevice d) {
        for (int k = 0; k < d.getInterfaceCount(); k++) {
            if (d.getInterface(k).getInterfaceClass() == UsbConstants.USB_CLASS_HID) return d.getInterface(k);
        }
        return null;
    }

    @Override
    public boolean send(byte[] r) {
        listen(); // so that no reply is missed
        // SET_REPORT, output report: the interface has no OUT endpoint.
        return conn.controlTransfer(0x21, 0x09, 0x0200 | r[0], intf.getId(), r, r.length, 5000) == r.length;
    }

    @Override
    public int receive(byte[] buf, int timeoutMs) {
        if (!listen()) return -1;
        try {
            if (conn.requestWait(timeoutMs) != request) {
                waiting = false;
                return -1;
            }
        } catch (TimeoutException e) {
            return -1; // still queued
        }
        waiting = false;
        reply.flip();
        int n = Math.min(reply.remaining(), buf.length);
        reply.get(buf, 0, n);
        return n;
    }

    private boolean listen() {
        if (waiting) return true;
        reply.clear();
        return waiting = request.queue(reply);
    }

    @Override
    public boolean isGone() {
        return !usb.getDeviceList().containsKey(deviceName);
    }

    @Override
    public void close() {
        request.cancel();
        request.close();
        conn.releaseInterface(intf);
        conn.close();
    }
}
