package de.marcely.notifsyncer.overlay.stt

/**
 * ONNX Runtime's native library. Only the experimental [LanguageId] needs it (sherpa-onnx has its
 * own built in), and it would be more than half of the APK, so it is downloaded with that model.
 *
 * It comes out of the very package the app is built with, on Maven Central. That is a ZIP file, so
 * the one library can be fetched on its own: [ModelFile.packed] says where in there it is.
 *
 * With a new version in gradle/libs.versions.toml, everything here has to be updated.
 */
internal object OnnxRuntimeLibrary {
    const val VERSION = "1.32.0"
    /** With the version, so that an app update with another one downloads it again. */
    const val NAME = "libonnxruntime-$VERSION.so"

    private const val PACKAGE =
        "https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/$VERSION/onnxruntime-android-$VERSION.aar"

    /** The library for an app of the given build [flavor], running as a 64-bit process or not. */
    fun file(flavor: String, is64Bit: Boolean): ModelFile = when {
        flavor == "x86" -> library(
            44_970_184L, "d2f52d67e8c27c999d13ada4f2edd9b7d8aab5e8cf0afe59c825f01b990ea767", PackedRange(42_801_596L, 16_496_788L)
        )
        is64Bit -> library(
            36_307_784L, "cdb41e8b7d0e3cb5e000c705e9904979c3b11de6e4614d2e4398e04ae8dcb1bb", PackedRange(367_196L, 13_739_663L)
        )
        else -> library(
            25_791_836L, "082422326f55cf41b97818a319175489cff44aadbc745d629ad30098079c8b55", PackedRange(14_142_879L, 12_461_538L)
        )
    }

    private fun library(size: Long, sha256: String, packed: PackedRange) = ModelFile(NAME, PACKAGE, size, sha256, packed)
}
