package android.security.keystore;

/**
 * BUILD-TIME-ONLY stub (rung 27, ADR-040 D2/D3 closure).
 *
 * Same mechanism and same reason as the {@code android.media} stubs (rung 25, ADR-041 D1): the
 * Keystore custody binding compiles against this stub in the {@code mediaStubs} source set,
 * attached to the COMPILE classpath only and never packaged; on a device the platform's own
 * {@code android.security.keystore.KeyGenParameterSpec} satisfies the symbol.
 *
 * The constructor THROWS, like every behavior-bearing stub method in this source set: a stub that
 * quietly built a spec would let a packaging mistake present as a working custody path. Only the
 * surface the binding needs is declared, with the real framework signatures.
 */
public class KeyGenParameterSpec implements java.security.spec.AlgorithmParameterSpec {

    public static final class Builder {

        public Builder(String keystoreAlias, int purposes) {
            throw new UnsupportedOperationException(
                    "android.security.keystore.KeyGenParameterSpec.Builder stub executed — the real "
                            + "platform class is not on this runtime classpath. The mediaStubs source set "
                            + "is build-time only (ADR-041 D1); a stub on a runtime classpath means the "
                            + "Keystore binding is being driven somewhere that is not a device or an "
                            + "emulator.");
        }

        public Builder setKeySize(int keySize) {
            throw new UnsupportedOperationException("KeyGenParameterSpec.Builder stub executed (rung 27).");
        }

        public Builder setBlockModes(String... modes) {
            throw new UnsupportedOperationException("KeyGenParameterSpec.Builder stub executed (rung 27).");
        }

        public Builder setEncryptionPaddings(String... paddings) {
            throw new UnsupportedOperationException("KeyGenParameterSpec.Builder stub executed (rung 27).");
        }

        public Builder setRandomizedEncryptionRequired(boolean required) {
            throw new UnsupportedOperationException("KeyGenParameterSpec.Builder stub executed (rung 27).");
        }

        public KeyGenParameterSpec build() {
            throw new UnsupportedOperationException("KeyGenParameterSpec.Builder stub executed (rung 27).");
        }
    }
}
