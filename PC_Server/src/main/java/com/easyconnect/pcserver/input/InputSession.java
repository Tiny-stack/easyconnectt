package com.easyconnect.pcserver.input;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * One client's view of the input devices: remembers everything that client is
 * currently holding down so it can all be let go if the client disappears.
 *
 * <p>Without this, a phone that drops off Wi-Fi while holding "W" would leave the
 * PC walking forward until someone pressed that key on the real keyboard.
 */
public final class InputSession {

    private final InputController input;

    private final Set<String> keys = new LinkedHashSet<>();
    private final Set<String> mouseButtons = new LinkedHashSet<>();
    private final Set<String> padButtons = new LinkedHashSet<>();
    private final boolean[] stickHeld = new boolean[2];   // [left, right]
    private final boolean[] triggerHeld = new boolean[2]; // [left, right]
    private boolean gamepadPlugged;

    public InputSession(InputController input) {
        this.input = input;
    }

    public synchronized void key(String name, boolean down) {
        if (KeyCodes.get(name) == null) {
            return;
        }
        track(keys, name, down);
        input.key(name, down);
    }

    public synchronized void mouseButton(String button, boolean down) {
        track(mouseButtons, button, down);
        if (down) {
            input.press(button);
        } else {
            input.release(button);
        }
    }

    public synchronized void plugGamepad(boolean plug) {
        if (plug && !gamepadPlugged) {
            gamepadPlugged = input.acquireGamepad();
        } else if (!plug && gamepadPlugged) {
            releaseGamepadInputs();
            gamepadPlugged = false;
            input.releaseGamepad();
        }
    }

    public synchronized void gamepadButton(String name, boolean down) {
        if (!ensureGamepad()) {
            return;
        }
        track(padButtons, name, down);
        input.gamepadButton(name, down);
    }

    public synchronized void gamepadStick(boolean right, int x, int y) {
        if (!ensureGamepad()) {
            return;
        }
        stickHeld[right ? 1 : 0] = x != 0 || y != 0;
        input.gamepadStick(right, x, y);
    }

    public synchronized void gamepadTrigger(boolean right, int value) {
        if (!ensureGamepad()) {
            return;
        }
        triggerHeld[right ? 1 : 0] = value > 0;
        input.gamepadTrigger(right, value);
    }

    /** True if anything is pressed or deflected right now. */
    public synchronized boolean isHolding() {
        return !keys.isEmpty() || !mouseButtons.isEmpty() || !padButtons.isEmpty()
                || stickHeld[0] || stickHeld[1] || triggerHeld[0] || triggerHeld[1];
    }

    /** Lets go of everything held; the gamepad stays plugged in. */
    public synchronized void releaseAll() {
        keys.forEach(k -> input.key(k, false));
        keys.clear();
        mouseButtons.forEach(input::release);
        mouseButtons.clear();
        releaseGamepadInputs();
    }

    /** Releases everything and unplugs this client's gamepad. */
    public synchronized void close() {
        releaseAll();
        plugGamepad(false);
    }

    /** A pad command from a client that never sent PAD 1 plugs the pad in. */
    private boolean ensureGamepad() {
        plugGamepad(true);
        return gamepadPlugged;
    }

    private void releaseGamepadInputs() {
        padButtons.forEach(b -> input.gamepadButton(b, false));
        padButtons.clear();
        for (int side = 0; side < 2; side++) {
            if (stickHeld[side]) {
                input.gamepadStick(side == 1, 0, 0);
                stickHeld[side] = false;
            }
            if (triggerHeld[side]) {
                input.gamepadTrigger(side == 1, 0);
                triggerHeld[side] = false;
            }
        }
    }

    private static void track(Set<String> held, String name, boolean down) {
        if (down) {
            held.add(name);
        } else {
            held.remove(name);
        }
    }
}
