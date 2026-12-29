package com.jamlee.ds4ipad;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import com.jamlee.ds4ipad.core.JoyCon2;
import com.jamlee.ds4ipad.core.PadKind;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Reads one Joy-Con 2 or Switch 2 Pro over BLE and feeds it into a {@link PadBus} slot.
 *
 * <p>Android has no driver for these pads: they pair with a Nintendo-private handshake and answer
 * with a packed report, so they never appear as an InputDevice and never produce a KeyEvent. This
 * client is the only path from such a pad to the wire: connect, subscribe, ask for the stick
 * calibration, then decode every notification into the slot's state — the existing send loop takes
 * it from there, so ports, mapping tables and the HUD all work unchanged.
 *
 * <p><b>Not verified on hardware.</b> The report offsets come from public reverse engineering, and
 * the first real pad may disagree with them. Every rejection is logged with the raw bytes and the
 * report id, so a mismatch is read off the log instead of guessed at.
 */
public final class JoyCon2Ble {

    /** Status lines for the screen that started the connection. Called on the main thread. */
    public interface Status {
        void line(String text);
    }

    private static final UUID U_INPUT = UUID.fromString(JoyCon2.UUID_INPUT);
    private static final UUID U_CMD = UUID.fromString(JoyCon2.UUID_CMD);
    private static final UUID U_RESP = UUID.fromString(JoyCon2.UUID_RESP);
    private static final UUID U_CCCD = UUID.fromString(JoyCon2.UUID_CCCD);
    private final UUID uModel;

    /* what the outstanding memory read is for */
    private static final int WANT_NONE = 0;
    private static final int WANT_CAL1_USER = 1;
    private static final int WANT_CAL1_FACTORY = 2;
    private static final int WANT_CAL2_USER = 3;
    private static final int WANT_CAL2_FACTORY = 4;

    private final Context ctx;
    private final PadBus bus;
    private final Status status;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final BluetoothDevice dev;
    private final String key;
    private final int pid;
    private final String name;

    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic cmd, resp, input, inputModel;
    private final List<BluetoothGattCharacteristic> pendingListen = new ArrayList<>();
    private int listenStep = 0;
    private HardwarePad.Slot slot;

    private int seq = 0;
    private int want = WANT_NONE;
    private JoyCon2.Cal cal1, cal2;
    private boolean homeWas;
    private boolean sawReport;
    private boolean sawUnknown;
    private boolean closed;

    public JoyCon2Ble(Context ctx, BluetoothDevice dev, int pid, Status status) {
        this.ctx = ctx.getApplicationContext();
        this.bus = PadBus.get();
        this.dev = dev;
        this.pid = pid;
        this.uModel = UUID.fromString(JoyCon2.inputUuid(pid));
        this.name = JoyCon2.name(pid);
        this.key = "ble:" + dev.getAddress();
        this.status = status;
    }

    /** Stable identity of this pad, also the key its port and mapping table are stored under. */
    public String key() { return key; }

    public void connect() {
        say(L.s("连接中", "Connecting") + " " + name);
        slot = bus.attachBle(key, name, JoyCon2.family(pid));
        if (slot == null) {
            say(L.s("四个位置都占满了", "All four slots are taken"));
            return;
        }
        if (Build.VERSION.SDK_INT >= 23) {
            gatt = dev.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE);
        } else {
            gatt = dev.connectGatt(ctx, false, cb);
        }
        if (gatt == null) {
            say(L.s("打不开这个手柄", "Cannot open this pad"));
            bus.detachBle(slot);
            slot = null;
        }
    }

    public void close() {
        closed = true;
        if (gatt != null) {
            try { gatt.disconnect(); } catch (Throwable ignored) { }
            try { gatt.close(); } catch (Throwable ignored) { }
            gatt = null;
        }
        if (slot != null) bus.detachBle(slot);
        slot = null;
    }

    private void say(final String s) {
        android.util.Log.i("DSiPad", "ble " + key + " " + s);
        if (status == null) return;
        ui.post(new Runnable() {
            public void run() { status.line(s); }
        });
    }

    private final BluetoothGattCallback cb = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int st, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                say(L.s("已连接，找服务", "Connected, discovering"));
                g.discoverServices();
            } else {
                say(L.s("断开了", "Disconnected") + " (" + st + ")");
                /* One shot: a dropped pad must not leave a slot on the board that nothing feeds. */
                if (!closed) {
                    close();
                    closed = true;
                }
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int st) {
            if (st != BluetoothGatt.GATT_SUCCESS) {
                say(L.s("服务没读出来", "Service discovery failed") + " (" + st + ")");
                return;
            }
            cmd = charOf(g, U_CMD);
            resp = charOf(g, U_RESP);
            if (cmd == null || resp == null) {
                say(L.s("这不是二代手柄，或者资料对不上", "Not a second-generation pad"));
                return;
            }
            input = charOf(g, U_INPUT);
            inputModel = uModel.equals(U_INPUT) ? input : charOf(g, uModel);
            pendingListen.add(resp);
            if (input != null) pendingListen.add(input);
            if (inputModel != null && inputModel != input) pendingListen.add(inputModel);
            if (pendingListen.size() == 1) {
                say(L.s("这不是二代手柄，或者资料对不上", "Not a second-generation pad"));
                return;
            }
            listen(g, pendingListen.get(0));
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int st) {
            if (st != BluetoothGatt.GATT_SUCCESS) {
                say(L.s("通知开关没写进去", "Subscribe failed") + " (" + st + ")");
                return;
            }
            /* Subscriptions go in one at a time: the stack allows one outstanding operation, so each
               next characteristic waits for the acknowledgement of the previous one. */
            listenStep++;
            if (listenStep < pendingListen.size()) {
                listen(g, pendingListen.get(listenStep));
                return;
            }
            begin();
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int st) {
            if (st != BluetoothGatt.GATT_SUCCESS) {
                say(L.s("命令没写进去", "Command write failed") + " (" + st + ")");
            }
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            byte[] v = c.getValue();
            if (v == null || v.length == 0) return;
            /* Compare the uuid, not the instance: a stack is free to hand back a fresh object, and
               then an identity test would silently route every report past the decoder. */
            UUID u = c.getUuid();
            if (U_RESP.equals(u)) {
                onReply(v);
            } else if (!uModel.equals(U_INPUT) && uModel.equals(u)) {
                onModel(v);
            } else {
                onReport(v);
            }
        }
    };

    private static BluetoothGattCharacteristic charOf(BluetoothGatt g, UUID u) {
        android.bluetooth.BluetoothGattService s = g.getService(u);
        if (s != null) return s.getCharacteristic(u);
        for (android.bluetooth.BluetoothGattService svc : g.getServices()) {
            BluetoothGattCharacteristic ch = svc.getCharacteristic(u);
            if (ch != null) return ch;
        }
        return null;
    }

    private void listen(BluetoothGatt g, BluetoothGattCharacteristic ch) {
        g.setCharacteristicNotification(ch, true);
        BluetoothGattDescriptor d = ch.getDescriptor(U_CCCD);
        if (d == null) {
            say(L.s("这条特征没有通知开关", "No notification descriptor"));
            return;
        }
        d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
        g.writeDescriptor(d);
    }

    /* ---------------- calibration ---------------- */

    private void write(byte[] f) {
        if (gatt == null || cmd == null) return;
        if (Build.VERSION.SDK_INT >= 33) {
            gatt.writeCharacteristic(cmd, f, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
        } else {
            cmd.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
            cmd.setValue(f);
            gatt.writeCharacteristic(cmd);
        }
    }

    private void ask(int address, int length, int what) {
        if (gatt == null || cmd == null) return;
        want = what;
        seq = (seq + 1) & 0xff;
        write(JoyCon2.readMemory(seq, address, length));
    }

    /**
     * A feature request, sent and forgotten.
     *
     * <p>Only a calibration read keeps a {@code want}, so a reply to one of these is dropped by
     * sequence — it carries no data a decode could use.
     */
    private void feature(int sub) {
        if (gatt == null || cmd == null) return;
        seq = (seq + 1) & 0xff;
        write(JoyCon2.feature(seq, sub));
    }

    /**
     * Both subscriptions are in. Ask the pad to start reporting before reading the sticks: the
     * report mode is what turns a subscribed characteristic into a stream of 0x05 frames, and
     * without it a silent pad looks exactly like a broken one.
     */
    private void begin() {
        say(L.s("已订阅，开启上报", "Subscribed, enabling reports"));
        feature(JoyCon2.SUB_MLX_INIT);
        feature(JoyCon2.SUB_MLX_ENABLE);
        askCal1();
    }

    private void askCal1() {
        ask(JoyCon2.SPI_CAL1_USER, JoyCon2.CAL_LEN, WANT_CAL1_USER);
    }

    private void askCal2() {
        ask(JoyCon2.SPI_CAL2_USER, JoyCon2.CAL_LEN, WANT_CAL2_USER);
    }

    private void onReply(byte[] v) {
        /* A reply nobody is waiting for must not be decoded against the last address: that would
           clear a calibration already read. */
        if (want == WANT_NONE) return;
        if (!JoyCon2.replyOk(v, seq)) return;
        int addr = want == WANT_CAL1_USER || want == WANT_CAL1_FACTORY
                ? (want == WANT_CAL1_USER ? JoyCon2.SPI_CAL1_USER : JoyCon2.SPI_CAL1_FACTORY)
                : (want == WANT_CAL2_USER ? JoyCon2.SPI_CAL2_USER : JoyCon2.SPI_CAL2_FACTORY);
        byte[] d = JoyCon2.replyData(v, addr, JoyCon2.CAL_LEN);
        JoyCon2.Cal cal = d == null ? null : JoyCon2.Cal.parse(d, 0);
        int was = want;
        want = WANT_NONE;
        switch (was) {
            case WANT_CAL1_USER:
                if (cal != null) {
                    cal1 = cal;
                    say(L.s("摇杆校准读到了", "Stick calibration read"));
                    if (JoyCon2.lanes(pid) == JoyCon2.LANE_BOTH) askCal2();
                } else {
                    ask(JoyCon2.SPI_CAL1_FACTORY, JoyCon2.CAL_LEN, WANT_CAL1_FACTORY);
                }
                return;
            case WANT_CAL1_FACTORY:
                cal1 = cal;
                say(L.s("用出厂校准", "Using factory calibration"));
                if (JoyCon2.lanes(pid) == JoyCon2.LANE_BOTH) askCal2();
                return;
            case WANT_CAL2_USER:
                if (cal != null) {
                    cal2 = cal;
                } else {
                    ask(JoyCon2.SPI_CAL2_FACTORY, JoyCon2.CAL_LEN, WANT_CAL2_FACTORY);
                    return;
                }
                say(L.s("右摇杆校准读到了", "Right stick calibration read"));
                return;
            default:
                cal2 = cal;
                return;
        }
    }

    /* ---------------- reports ---------------- */

    private void onReport(byte[] v) {
        int id = v[0] & 0xff;
        /* The common report carries its id as the first byte; model frames arrive on their own
           characteristic and are handled by onModel. */
        if (!JoyCon2.acceptsReport(id)) {
            unknown(v, Integer.toHexString(id));
            return;
        }
        JoyCon2.Frame f = JoyCon2.common(v, 1, JoyCon2.lanes(pid), cal1, cal2);
        if (f == null) {
            unknown(v, "short " + v.length);
            return;
        }
        dispatch(f);
    }

    private void onModel(byte[] v) {
        JoyCon2.Frame f = JoyCon2.model(pid, v, 0, cal1, cal2);
        if (f == null) {
            unknown(v, "short " + v.length);
            return;
        }
        dispatch(f);
    }

    private void dispatch(JoyCon2.Frame f) {
        if (!sawReport) {
            sawReport = true;
            say(L.s("开始接收按键", "Receiving input"));
        }
        if (slot == null) return;
        bus.frameBle(slot, f.bits, f.hatX, f.hatY, f.lx, f.ly, f.rx, f.ry);
        /* HOME goes the same way a PS/Xbox key does: an edge, not a bit. Holding it must not
           toggle the iPad's chooser sixty times a second. */
        if (f.home && !homeWas) bus.sendMode();
        homeWas = f.home;
    }

    private void unknown(byte[] v, String what) {
        if (!sawUnknown) {
            sawUnknown = true;
            say(L.s("收到未知上报 ", "Unknown report ") + what + " " + hex(v, 24));
        }
    }

    private static String hex(byte[] v, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < v.length && i < n; i++) {
            sb.append(String.format("%02x", v[i] & 0xff));
        }
        return sb.toString();
    }
}