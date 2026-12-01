package com.dbshield.sdk;

import com.sun.jna.Library;
import com.sun.jna.Native;

/**
 * Enlace con {@code libdbshield_ffi} (el núcleo Rust). Se busca, en orden: la ruta de la
 * propiedad {@code dbshield.native.path}, el classpath (la copia incluida en el jar,
 * {@code linux-x86-64/}) y {@code jna.library.path}.
 */
final class NativeCore {
    interface Lib extends Library {
        int dbshield_inspect(byte[] sql, long len, int engine);

        String dbshield_rule_code(int result);

        String dbshield_version();

        void dbshield_cache_stats(long[] out);
    }

    static final Lib LIB;
    static final Throwable LOAD_ERROR;
    static final String[] RULES = new String[11];

    static {
        Lib lib = null;
        Throwable error = null;
        try {
            String path = System.getProperty("dbshield.native.path");
            lib = Native.load(path != null && !path.isBlank() ? path : "dbshield_ffi", Lib.class);
            for (int i = 1; i < RULES.length; i++) {
                RULES[i] = lib.dbshield_rule_code(i);
            }
        } catch (Throwable t) {
            lib = null;
            error = t;
        }
        LIB = lib;
        LOAD_ERROR = error;
    }

    private NativeCore() {}
}
