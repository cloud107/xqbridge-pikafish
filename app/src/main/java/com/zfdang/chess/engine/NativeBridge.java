package com.zfdang.chess.engine;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.Locale;

/**
 * JNI entry matching exported symbols in libpikafish_dotprod.so / libpikafish.so (GPLv3).
 * Loaded exclusively inside the isolated :pikafish service process.
 */
public final class NativeBridge {

    private static volatile String loadedVariant = "unloaded";

    public static synchronized String ensureLoaded() {
        if (!"unloaded".equals(loadedVariant)) {
            return loadedVariant;
        }
        if (hasDotProdSupport()) {
            try {
                System.loadLibrary("pikafish_dotprod");
                loadedVariant = "armv8.2-dotprod";
                return loadedVariant;
            } catch (UnsatisfiedLinkError ignored) {
                // Fall back to baseline ARM64
            }
        }
        System.loadLibrary("pikafish");
        loadedVariant = "armv8";
        return loadedVariant;
    }

    private static boolean hasDotProdSupport() {
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/cpuinfo"))) {
            String line;
            while ((line = br.readLine()) != null) {
                String lower = line.toLowerCase(Locale.ROOT);
                if (lower.startsWith("features") && lower.contains("asimddp")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public interface Callback {
        void onLine(String line);
    }

    public static native long create(Callback callback);

    public static native void command(long session, String command);

    public static native void release(long session);

    public static native void stop(long session);

    public static native void run(long session, String networkDirectory);

    private NativeBridge() {
    }
}
