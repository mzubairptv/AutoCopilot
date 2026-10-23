# Rung 22 (ADR-038): R8 / keep rules for the :aaos-shell release artifact.
#
# The rules below exist for exactly three reasons, and nothing here is cargo-culted — each
# block states what breaks without it.

# ---------------------------------------------------------------------------------------
# 1. android.car must stay MISSING, not be kept.
#
# No module on this R8 input declares android.car, and that is deliberate: :vehicle-integration
# compiles against its own build-time-only stubs (compileOnly for main), so the reference
# survives into the dex while no jar is available for R8 to analyze. At RUNTIME the real
# classes come from the AAOS image's BOOT classpath — the shell's AndroidManifest.xml declares
# no <uses-library> for precisely this reason (see its note).
#
# So the correct directive is -dontwarn, NOT -keep: keeping them would be meaningless (there is
# nothing to keep) and adding a stub jar here would reintroduce the dependency edge freeze
# principle 8 forbids (:vehicle-integration is the only android.car importer).
-dontwarn android.car.**

# ADR-101: java.net.http is the JVM-only llama-server transport (LlamaServerInference, bound only by
# -Paaos.slmBinding=LLAMA_SERVER_JVM and the eval mains). Android does not ship java.net.http, so R8
# reports it missing and - since AGP 8 - fails the release (cloud run 39973118570: assembleRelease
# had been red since that reference reached the composition root, unnoticed because nothing built
# release). Device builds bind HttpURLConnection (LLAMA_SERVER_DEVICE); the JVM transport is never
# loaded on a device. Same reasoning as android.car above: -dontwarn, not -keep.
-dontwarn java.net.http.**

# ---------------------------------------------------------------------------------------
# 2. kotlinx.serialization.
#
# :agent's SlmOutputDecoder and :app's LlamaServerInference decode model output through
# @Serializable classes. Their serializers are reached reflectively/through generated
# companions, which R8 cannot see without these rules. This is the rule set the library
# documents; it is scoped to com.aurocopilot (the only package with @Serializable types) plus
# the runtime package that dispatches to them.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class com.aurocopilot.**$$serializer { *; }
-keepclassmembers class com.aurocopilot.** {
    *** Companion;
}
-keepclasseswithmembers class com.aurocopilot.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# ---------------------------------------------------------------------------------------
# 3. Nothing else is kept on purpose.
#
# The launcher activity is reachable from the manifest, which AGP already feeds to R8 as
# aapt-generated keep rules — no hand-written keep is needed, and adding one would hide a
# genuine regression if the manifest entry ever stopped being the entry point. Likewise Compose
# and androidx ship their own consumer rules; the shell keeps no state in a reflective shape of
# its own.
