package com.share.connect.ble;

import android.app.Activity;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.le.AdvertiseData;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.hardware.usb.UsbRequest;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.SystemClock;
import android.util.Log;
import android.util.SparseArray;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** USB Host owns a standard HCI controller. The SDK retains its existing CarWith callbacks. */
public final class E01UsbBle {
    public interface Owner {
        AdvertiseData usbAdvertisement();
        AdvertiseData usbScanResponse();
        BluetoothGattService usbGattService();
        BluetoothGattServerCallback usbGattCallback();
        void usbResetState();
        void usbResult(boolean success);
    }

    interface RadioListener {
        void changed();
    }

    static final byte[] NO_DATA = new byte[0];
    static final String PREFERENCES = "e01-usb-bluetooth";
    private static final String NAME_KEY = "local_name";
    private static final String DEFAULT_NAME = "MiAuto E01";
    private static final int SET_NAME = 0x17, SET_SCAN_RESPONSE = 0x18;
    private static final int MAX_NAME_BYTES = 16; // ICCOA CarLink scan response name field.
    private static final String TAG = "MiAuto/USBBLE";
    private static final String PERMISSION = "com.miauto.e01.USB_BLUETOOTH_PERMISSION";
    private static final int CARWITH_HOTSPOT_TYPE = 1002;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile E01UsbBle current;
    private static volatile Session retiring;
    private static volatile String status = "等待启动 MiAuto 并插入 USB 蓝牙适配器";
    private final Context context;
    private volatile Owner sdk;
    private final UsbManager manager;
    private String permissionPending;
    private String permissionDenied;
    private volatile Session session;
    private boolean wanted;
    private boolean prepared;
    private boolean allowUsbPrompt = true;
    private boolean retryAfterClose;
    private boolean startFailed;
    private boolean bleIdle = true;
    private RadioListener radioListener;
    private volatile BluetoothGattService service;

    private E01UsbBle(Context context) {
        this.context = context.getApplicationContext();
        this.manager = (UsbManager) this.context.getSystemService(Context.USB_SERVICE);
        IntentFilter filter = new IntentFilter();
        filter.addAction(PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) this.context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else this.context.registerReceiver(receiver, filter);
        record(findDevice() == null ? "未插入 USB HCI 蓝牙适配器" : "已识别 USB HCI 蓝牙适配器");
    }

    public static void attach(Context context) {
        MAIN.post(() -> owner(context));
    }

    static synchronized E01UsbBle radio(Context context) {
        if (current == null) current = new E01UsbBle(context);
        return current;
    }

    private static E01UsbBle owner(Context context) {
        E01UsbBle radio = radio(context);
        if (context instanceof Owner) radio.sdk = (Owner) context;
        return radio;
    }

    public static boolean select(Context context) {
        return owner(context).findDevice() != null;
    }

    static String bluetoothName(Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(NAME_KEY, DEFAULT_NAME);
    }

    public static String carLinkBluetoothName(Context context, String original) {
        return UsbBluetoothProtocol.present(context) ? bluetoothName(context) : original;
    }

    static String normalizeBluetoothName(String value) {
        // DiPlay trims the iAP2 name with Kotlin's Unicode whitespace rules.
        int start = 0, end = value.length();
        while (start < end && nameSpace(value.charAt(start))) start++;
        while (end > start && nameSpace(value.charAt(end - 1))) end--;
        String name = value.substring(start, end);
        if (name.isEmpty() || !StandardCharsets.UTF_8.newEncoder().canEncode(name)
                || name.getBytes(StandardCharsets.UTF_8).length > MAX_NAME_BYTES) return null;
        for (int i = 0; i < name.length(); i++) {
            if (Character.isISOControl(name.charAt(i))) return null;
        }
        return name;
    }

    private static boolean nameSpace(char character) {
        return Character.isWhitespace(character) || Character.isSpaceChar(character);
    }

    boolean renameBluetooth(String value) {
        String name = normalizeBluetoothName(value);
        if (name == null) return false;
        if (name.equals(bluetoothName(context))) return true;
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putString(NAME_KEY, name).apply();
        Session active = session;
        if (active != null) {
            active.send(SET_NAME, name.getBytes(StandardCharsets.UTF_8));
            Owner owner = sdk;
            if (owner != null && wanted && canUseBle() && active.bleConfigured && !active.bleDraining) {
                active.send(SET_SCAN_RESPONSE, advertisingBytes(owner.usbScanResponse(), false));
            }
        }
        notifyRadio();
        return true;
    }

    public static boolean start(Context context) {
        E01UsbBle bridge = owner(context);
        if (bridge.findDevice() == null) return false;
        MAIN.post(() -> {
            if (bridge.sdk == context && E01CarLinkHandoff.acceptsCarLinkWork()) {
                bridge.wanted = true;
                bridge.startFailed = false;
                bridge.startOrRequest();
            }
        });
        return true;
    }

    public static boolean stopAdvertising(Context context) {
        E01UsbBle bridge = current;
        if (bridge == null || bridge.sdk != context) return false;
        if (bridge.session == null && bridge.findDevice() == null) return false;
        MAIN.post(() -> {
            if (bridge.sdk != context) return;
            bridge.wanted = false;
            if (bridge.session != null) {
                bridge.session.bleConfigured = false;
                if (bridge.canUseBle()) bridge.session.send(0x12, NO_DATA);
            }
        });
        return true;
    }

    private static boolean usesLegacyHotspotReply(Context context, int connectType) {
        E01UsbBle bridge = current;
        return Build.VERSION.SDK_INT <= 22 && connectType == CARWITH_HOTSPOT_TYPE &&
                bridge != null && bridge.sdk == context && bridge.session != null && bridge.canUseBle();
    }

    public static int apReplyPort(Context context, int connectType, int authPort) {
        if (!usesLegacyHotspotReply(context, connectType)) return 0;
        Log.i(TAG, "CarWith hotspot reply auth port=" + authPort);
        return authPort;
    }

    public static int apReplyFrequency(Context context, int connectType, int frequency, int fallbackFrequency) {
        if (Build.VERSION.SDK_INT > 22 || connectType != CARWITH_HOTSPOT_TYPE) return frequency;
        if (E01WifiCompat.legacyApNeedsPreparation(context)) {
            Log.w(TAG, "CarWith hotspot reply skipped because the hotspot is down");
            E01CarLinkHandoff.acceptHotspotReply(context, -1);
            return -1;
        }
        int operatingFrequency = E01WifiCompat.legacyApFrequency(context);
        int confirmed = selectHotspotFrequency(operatingFrequency, frequency, fallbackFrequency);
        if (!E01CarLinkHandoff.acceptHotspotReply(context, confirmed)) {
            Log.w(TAG, "CarWith hotspot reply skipped, frequency=" + confirmed);
            return -1;
        }
        Log.i(TAG, "CarWith hotspot reply frequency=" + confirmed);
        return confirmed;
    }

    static int selectHotspotFrequency(int measured, int sdkFrequency, int fallback) {
        if (measured > 0) return measured;
        if (sdkFrequency >= 2412 && sdkFrequency <= 7125) return sdkFrequency;
        return fallback >= 2412 && fallback <= 7125 ? fallback : -1;
    }

    public static boolean write(Context context, UUID characteristic, byte[] value) {
        E01UsbBle bridge = current;
        if (bridge == null || bridge.sdk != context || bridge.session == null || !bridge.canUseBle()) return false;
        Session active = bridge.session;
        BluetoothGattService service = bridge.service;
        BluetoothGattCharacteristic target = service == null ? null : service.getCharacteristic(characteristic);
        if (value == null || value.length > 1024 || target == null ||
                (target.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0) {
            bridge.record("SDK 返回的 GATT 数据无效");
            return true;
        }
        byte[] copy = value.clone();
        MAIN.post(() -> {
            if (bridge.session == active && bridge.sdk == context && bridge.canUseBle()) active.send(0x11, copy);
        });
        return true;
    }

    public static void disconnect(Context context) {
        E01UsbBle bridge = current;
        if (bridge != null && bridge.sdk == context) {
            MAIN.post(() -> {
                if (bridge.sdk == context && bridge.session != null && bridge.canUseBle()) {
                    bridge.session.send(0x13, NO_DATA);
                }
            });
        }
    }

    public static void cancel(BluetoothGattServer server, BluetoothDevice device) {
        E01UsbBle bridge = current;
        if (server != null) server.cancelConnection(device);
        else if (bridge != null && bridge.sdk instanceof Context) disconnect((Context) bridge.sdk);
    }

    public static void destroy(Context context) {
        MAIN.post(() -> {
            E01UsbBle radio = current;
            if (radio != null && radio.sdk == context) {
                radio.sdk = null;
                radio.wanted = false;
                radio.service = null;
                if (radio.canUseBle()) radio.quietBle();
                radio.closeIfUnused();
            }
        });
    }

    private UsbDevice findDevice() {
        Session active = session;
        if (active != null && manager != null) {
            UsbDevice attached = manager.getDeviceList().get(active.device.getDeviceName());
            if (attached != null) return attached;
        }
        return UsbBluetoothProtocol.findDevice(manager);
    }

    public static boolean isBluetoothDevice(UsbDevice device) {
        return UsbBluetoothProtocol.hciInterface(device) != null;
    }

    void listen(RadioListener listener) {
        radioListener = listener;
    }

    void prepare() {
        prepare(true);
    }

    void prepare(boolean allowUsbPrompt) {
        this.allowUsbPrompt = allowUsbPrompt;
        prepared = true;
        startOrRequest();
    }

    void unprepare() {
        prepared = false;
        closeIfUnused();
    }

    private void closeIfUnused() {
        if (!prepared && !wanted && session != null) {
            retire(session, "USB 蓝牙已停止");
        }
    }

    private boolean canUseBle() {
        return !E01CarLinkHandoff.isStopping();
    }

    static boolean carLinkBleIdle() {
        E01UsbBle radio = current;
        return radio == null || (radio.bleIdle && radio.retiring == null);
    }

    static boolean closeForExit(boolean timedOut) {
        E01UsbBle radio = current;
        if (radio == null) return true;
        radio.wanted = false;
        radio.retryAfterClose = false;
        radio.unprepare();
        Session closing = retiring;
        if (closing == null) return true;
        if (timedOut) closing.process.destroy();
        return false;
    }

    void quiesceCarLink() {
        wanted = false;
        if (session != null && !bleIdle && !session.bleDraining) quietBle();
    }

    void recoverController() {
        if (session == null) return;
        retryAfterClose = prepared || wanted;
        retire(session, "正在重新初始化 USB 蓝牙");
    }

    private void quietBle() {
        Session active = session;
        if (active == null) return;
        bleIdle = false;
        active.bleConfigured = false;
        active.bleDraining = true;
        if (active.send(0x16, NO_DATA)) MAIN.postDelayed(() -> {
            if (session == active && active.bleDraining) recoverController();
        }, 4_500);
    }

    String controllerAddress() {
        Session active = session;
        return active == null ? null : active.address;
    }

    boolean readyForStandby() {
        return controllerAddress() != null || findDevice() == null;
    }

    void notifyRadio() {
        E01CarLinkHandoff.radioChanged();
        if (radioListener != null) radioListener.changed();
    }

    private void startOrRequest() {
        if (E01ProjectionBoot.exiting()) return;
        UsbDevice device = findDevice();
        if (device == null || startFailed || (!prepared && !wanted)) return;
        if (retiring != null) {
            retryAfterClose = true;
            return;
        }
        if (!manager.hasPermission(device)) {
            if (!allowUsbPrompt) return;
            if (device.getDeviceName().equals(permissionPending) || device.getDeviceName().equals(permissionDenied)) return;
            permissionPending = device.getDeviceName();
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
            PendingIntent permission = PendingIntent.getBroadcast(context, 211,
                    new Intent(PERMISSION).setPackage(context.getPackageName()), flags);
            record("等待 USB 授权，请允许 MiAuto 访问适配器");
            manager.requestPermission(device, permission);
            return;
        }
        try {
            if (session != null && !session.device.getDeviceName().equals(device.getDeviceName())) {
                retryAfterClose = true;
                retire(session, "正在切换 USB 蓝牙适配器");
                return;
            }
            if (session == null) {
                session = new Session(device);
                session.start();
                session.send(SET_NAME, bluetoothName(context).getBytes(StandardCharsets.UTF_8));
                session.send(0x15, NO_DATA);
            }
            Owner owner = sdk;
            if (wanted && owner != null && canUseBle() && !session.bleConfigured && !session.bleDraining) {
                service = owner.usbGattService();
                owner.usbResetState();
                byte[] config = configuration(service, owner.usbAdvertisement(), owner.usbScanResponse());
                session.bleConfigured = true;
                bleIdle = false;
                session.send(0x10, config);
            }
        } catch (Exception error) {
            startFailed = true;
            if (session != null) retire(session, "USB 蓝牙启动失败 " + error.getMessage());
            else record("USB 蓝牙启动失败 " + error.getMessage());
            if (sdk != null && canUseBle()) sdk.usbResult(false);
            notifyRadio();
        }
    }

    private void retire(Session active, String message) {
        session = null;
        active.close();
        bleIdle = true;
        record(message);
        notifyRadio();
    }

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context ignored, Intent intent) {
            UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if (!isBluetoothDevice(device)) return;
            if (PERMISSION.equals(intent.getAction())) {
                if (!device.getDeviceName().equals(permissionPending)) return;
                permissionPending = null;
                if (manager.hasPermission(device)) startOrRequest();
                else {
                    permissionDenied = device.getDeviceName();
                    record("USB 授权被拒绝，可在 USB 蓝牙状态页重试");
                    if (sdk != null && canUseBle()) sdk.usbResult(false);
                }
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(intent.getAction())) {
                if (device.getDeviceName().equals(permissionPending)) permissionPending = null;
                if (device.getDeviceName().equals(permissionDenied)) permissionDenied = null;
                if (session != null && session.device.getDeviceName().equals(device.getDeviceName())) {
                    retire(session, "USB 蓝牙适配器已拔出");
                    if (sdk != null && canUseBle()) sdk.usbResult(false);
                    retryAfterClose = true;
                }
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())) {
                permissionDenied = null;
                startFailed = false;
                startOrRequest();
            }
            notifyRadio();
        }
    };

    private void record(String message) {
        status = message;
        Log.i(TAG, message);
    }

    static byte[] configuration(BluetoothGattService service, AdvertiseData advertisement, AdvertiseData response) {
        BluetoothGattCharacteristic client = null, server = null;
        for (BluetoothGattCharacteristic characteristic : service.getCharacteristics()) {
            if ((characteristic.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) client = characteristic;
            if ((characteristic.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) server = characteristic;
        }
        if (client == null || server == null || service.getCharacteristics().size() != 2) {
            throw new IllegalArgumentException("CarWith GATT 服务结构不匹配");
        }
        byte[] adv = advertisingBytes(advertisement, true);
        byte[] scan = advertisingBytes(response, false);
        ByteBuffer buffer = ByteBuffer.allocate(50 + adv.length + scan.length);
        buffer.put((byte) adv.length).put((byte) scan.length);
        for (UUID uuid : new UUID[]{service.getUuid(), client.getUuid(), server.getUuid()}) {
            buffer.putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits());
        }
        return buffer.put(adv).put(scan).array();
    }

    static byte[] advertisingBytes(AdvertiseData data, boolean flags) {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        if (flags) field(result, 0x01, new byte[]{0x06});
        if (data.getIncludeDeviceName() || data.getIncludeTxPowerLevel()) {
            throw new IllegalArgumentException("不支持自动插入名称或发射功率");
        }
        if (data.getServiceUuids() != null) {
            ByteArrayOutputStream shortIds = new ByteArrayOutputStream();
            ByteArrayOutputStream fullIds = new ByteArrayOutputStream();
            for (ParcelUuid parcel : data.getServiceUuids()) {
                UUID uuid = parcel.getUuid();
                if (isShortUuid(uuid)) {
                    int id = (int) (uuid.getMostSignificantBits() >>> 32);
                    shortIds.write(id & 255);
                    shortIds.write(id >>> 8);
                } else {
                    byte[] value = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                            .putLong(uuid.getLeastSignificantBits()).putLong(uuid.getMostSignificantBits()).array();
                    fullIds.write(value, 0, value.length);
                }
            }
            if (shortIds.size() != 0) field(result, 0x03, shortIds.toByteArray());
            if (fullIds.size() != 0) field(result, 0x07, fullIds.toByteArray());
        }
        for (Map.Entry<ParcelUuid, byte[]> entry : data.getServiceData().entrySet()) {
            UUID uuid = entry.getKey().getUuid();
            boolean shortUuid = isShortUuid(uuid);
            ByteBuffer bytes = ByteBuffer.allocate((shortUuid ? 2 : 16) + entry.getValue().length)
                    .order(ByteOrder.LITTLE_ENDIAN);
            if (shortUuid) bytes.putShort((short)(uuid.getMostSignificantBits() >>> 32));
            else bytes.putLong(uuid.getLeastSignificantBits()).putLong(uuid.getMostSignificantBits());
            field(result, shortUuid ? 0x16 : 0x21, bytes.put(entry.getValue()).array());
        }
        SparseArray<byte[]> manufacturers = data.getManufacturerSpecificData();
        for (int i = 0; i < manufacturers.size(); i++) {
            byte[] bytes = ByteBuffer.allocate(2 + manufacturers.valueAt(i).length).order(ByteOrder.LITTLE_ENDIAN)
                    .putShort((short)manufacturers.keyAt(i)).put(manufacturers.valueAt(i)).array();
            field(result, 0xff, bytes);
        }
        if (result.size() > 31) throw new IllegalArgumentException("BLE 广播超过 31 字节");
        return result.toByteArray();
    }

    private static boolean isShortUuid(UUID uuid) {
        return (uuid.getMostSignificantBits() & 0xffff0000ffffffffL) == 0x1000L
                && uuid.getLeastSignificantBits() == 0x800000805f9b34fbL;
    }

    private static void field(ByteArrayOutputStream output, int type, byte[] value) {
        if (value.length > 29) throw new IllegalArgumentException("BLE 广播字段过长");
        output.write(value.length + 1);
        output.write(type);
        output.write(value, 0, value.length);
    }

    private final class Session {
        final UsbDevice device;
        final UsbInterface face;
        final UsbDeviceConnection usb;
        final UsbRequest eventRequest = new UsbRequest();
        final UsbRequest aclRequest = new UsbRequest();
        final AtomicBoolean finished = new AtomicBoolean();
        final AtomicBoolean failurePending = new AtomicBoolean();
        final Process process;
        final OutputStream commands;
        final UsbCommandWriter writer;
        final UsbEndpoint output;
        volatile long writingSince;
        final Runnable writeTimeout = () -> {
            long started = writingSince;
            if (started != 0 && SystemClock.uptimeMillis() - started >= 2_000) {
                failed("USB 蓝牙数据通道写入超时");
            }
        };
        int requestId;
        String hostStatus;
        String address;
        boolean bleConfigured, bleDraining;

        Session(UsbDevice device) throws IOException {
            this.device = device;
            face = UsbBluetoothProtocol.hciInterface(device);
            usb = manager.openDevice(device);
            if (usb == null) throw new IOException("无法打开 USB 设备");
            Process child = null;
            try {
                if (!usb.claimInterface(face, true)) throw new IOException("无法占用 USB HCI 接口");
                UsbEndpoint event = null, acl = null, out = null;
                for (int i = 0; i < face.getEndpointCount(); i++) {
                    UsbEndpoint endpoint = face.getEndpoint(i);
                    if (endpoint.getType() == UsbConstants.USB_ENDPOINT_XFER_INT && endpoint.getDirection() == UsbConstants.USB_DIR_IN) event = endpoint;
                    if (endpoint.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                        if (endpoint.getDirection() == UsbConstants.USB_DIR_IN) acl = endpoint;
                        else out = endpoint;
                    }
                }
                output = out;
                if (!eventRequest.initialize(usb, event) || !aclRequest.initialize(usb, acl)) throw new IOException("无法初始化 USB 接收请求");
                File executable = new File(context.getApplicationInfo().nativeLibraryDir, "libmiauto_usb_ble.so");
                child = new ProcessBuilder(executable.getAbsolutePath()).start();
                process = child;
                commands = child.getOutputStream();
                writer = new UsbCommandWriter(64, this::writeFrame,
                        () -> failed("USB 蓝牙数据通道已关闭"));
            } catch (Exception error) {
                if (child != null) child.destroy();
                eventRequest.close();
                aclRequest.close();
                usb.releaseInterface(face);
                usb.close();
                throw new IOException(error.getMessage(), error);
            }
        }

        void start() {
            record(String.format(Locale.US, "正在初始化 USB 蓝牙控制器 %04X:%04X",
                    device.getVendorId(), device.getProductId()));
            writer.start();
            new Thread(this::receiveUsb, "MiAuto USB HCI input").start();
            new Thread(this::receiveNative, "MiAuto USB BLE host").start();
            new Thread(() -> {
                try (BufferedReader errors = new BufferedReader(new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = errors.readLine()) != null) Log.w(TAG, "BLE host " + line);
                } catch (IOException ignored) {
                    // Closing the controller closes its diagnostics pipe.
                }
            }, "MiAuto USB BLE diagnostics").start();
        }

        boolean send(int type, byte[] bytes) {
            if (finished.get() || failurePending.get()) return false;
            if (writer.offer(type, bytes)) return true;
            failed("USB 蓝牙数据通道队列已满");
            return false;
        }

        void writeFrame(int type, byte[] bytes) throws IOException {
            if (finished.get()) return;
            writingSince = SystemClock.uptimeMillis();
            MAIN.postAtTime(writeTimeout, writingSince + 2_000);
            try {
                UsbCommandWriter.writeFrame(commands, type, bytes);
            } finally {
                writingSince = 0;
                MAIN.removeCallbacks(writeTimeout);
            }
        }

        void receiveUsb() {
            ByteBuffer event = ByteBuffer.allocateDirect(260), acl = ByteBuffer.allocateDirect(1028);
            UsbFrames events = new UsbFrames(4), acls = new UsbFrames(2);
            eventRequest.setClientData(event);
            aclRequest.setClientData(acl);
            try {
                if (!eventRequest.queue(event, event.capacity()) || !aclRequest.queue(acl, acl.capacity())) throw new IOException("USB 接收排队失败");
                while (!finished.get()) {
                    UsbRequest received = usb.requestWait();
                    if (received == null) throw new IOException("USB 适配器接收失败");
                    ByteBuffer data = (ByteBuffer)received.getClientData();
                    int size = data.position();
                    byte[] block = new byte[size];
                    data.flip();
                    data.get(block);
                    UsbFrames decoder = received == eventRequest ? events : acls;
                    decoder.accept(block, packet -> send(decoder.type, packet));
                    data.clear();
                    if (!finished.get() && !received.queue(data, data.capacity())) throw new IOException("USB 接收重新排队失败");
                }
            } catch (Exception error) {
                if (!finished.get()) failed(error.getMessage());
            }
        }

        void receiveNative() {
            try (DataInputStream input = new DataInputStream(process.getInputStream())) {
                while (!finished.get()) {
                    int type = input.readUnsignedByte();
                    int length = input.readUnsignedByte() | input.readUnsignedByte() << 8;
                    if (length > 2048) throw new IOException("USB 蓝牙主机返回的帧过长");
                    byte[] payload = new byte[length];
                    input.readFully(payload);
                    if (finished.get()) break;
                    if (type == 1 || type == 2) {
                        int sent = type == 1
                            ? usb.controlTransfer(0x20, 0, 0, 0, payload, length, 1500)
                            : usb.bulkTransfer(output, payload, length, 1500);
                        if (sent != length) throw new IOException("USB HCI 发送失败");
                    } else MAIN.post(() -> nativeEvent(type, payload));
                }
            } catch (Exception error) {
                if (!finished.get()) failed(error instanceof EOFException ? "USB 蓝牙主机已结束" : error.getMessage());
            }
        }

        void nativeEvent(int type, byte[] bytes) {
            if (session != this || finished.get()) return;
            if (type == 0x85 && bytes.length == 7) {
                address = formatAddress(bytes, 1);
                notifyRadio();
                return;
            }
            if (type == 0x86) {
                bleIdle = true;
                bleDraining = false;
                notifyRadio();
                if (wanted) startOrRequest();
                return;
            }
            try {
                if (type == 0x80) {
                    hostStatus = new String(bytes, StandardCharsets.UTF_8);
                    record(hostStatus);
                    notifyRadio();
                    return;
                }
                Owner sdk = E01UsbBle.this.sdk;
                if (sdk == null || !canUseBle()) return;
                if (type == 0x87) {
                    bleConfigured = false;
                    sdk.usbResult(false);
                } else if (type == 0x81) {
                    record("USB BLE 广播已开启，等待手机 CarWith 连接");
                    sdk.usbResult(true);
                } else if ((type == 0x82 || type == 0x84) && bytes.length == 6) {
                    BluetoothDevice peer = remoteDevice(bytes);
                    sdk.usbGattCallback().onConnectionStateChange(peer, 0, type == 0x82 ? 2 : 0);
                    record(type == 0x82 ? "手机已连接 USB GATT" : "手机已断开 USB GATT");
                } else if (type == 0x83 && bytes.length > 6 && service != null) {
                    BluetoothDevice peer = remoteDevice(bytes);
                    BluetoothGattCharacteristic client = null;
                    for (BluetoothGattCharacteristic characteristic : service.getCharacteristics()) {
                        if ((characteristic.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) client = characteristic;
                    }
                    sdk.usbGattCallback().onCharacteristicWriteRequest(peer, ++requestId, client, false, false, 0,
                            Arrays.copyOfRange(bytes, 6, bytes.length));
                    record("已把手机连接信息交给 CarWith SDK");
                }
            } catch (RuntimeException error) {
                failed("CarWith USB 回调异常 " + error.getClass().getSimpleName());
            }
        }

        BluetoothDevice remoteDevice(byte[] bytes) {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) throw new IllegalStateException("系统没有 BluetoothDevice 服务");
            return adapter.getRemoteDevice(formatAddress(bytes, 0));
        }

        void failed(String message) {
            if (!failurePending.compareAndSet(false, true)) return;
            MAIN.post(() -> {
                if (session != this || finished.get()) return;
                startFailed = true;
                boolean reportBle = sdk != null && canUseBle();
                retire(this, message + (hostStatus == null ? "" : "\n" + hostStatus));
                if (reportBle) sdk.usbResult(false);
            });
        }

        void close() {
            if (!finished.compareAndSet(false, true)) return;
            retiring = this;
            writer.stop();
            new Thread(() -> {
                try {
                    eventRequest.cancel();
                    aclRequest.cancel();
                    usb.controlTransfer(0x20, 0, 0, 0, new byte[]{3, 12, 0}, 3, 500);
                    usb.releaseInterface(face);
                } catch (RuntimeException error) {
                    Log.w(TAG, "USB close " + error.getClass().getSimpleName());
                } finally {
                    process.destroy();
                    try { commands.close(); } catch (IOException ignored) {}
                    usb.close();
                    eventRequest.close();
                    aclRequest.close();
                    MAIN.post(() -> {
                        if (retiring == this) retiring = null;
                        notifyRadio();
                        if (current != null && current.retryAfterClose) {
                            current.retryAfterClose = false;
                            current.startOrRequest();
                        }
                    });
                }
            }, "MiAuto USB BLE close").start();
        }
    }

    static String formatAddress(byte[] bytes, int offset) {
        return String.format(Locale.US, "%02X:%02X:%02X:%02X:%02X:%02X",
                bytes[offset] & 255, bytes[offset + 1] & 255, bytes[offset + 2] & 255,
                bytes[offset + 3] & 255, bytes[offset + 4] & 255, bytes[offset + 5] & 255);
    }

    public static String diagnosticLine() {
        return "\nUSB 蓝牙状态 " + status;
    }

    public static final class Diagnostics extends Activity {
        private final Handler handler = new Handler(Looper.getMainLooper());
        private TextView output;
        private String displayed = "";
        private final Runnable refresh = new Runnable() {
            @Override public void run() {
                String text = E01CarLinkDiagnostics.summary() + "\n\n外置 USB 蓝牙\n"
                        + "插入蓝牙适配器后启动 MiAuto，并允许 USB 访问。\n" + status
                        + "\n\n已连接的 USB 设备\n";
                UsbManager usb = (UsbManager)getSystemService(USB_SERVICE);
                if (usb != null) for (UsbDevice device : usb.getDeviceList().values()) {
                    text += String.format(Locale.US, "%04X:%04X  %s\n",device.getVendorId(),device.getProductId(),
                            !isBluetoothDevice(device) ? "未发现完整 HCI 接口" : "HCI 接口可用");
                }
                if (!text.equals(displayed)) {
                    output.setText(text);
                    displayed = text;
                }
                handler.postDelayed(this, 750);
            }
        };

        @Override public void onCreate(Bundle bundle) {
            super.onCreate(bundle);
            LinearLayout screen = new LinearLayout(this);
            screen.setOrientation(LinearLayout.VERTICAL);
            int inset = E01CarLinkSettings.dimension(this, "e01_diplay_page_inset");
            screen.setPadding(inset, inset, inset, inset);
            output = new TextView(this);
            output.setTextSize(18);
            output.setTextColor(E01CarLinkSettings.color(this, "da_text"));
            output.setTextIsSelectable(true);
            screen.addView(output);
            Button retry = new Button(this);
            E01CarLinkSettings.styleButton(retry, "da_button_surface");
            retry.setText("重新检测 USB 蓝牙");
            retry.setOnClickListener(view -> {
                if (current == null) {
                    status = "请重新打开 MiAuto";
                } else {
                    current.permissionDenied = null;
                    current.startFailed = false;
                    current.startOrRequest();
                }
            });
            screen.addView(retry);
            ScrollView scroll = new ScrollView(this);
            scroll.setFillViewport(true);
            scroll.setBackgroundColor(E01CarLinkSettings.color(this, "da_background"));
            scroll.addView(screen);
            setContentView(scroll);
        }
        @Override public void onResume() {
            super.onResume();
            handler.post(refresh);
        }
        @Override public void onPause() {
            handler.removeCallbacks(refresh);
            super.onPause();
        }
    }
}
