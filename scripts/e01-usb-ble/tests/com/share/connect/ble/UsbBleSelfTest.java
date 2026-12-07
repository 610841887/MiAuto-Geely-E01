package com.share.connect.ble;

import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.le.AdvertiseData;
import android.hardware.usb.UsbConfiguration;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.Parcelable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.UUID;

/** Runs on the real API 22 framework with app_process, without physical USB hardware. */
public final class UsbBleSelfTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static UsbDevice device(int vendor, int product, int klass, boolean complete) throws Exception {
        UsbEndpoint event = UsbEndpoint.class.getConstructor(int.class,int.class,int.class,int.class)
                .newInstance(0x81,3,16,1);
        UsbEndpoint input = UsbEndpoint.class.getConstructor(int.class,int.class,int.class,int.class)
                .newInstance(0x82,2,64,0);
        UsbEndpoint output = UsbEndpoint.class.getConstructor(int.class,int.class,int.class,int.class)
                .newInstance(0x02,2,64,0);
        UsbInterface face = UsbInterface.class.getConstructor(int.class,int.class,String.class,int.class,int.class,int.class)
                .newInstance(0,0,"HCI",klass,1,1);
        UsbInterface.class.getMethod("setEndpoints", Parcelable[].class).invoke(face,
                (Object)(complete ? new Parcelable[]{event,input,output} : new Parcelable[]{input,output}));
        UsbConfiguration config = UsbConfiguration.class.getConstructor(int.class,String.class,int.class,int.class)
                .newInstance(1,"Bluetooth",0x80,50);
        UsbConfiguration.class.getMethod("setInterfaces", Parcelable[].class).invoke(config,(Object)new Parcelable[]{face});
        UsbDevice result = UsbDevice.class.getConstructor(String.class,int.class,int.class,int.class,int.class,int.class,
                String.class,String.class,String.class).newInstance("/dev/bus/usb/001/003",vendor,product,klass,1,1,"test","test","test");
        UsbDevice.class.getMethod("setConfigurations", Parcelable[].class).invoke(result,(Object)new Parcelable[]{config});
        return result;
    }

    public static void main(String[] args) throws Exception {
        Looper.prepareMainLooper();
        check("手车互联1234".equals(E01UsbBle.normalizeBluetoothName("\u3000手车互联1234\u00a0")), "16 UTF-8 bytes");
        check(E01UsbBle.normalizeBluetoothName("手车互联12345") == null, "name exceeds the ICCOA field");
        check(E01UsbBle.normalizeBluetoothName(" \u3000") == null, "empty name");
        check(E01UsbBle.normalizeBluetoothName("Mi\u0000Auto") == null, "embedded NUL");
        ArrayList<byte[]> packets = new ArrayList<>();
        UsbFrames events = new UsbFrames(4);
        events.accept(new byte[]{0x0e},packets::add);
        check(packets.isEmpty(),"split event header");
        events.accept(new byte[]{4,1,3,12,0,0x13,0},packets::add);
        check(packets.size()==2 && Arrays.equals(packets.get(0),new byte[]{14,4,1,3,12,0}),"event reassembly");
        packets.clear();
        UsbFrames acl = new UsbFrames(2);
        acl.accept(new byte[]{0x40,0x20,3},packets::add);
        acl.accept(new byte[]{0,1,2},packets::add);
        check(packets.isEmpty(),"split ACL");
        acl.accept(new byte[]{3,0x40,0x20,0,0},packets::add);
        check(packets.size()==2 && packets.get(0).length==7,"ACL reassembly and coalescing");
        try {
            new UsbFrames(2).accept(new byte[]{0x40,0x20,1,4},packets::add);
            throw new AssertionError("oversized ACL accepted");
        } catch (IOException expected) {}
        check(E01UsbBle.isBluetoothDevice(device(0x0a12,1,0xe0,true)),"CSR HCI");
        check(E01UsbBle.isBluetoothDevice(device(0x1234,0xabcd,0xe0,true)),"generic HCI without VID/PID whitelist");
        check(E01UsbBle.isBluetoothDevice(device(0x0a5c,0x21ec,0xff,true)),"BCM20702 vendor HCI interface");
        check(!E01UsbBle.isBluetoothDevice(device(0x0a5c,0x21ed,0xff,true)),"unknown Broadcom product");
        check(!E01UsbBle.isBluetoothDevice(device(0x1234,1,0xff,true)),"unknown vendor interface");
        check(!E01UsbBle.isBluetoothDevice(device(0x0a5c,0x21ec,0xff,false)),"incomplete Broadcom HCI endpoints");
        check(!E01UsbBle.isBluetoothDevice(device(0x1234,1,1,true)),"audio-only interface");
        check(!E01UsbBle.isBluetoothDevice(device(0x1234,1,0xe0,false)),"missing interrupt input");
        check(!E01UsbBle.isBluetoothDevice(null),"null descriptor");

        AdvertiseData adv = new AdvertiseData.Builder()
                .addServiceUuid(ParcelUuid.fromString("0000fcfb-0000-1000-8000-00805f9b34fb"))
                .addServiceData(ParcelUuid.fromString("00000001-0000-1000-8000-00805f9b34fb"),new byte[]{1,2,3}).build();
        byte[] raw = {2,1,6,3,3,(byte)0xfb,(byte)0xfc,6,0x16,1,0,1,2,3};
        check(Arrays.equals(E01UsbBle.advertisingBytes(adv,true),raw),"SDK advertising bytes");
        UUID serviceId=UUID.fromString("2abcc850-9935-4f8a-ba84-123456789100");
        BluetoothGattService service=new BluetoothGattService(serviceId,0);
        service.addCharacteristic(new BluetoothGattCharacteristic(UUID.fromString("2abcc850-9935-4f8a-ba84-123456789101"),8,16));
        service.addCharacteristic(new BluetoothGattCharacteristic(UUID.fromString("2abcc850-9935-4f8a-ba84-123456789102"),16,1));
        byte[] config=E01UsbBle.configuration(service,adv,new AdvertiseData.Builder().build());
        check(config.length==50+raw.length && config[2]==0x2a && config[3]==(byte)0xbc,"GATT service serialization");
        check(Arrays.equals(Arrays.copyOfRange(config,50,config.length),raw),"native advertising configuration");
        try {
            AdvertiseData large=new AdvertiseData.Builder().addManufacturerData(1,new byte[29]).build();
            E01UsbBle.advertisingBytes(large,true);
            throw new AssertionError("oversized advertising accepted");
        } catch (IllegalArgumentException expected) {}
        System.out.println("PASS API22 USB descriptors, HCI framing, advertising bytes, GATT configuration and limits.");
    }
}
