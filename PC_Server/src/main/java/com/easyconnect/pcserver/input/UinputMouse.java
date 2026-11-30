package com.easyconnect.pcserver.input;

import java.nio.file.Files;
import java.nio.file.Path;

import static com.easyconnect.pcserver.input.UinputDevice.EV_KEY;
import static com.easyconnect.pcserver.input.UinputDevice.EV_REL;
import static com.easyconnect.pcserver.input.UinputDevice.UI_SET_EVBIT;
import static com.easyconnect.pcserver.input.UinputDevice.UI_SET_KEYBIT;
import static com.easyconnect.pcserver.input.UinputDevice.UI_SET_RELBIT;

/**
 * The virtual mouse + keyboard, backed by the Linux kernel {@code /dev/uinput}
 * device (see {@link UinputDevice}).
 *
 * <p>Under Wayland (KWin, Mutter, wlroots) {@link java.awt.Robot#mouseMove} only
 * warps the logical X11/XWayland pointer — the compositor ignores it for the
 * <em>visible</em> cursor. Injecting relative motion through uinput instead looks
 * like a real hardware mouse, so the compositor moves the on-screen cursor.
 */
public final class UinputMouse implements AutoCloseable {

    private static final int REL_X = 0, REL_Y = 1, REL_HWHEEL = 6, REL_WHEEL = 8;
    private static final int BTN_LEFT = 0x110, BTN_RIGHT = 0x111, BTN_MIDDLE = 0x112;
    private static final int BTN_SIDE = 0x113, BTN_EXTRA = 0x114;

    // Keyboard evdev keycodes (linux/input-event-codes.h) needed for typing.
    private static final int KEY_LEFTSHIFT = 42;

    private final UinputDevice device;

    public UinputMouse() throws Throwable {
        device = new UinputDevice();
        try {
            // Declare the capabilities: mouse buttons + relative X/Y/wheel.
            device.enable(UI_SET_EVBIT, EV_KEY);
            for (int button : new int[] {BTN_LEFT, BTN_RIGHT, BTN_MIDDLE, BTN_SIDE, BTN_EXTRA}) {
                device.enable(UI_SET_KEYBIT, button);
            }
            // Every keyboard key we can inject, for type() and controller key
            // bindings — through the same device instead of java.awt.Robot (which
            // would pull in the ~22 MB AWT stack).
            for (int key : KeyCodes.allEvdevCodes()) {
                device.enable(UI_SET_KEYBIT, key);
            }
            device.enable(UI_SET_EVBIT, EV_REL);
            for (int axis : new int[] {REL_X, REL_Y, REL_WHEEL, REL_HWHEEL}) {
                device.enable(UI_SET_RELBIT, axis);
            }
            device.create("PC Remote Virtual Input", 0x1234, 0x5678, 1);
        } catch (Throwable t) {
            device.close();
            throw t;
        }
    }

    /** Probe for a usable uinput device; returns null if unavailable. */
    public static UinputMouse tryCreate() {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (!os.contains("linux")) {
            return null;
        }
        if (!Files.isWritable(Path.of("/dev/uinput"))) {
            System.err.println("[uinput] /dev/uinput not writable — falling back to Robot. "
                    + "Add yourself to the 'input' group or add a udev rule to enable native cursor control.");
            return null;
        }
        try {
            UinputMouse m = new UinputMouse();
            System.out.println("[uinput] virtual mouse ready (Wayland-compatible cursor control).");
            return m;
        } catch (Throwable t) {
            System.err.println("[uinput] init failed (" + t.getMessage() + ") — falling back to Robot.");
            return null;
        }
    }

    public synchronized void moveRelative(int dx, int dy) {
        device.emit(EV_REL, REL_X, dx);
        device.emit(EV_REL, REL_Y, dy);
        device.sync();
    }

    /** Presses or releases a mouse button or keyboard key by evdev code. */
    public synchronized void button(int code, boolean down) {
        device.emit(EV_KEY, code, down ? 1 : 0);
        device.sync();
    }

    /** amount>0 scrolls down (matches Robot.mouseWheel); uinput wheel is inverted. */
    public synchronized void scroll(int amount) {
        device.emit(EV_REL, REL_WHEEL, -amount);
        device.sync();
    }

    /** amount>0 scrolls right. */
    public synchronized void scrollHorizontal(int amount) {
        device.emit(EV_REL, REL_HWHEEL, amount);
        device.sync();
    }

    /**
     * Types unicode text through the virtual keyboard. Characters that aren't on
     * the US layout map are skipped (same best-effort contract as the previous
     * {@link java.awt.Robot} path) — no AWT is touched.
     */
    public synchronized void type(String text) {
        for (int i = 0; i < text.length(); i++) {
            int m = mapChar(text.charAt(i));
            if (m < 0) {
                continue; // unmappable char — skip, as Robot did
            }
            int keycode = m & 0xFFFF;
            boolean shift = (m & SHIFT_FLAG) != 0;
            if (shift) {
                button(KEY_LEFTSHIFT, true);
            }
            button(keycode, true);
            button(keycode, false);
            if (shift) {
                button(KEY_LEFTSHIFT, false);
            }
        }
    }

    public static int buttonCode(String btn) {
        return switch (btn == null ? "L" : btn.toUpperCase()) {
            case "R" -> BTN_RIGHT;
            case "M" -> BTN_MIDDLE;
            case "X1" -> BTN_SIDE;
            case "X2" -> BTN_EXTRA;
            default -> BTN_LEFT;
        };
    }

    // --- US-QWERTY character -> evdev keycode mapping -----------------------
    // Values are the evdev keycode; SHIFT_FLAG is OR'd in for shifted glyphs.
    // Layout-independent Unicode input is out of scope here (would need runtime
    // keymap remapping); unmapped chars are skipped, matching the old behaviour.

    private static final int SHIFT_FLAG = 0x10000;
    private static final int[] CHAR_MAP = buildCharMap();

    /** Returns keycode (low 16 bits) | optional SHIFT_FLAG, or -1 if unmappable. */
    private static int mapChar(char c) {
        return c < CHAR_MAP.length ? CHAR_MAP[c] : -1;
    }

    private static int[] buildCharMap() {
        int[] m = new int[128];
        java.util.Arrays.fill(m, -1);
        // rows as (chars, keycodes) with shift where noted
        String lower = "abcdefghijklmnopqrstuvwxyz";
        int[] letterKeys = {30,48,46,32,18,33,34,35,23,36,37,38,50,49,24,25,16,19,31,20,22,47,17,45,21,44};
        for (int i = 0; i < lower.length(); i++) {
            m[lower.charAt(i)] = letterKeys[i];
            m[Character.toUpperCase(lower.charAt(i))] = letterKeys[i] | SHIFT_FLAG;
        }
        // digit row, unshifted
        String digits = "1234567890";
        int[] digitKeys = {2,3,4,5,6,7,8,9,10,11};
        for (int i = 0; i < digits.length(); i++) {
            m[digits.charAt(i)] = digitKeys[i];
        }
        // shifted digit-row symbols
        String shd = "!@#$%^&*()";
        for (int i = 0; i < shd.length(); i++) {
            m[shd.charAt(i)] = digitKeys[i] | SHIFT_FLAG;
        }
        // whitespace + common punctuation (unshifted / shifted pairs)
        m[' ']  = 57;   m['\n'] = 28;   m['\t'] = 15;   m['\r'] = 28;
        put(m, '-', 12, '_', 12);
        put(m, '=', 13, '+', 13);
        put(m, '[', 26, '{', 26);
        put(m, ']', 27, '}', 27);
        put(m, '\\', 43, '|', 43);
        put(m, ';', 39, ':', 39);
        put(m, '\'', 40, '"', 40);
        put(m, '`', 41, '~', 41);
        put(m, ',', 51, '<', 51);
        put(m, '.', 52, '>', 52);
        put(m, '/', 53, '?', 53);
        return m;
    }

    /** Sets an unshifted char and its shifted partner sharing the same keycode. */
    private static void put(int[] m, char plain, int key, char shifted, int sameKey) {
        m[plain] = key;
        m[shifted] = sameKey | SHIFT_FLAG;
    }

    @Override
    public synchronized void close() {
        device.close();
    }
}
