package com.easyconnect.pcserver.input;

import java.util.EnumSet;

import static com.easyconnect.pcserver.input.UinputDevice.EV_ABS;
import static com.easyconnect.pcserver.input.UinputDevice.EV_KEY;
import static com.easyconnect.pcserver.input.UinputDevice.UI_SET_EVBIT;
import static com.easyconnect.pcserver.input.UinputDevice.UI_SET_KEYBIT;

/**
 * A virtual gamepad on {@code /dev/uinput}.
 *
 * <p>It presents itself with the USB ids, button codes and axis ranges of an
 * Xbox 360 pad, because that is the layout games, SDL and Steam Input recognise
 * without any per-device configuration. Phone layouts that are drawn like other
 * pads (e.g. PS3) map onto it by button position.
 */
final class UinputGamepad implements AutoCloseable {

    /** Wire names of the buttons. D-pad entries are reported as a hat switch. */
    enum Button {
        A(0x130), B(0x131), X(0x133), Y(0x134),
        LB(0x136), RB(0x137),
        BACK(0x13a), START(0x13b), GUIDE(0x13c),
        L3(0x13d), R3(0x13e),
        DPAD_UP(-1), DPAD_DOWN(-1), DPAD_LEFT(-1), DPAD_RIGHT(-1);

        final int code;

        Button(int code) {
            this.code = code;
        }

        static Button fromWire(String name) {
            for (Button b : values()) {
                if (b.name().equals(name)) {
                    return b;
                }
            }
            return null;
        }
    }

    private static final int ABS_X = 0, ABS_Y = 1, ABS_Z = 2;
    private static final int ABS_RX = 3, ABS_RY = 4, ABS_RZ = 5;
    private static final int ABS_HAT0X = 16, ABS_HAT0Y = 17;

    static final int STICK_MAX = 32767;
    static final int TRIGGER_MAX = 255;

    private final UinputDevice device;
    private final EnumSet<Button> dpad = EnumSet.noneOf(Button.class);

    UinputGamepad() throws Throwable {
        device = new UinputDevice();
        try {
            device.enable(UI_SET_EVBIT, EV_KEY);
            for (Button b : Button.values()) {
                if (b.code >= 0) {
                    device.enable(UI_SET_KEYBIT, b.code);
                }
            }
            device.enable(UI_SET_EVBIT, EV_ABS);
            for (int axis : new int[] {ABS_X, ABS_Y, ABS_RX, ABS_RY}) {
                device.enableAxis(axis, -32768, STICK_MAX, 16, 128);
            }
            device.enableAxis(ABS_Z, 0, TRIGGER_MAX, 0, 0);
            device.enableAxis(ABS_RZ, 0, TRIGGER_MAX, 0, 0);
            device.enableAxis(ABS_HAT0X, -1, 1, 0, 0);
            device.enableAxis(ABS_HAT0Y, -1, 1, 0, 0);
            device.create("PC Remote Gamepad", 0x045e, 0x028e, 0x0110);
        } catch (Throwable t) {
            device.close();
            throw t;
        }
    }

    synchronized void button(Button b, boolean down) {
        if (b.code >= 0) {
            device.emit(EV_KEY, b.code, down ? 1 : 0);
        } else {
            if (down) {
                dpad.add(b);
            } else {
                dpad.remove(b);
            }
            device.emit(EV_ABS, ABS_HAT0X, axis(Button.DPAD_LEFT, Button.DPAD_RIGHT));
            device.emit(EV_ABS, ABS_HAT0Y, axis(Button.DPAD_UP, Button.DPAD_DOWN));
        }
        device.sync();
    }

    /** x/y in -32767..32767; positive y is down (the evdev convention). */
    synchronized void stick(boolean right, int x, int y) {
        device.emit(EV_ABS, right ? ABS_RX : ABS_X, x);
        device.emit(EV_ABS, right ? ABS_RY : ABS_Y, y);
        device.sync();
    }

    /** value in 0..255. */
    synchronized void trigger(boolean right, int value) {
        device.emit(EV_ABS, right ? ABS_RZ : ABS_Z, value);
        device.sync();
    }

    private int axis(Button negative, Button positive) {
        return (dpad.contains(positive) ? 1 : 0) - (dpad.contains(negative) ? 1 : 0);
    }

    @Override
    public synchronized void close() {
        device.close();
    }
}
