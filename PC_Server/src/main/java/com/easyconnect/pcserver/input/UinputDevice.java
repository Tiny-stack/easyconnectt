package com.easyconnect.pcserver.input;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;

/**
 * Thin wrapper over one Linux {@code /dev/uinput} virtual device.
 *
 * <p>Uses the Java Foreign Function &amp; Memory API to call {@code open/ioctl/
 * write/close} directly — no native library or external tool (e.g. ydotool)
 * required. Needs write access to {@code /dev/uinput} (world-writable or the
 * {@code input} group on most distros).
 *
 * <p>Lifecycle: construct, declare capabilities with {@link #enable} /
 * {@link #enableAxis}, call {@link #create}, then {@link #emit} events.
 */
final class UinputDevice implements AutoCloseable {

    // ioctl request codes (x86_64 Linux).
    static final long UI_SET_EVBIT  = 0x40045564L; // _IOW('U',100,int)
    static final long UI_SET_KEYBIT = 0x40045565L; // _IOW('U',101,int)
    static final long UI_SET_RELBIT = 0x40045566L; // _IOW('U',102,int)
    static final long UI_SET_ABSBIT = 0x40045567L; // _IOW('U',103,int)
    private static final long UI_ABS_SETUP   = 0x401C5504L; // _IOW('U',4,uinput_abs_setup)
    private static final long UI_DEV_SETUP   = 0x405C5503L;
    private static final long UI_DEV_CREATE  = 0x00005501L;
    private static final long UI_DEV_DESTROY = 0x00005502L;

    static final int EV_SYN = 0, EV_KEY = 1, EV_REL = 2, EV_ABS = 3;
    private static final int SYN_REPORT = 0;
    private static final int BUS_USB = 0x03;

    private static final int O_WRONLY = 0x1;
    private static final int O_NONBLOCK = 0x800;

    private static final boolean DEBUG = Boolean.getBoolean("pcremote.debug");

    private final MethodHandle ioctlInt, ioctlPtr, write, close;
    private final Arena arena;
    private final MemorySegment eventBuf; // reusable 24-byte input_event
    private final int fd;
    private boolean closed;

    UinputDevice() throws Throwable {
        Linker linker = Linker.nativeLinker();
        SymbolLookup libc = linker.defaultLookup();
        MethodHandle open = linker.downcallHandle(libc.find("open").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT),
                Linker.Option.firstVariadicArg(2));
        ioctlInt = linker.downcallHandle(libc.find("ioctl").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT),
                Linker.Option.firstVariadicArg(2));
        ioctlPtr = linker.downcallHandle(libc.find("ioctl").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG, ValueLayout.ADDRESS),
                Linker.Option.firstVariadicArg(2));
        write = linker.downcallHandle(libc.find("write").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG));
        close = linker.downcallHandle(libc.find("close").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));

        arena = Arena.ofShared();
        eventBuf = arena.allocate(24);

        MemorySegment path = arena.allocateUtf8String("/dev/uinput");
        fd = (int) open.invoke(path, O_WRONLY | O_NONBLOCK);
        if (fd < 0) {
            arena.close();
            throw new IllegalStateException("cannot open /dev/uinput (fd=" + fd + ")");
        }
    }

    /** Declares one capability bit, e.g. {@code enable(UI_SET_KEYBIT, BTN_LEFT)}. */
    void enable(long request, int code) throws Throwable {
        int r = (int) ioctlInt.invoke(fd, request, code);
        if (DEBUG || r < 0) {
            System.out.println("[uinput] ioctl 0x" + Long.toHexString(request) + " " + code + " -> " + r);
        }
    }

    /** Declares an absolute axis and its value range. */
    void enableAxis(int code, int min, int max, int fuzz, int flat) throws Throwable {
        enable(UI_SET_ABSBIT, code);
        // struct uinput_abs_setup { u16 code; (2 pad) input_absinfo { s32 value,
        // minimum, maximum, fuzz, flat, resolution } } = 28 bytes
        MemorySegment abs = arena.allocate(28, 4);
        abs.fill((byte) 0);
        abs.set(ValueLayout.JAVA_SHORT, 0, (short) code);
        abs.set(ValueLayout.JAVA_INT, 8, min);
        abs.set(ValueLayout.JAVA_INT, 12, max);
        abs.set(ValueLayout.JAVA_INT, 16, fuzz);
        abs.set(ValueLayout.JAVA_INT, 20, flat);
        if ((int) ioctlPtr.invoke(fd, UI_ABS_SETUP, abs) < 0) {
            throw new IllegalStateException("UI_ABS_SETUP failed for axis " + code);
        }
    }

    /** Registers the device with the kernel. Call after declaring capabilities. */
    void create(String name, int vendor, int product, int version) throws Throwable {
        enable(UI_SET_EVBIT, EV_SYN);
        // struct uinput_setup { input_id id; char name[80]; u32 ff_effects_max; }
        MemorySegment setup = arena.allocate(92, 4);
        setup.fill((byte) 0);
        setup.set(ValueLayout.JAVA_SHORT, 0, (short) BUS_USB);   // id.bustype
        setup.set(ValueLayout.JAVA_SHORT, 2, (short) vendor);    // id.vendor
        setup.set(ValueLayout.JAVA_SHORT, 4, (short) product);   // id.product
        setup.set(ValueLayout.JAVA_SHORT, 6, (short) version);   // id.version
        byte[] bytes = name.getBytes(StandardCharsets.US_ASCII);
        MemorySegment.copy(bytes, 0, setup, ValueLayout.JAVA_BYTE, 8, Math.min(bytes.length, 79));

        if ((int) ioctlPtr.invoke(fd, UI_DEV_SETUP, setup) < 0) {
            throw new IllegalStateException("UI_DEV_SETUP failed");
        }
        if ((int) ioctlInt.invoke(fd, UI_DEV_CREATE, 0) < 0) {
            throw new IllegalStateException("UI_DEV_CREATE failed");
        }
        // Give udev/the compositor a moment to register the new device.
        Thread.sleep(200);
    }

    /** Writes one event. Not visible to readers until {@link #sync}. */
    synchronized void emit(int type, int code, int value) {
        if (closed) {
            return;
        }
        try {
            eventBuf.set(ValueLayout.JAVA_LONG, 0, 0L);  // timeval.tv_sec
            eventBuf.set(ValueLayout.JAVA_LONG, 8, 0L);  // timeval.tv_usec
            eventBuf.set(ValueLayout.JAVA_SHORT, 16, (short) type);
            eventBuf.set(ValueLayout.JAVA_SHORT, 18, (short) code);
            eventBuf.set(ValueLayout.JAVA_INT, 20, value);
            long n = (long) write.invoke(fd, eventBuf, 24L);
            if (DEBUG && n != 24) {
                System.err.println("[uinput] short write: " + n + " (type=" + type + " code=" + code + ")");
            }
        } catch (Throwable t) {
            throw new RuntimeException("uinput write failed", t);
        }
    }

    /** Ends the current event frame. */
    void sync() {
        emit(EV_SYN, SYN_REPORT, 0);
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            ioctlInt.invoke(fd, UI_DEV_DESTROY, 0);
            close.invoke(fd);
        } catch (Throwable ignored) {
            // best effort
        } finally {
            arena.close();
        }
    }
}
