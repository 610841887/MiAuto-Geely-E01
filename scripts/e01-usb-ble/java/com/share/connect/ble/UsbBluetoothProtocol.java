package com.share.connect.ble;

import android.content.Context;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

/** Finds the USB interface used by the CarLink BLE host. */
public final class UsbBluetoothProtocol {
    private UsbBluetoothProtocol() {}

    public static boolean present(Context context) {
        return findDevice((UsbManager) context.getSystemService(Context.USB_SERVICE)) != null;
    }

    static UsbDevice findDevice(UsbManager manager) {
        if (manager != null) {
            for (UsbDevice device : manager.getDeviceList().values()) {
                if (hciInterface(device) != null) return device;
            }
        }
        return null;
    }

    static UsbInterface hciInterface(UsbDevice device) {
        if (device == null) return null;
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface face = device.getInterface(i);
            boolean broadcom = device.getVendorId() == 0x0a5c && device.getProductId() == 0x21ec
                    && face.getId() == 0 && face.getInterfaceClass() == 0xff;
            if ((face.getInterfaceClass() != 0xe0 && !broadcom)
                    || face.getInterfaceSubclass() != 1 || face.getInterfaceProtocol() != 1) continue;
            boolean event = false, input = false, output = false;
            for (int j = 0; j < face.getEndpointCount(); j++) {
                UsbEndpoint ep = face.getEndpoint(j);
                event |= ep.getType() == UsbConstants.USB_ENDPOINT_XFER_INT && ep.getDirection() == UsbConstants.USB_DIR_IN;
                input |= ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.getDirection() == UsbConstants.USB_DIR_IN;
                output |= ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.getDirection() == UsbConstants.USB_DIR_OUT;
            }
            if (event && input && output) return face;
        }
        return null;
    }
}
