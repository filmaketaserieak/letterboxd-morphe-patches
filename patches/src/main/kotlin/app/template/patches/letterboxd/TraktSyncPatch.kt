package app.template.patches.letterboxd

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.bytecodePatch

private const val TRAKT = "Lapp/template/extension/trakt/TraktSync;"

/**
 * Marks a film watched on Trakt when it turns watched on its Letterboxd page.
 *
 * It reuses two hook points that "Mod settings" already depends on: `LetterboxdApplication.onCreate`
 * (to show the Trakt row in the Mods screen) and `FilmHeaderFragment.onViewCreated` (to start
 * watching that page's `FilmViewModel`). Nothing else in the app is touched, and the extension does
 * nothing until a Trakt account is connected from the Mods screen.
 */
@Suppress("unused")
val traktSyncPatch = bytecodePatch(
    name = "Trakt sync",
    description = "Marks films watched on Trakt when you mark them watched or log them on their Letterboxd page. " +
        "Connect your Trakt account from Letterboxd Mods > Trakt sync.",
    default = false,
) {
    compatibleWith(
        Compatibility(
            name = "Letterboxd",
            packageName = "com.letterboxd.letterboxd",
            apkFileType = ApkFileType.APK,
            appIconColor = 0xFF8000,
            targets = listOf(AppTarget(version = "3.6.7"), AppTarget(version = "3.6.9")),
        ),
    )
    dependsOn(modSettingsPatch)

    execute {
        LetterboxdApplicationOnCreateFingerprint.method.addInstruction(0, "invoke-static {}, $TRAKT->markAvailable()V")
        FilmHeaderOnViewCreatedFingerprint.method.addInstruction(
            0, "invoke-static { p0 }, $TRAKT->attach(Landroidx/fragment/app/Fragment;)V",
        )
    }
}
