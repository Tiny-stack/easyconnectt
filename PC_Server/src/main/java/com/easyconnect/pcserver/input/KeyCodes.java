package com.easyconnect.pcserver.input;

import java.awt.event.KeyEvent;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The platform-neutral key names used on the wire ({@code KD W}, {@code KU F5})
 * and what each one means to the two input backends. The Android app's key list
 * (KeyCatalog.kt) must stay in step with this table — see PROTOCOL.md.
 *
 * <p>The {@code KeyEvent.VK_*} references are compile-time constants that javac
 * inlines, so using this class does not load AWT.
 */
public final class KeyCodes {

    /** @param awt AWT virtual key for the Robot fallback, or -1 if AWT has none. */
    public record Key(int evdev, int awt) {
    }

    private static final Map<String, Key> KEYS = new LinkedHashMap<>();

    static {
        add("ESC", 1, KeyEvent.VK_ESCAPE);
        // Digit row: evdev 2..11 is 1,2,...,9,0.
        for (int i = 1; i <= 9; i++) {
            add(String.valueOf(i), 1 + i, KeyEvent.VK_0 + i);
        }
        add("0", 11, KeyEvent.VK_0);
        add("MINUS", 12, KeyEvent.VK_MINUS);
        add("EQUALS", 13, KeyEvent.VK_EQUALS);
        add("BACKSPACE", 14, KeyEvent.VK_BACK_SPACE);
        add("TAB", 15, KeyEvent.VK_TAB);
        letters("QWERTYUIOP", 16);
        add("LBRACKET", 26, KeyEvent.VK_OPEN_BRACKET);
        add("RBRACKET", 27, KeyEvent.VK_CLOSE_BRACKET);
        add("ENTER", 28, KeyEvent.VK_ENTER);
        add("LCTRL", 29, KeyEvent.VK_CONTROL);
        letters("ASDFGHJKL", 30);
        add("SEMICOLON", 39, KeyEvent.VK_SEMICOLON);
        add("APOSTROPHE", 40, KeyEvent.VK_QUOTE);
        add("GRAVE", 41, KeyEvent.VK_BACK_QUOTE);
        add("LSHIFT", 42, KeyEvent.VK_SHIFT);
        add("BACKSLASH", 43, KeyEvent.VK_BACK_SLASH);
        letters("ZXCVBNM", 44);
        add("COMMA", 51, KeyEvent.VK_COMMA);
        add("PERIOD", 52, KeyEvent.VK_PERIOD);
        add("SLASH", 53, KeyEvent.VK_SLASH);
        add("RSHIFT", 54, KeyEvent.VK_SHIFT);
        add("NUMMUL", 55, KeyEvent.VK_MULTIPLY);
        add("LALT", 56, KeyEvent.VK_ALT);
        add("SPACE", 57, KeyEvent.VK_SPACE);
        add("CAPSLOCK", 58, KeyEvent.VK_CAPS_LOCK);
        for (int i = 1; i <= 10; i++) {
            add("F" + i, 58 + i, KeyEvent.VK_F1 + i - 1);
        }
        add("F11", 87, KeyEvent.VK_F11);
        add("F12", 88, KeyEvent.VK_F12);
        add("NUMLOCK", 69, KeyEvent.VK_NUM_LOCK);
        add("SCROLLLOCK", 70, KeyEvent.VK_SCROLL_LOCK);
        int[] numpad = {82, 79, 80, 81, 75, 76, 77, 71, 72, 73}; // 0..9
        for (int i = 0; i <= 9; i++) {
            add("NUM" + i, numpad[i], KeyEvent.VK_NUMPAD0 + i);
        }
        add("NUMSUB", 74, KeyEvent.VK_SUBTRACT);
        add("NUMADD", 78, KeyEvent.VK_ADD);
        add("NUMDOT", 83, KeyEvent.VK_DECIMAL);
        add("NUMENTER", 96, KeyEvent.VK_ENTER);
        add("RCTRL", 97, KeyEvent.VK_CONTROL);
        add("NUMDIV", 98, KeyEvent.VK_DIVIDE);
        add("PRINTSCREEN", 99, KeyEvent.VK_PRINTSCREEN);
        add("RALT", 100, KeyEvent.VK_ALT);
        add("HOME", 102, KeyEvent.VK_HOME);
        add("UP", 103, KeyEvent.VK_UP);
        add("PAGEUP", 104, KeyEvent.VK_PAGE_UP);
        add("LEFT", 105, KeyEvent.VK_LEFT);
        add("RIGHT", 106, KeyEvent.VK_RIGHT);
        add("END", 107, KeyEvent.VK_END);
        add("DOWN", 108, KeyEvent.VK_DOWN);
        add("PAGEDOWN", 109, KeyEvent.VK_PAGE_DOWN);
        add("INSERT", 110, KeyEvent.VK_INSERT);
        add("DELETE", 111, KeyEvent.VK_DELETE);
        add("MUTE", 113, -1);
        add("VOLUMEDOWN", 114, -1);
        add("VOLUMEUP", 115, -1);
        add("PAUSE", 119, KeyEvent.VK_PAUSE);
        add("LMETA", 125, KeyEvent.VK_WINDOWS);
        add("RMETA", 126, KeyEvent.VK_WINDOWS);
        add("MENU", 127, KeyEvent.VK_CONTEXT_MENU);
        add("NEXTTRACK", 163, -1);
        add("PLAYPAUSE", 164, -1);
        add("PREVTRACK", 165, -1);
    }

    private KeyCodes() {
    }

    /** Looks a wire name up, or returns null if it isn't a known key. */
    public static Key get(String name) {
        return name == null ? null : KEYS.get(name);
    }

    /** Every evdev code in the table, so the virtual keyboard can declare them. */
    static int[] allEvdevCodes() {
        return KEYS.values().stream().mapToInt(Key::evdev).toArray();
    }

    private static void letters(String row, int firstEvdev) {
        for (int i = 0; i < row.length(); i++) {
            char c = row.charAt(i);
            // VK_A..VK_Z are the ASCII codes of the upper-case letters.
            add(String.valueOf(c), firstEvdev + i, c);
        }
    }

    private static void add(String name, int evdev, int awt) {
        KEYS.put(name, new Key(evdev, awt));
    }
}
