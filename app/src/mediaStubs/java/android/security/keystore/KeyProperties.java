package android.security.keystore;

/**
 * BUILD-TIME-ONLY stub (rung 27, ADR-040 D2/D3 closure).
 *
 * Same mechanism and same reason as the {@code android.media} stubs (rung 25, ADR-041 D1):
 * {@code android.security.keystore} is not on a plain JVM module's classpath, and the Keystore
 * custody binding ({@code AndroidKeystoreKeySource}) compiles against hand-owned stubs that live
 * in the {@code mediaStubs} source set, are attached to the module's COMPILE classpath only, and
 * are never packaged. On a device the platform's own classes satisfy these symbols at runtime and
 * no stub is loaded.
 *
 * CORRECTED PACKAGE (rung 27, ADR-046 N1): the first draft of this file declared
 * {@code android.security.KeyProperties} — a package the platform does not have. The binding
 * still ran on the emulator, because every member it used is a compile-time constant and was
 * inlined into the call site, so the class was never loaded at runtime. That made the defect
 * invisible to the device proof while leaving a footgun: any future non-constant use of
 * {@code KeyProperties} would have failed at runtime with NoClassDefFoundError. The real AOSP
 * class is {@code android.security.keystore.KeyProperties}, and this file now mirrors it, so the
 * symbol resolves to a real platform class on-device.
 *
 * Constant parity is load-bearing in one direction only: these are {@code static final} Strings
 * and ints, so call sites inline them and the class is never loaded for them. They carry their
 * real framework values regardless.
 */
public final class KeyProperties {

    private KeyProperties() {
        throw new UnsupportedOperationException(
                "android.security.keystore.KeyProperties stub executed — the real platform class is "
                        + "not on this runtime classpath. The mediaStubs source set is build-time "
                        + "only (ADR-041 D1); a stub on a runtime classpath means the Keystore "
                        + "binding is being driven somewhere that is not a device or an emulator.");
    }

    public static final String KEY_ALGORITHM_AES = "AES";

    public static final String BLOCK_MODE_GCM = "GCM";

    public static final String ENCRYPTION_PADDING_NONE = "NoPadding";

    public static final int PURPOSE_ENCRYPT = 1;

    public static final int PURPOSE_DECRYPT = 2;
}
