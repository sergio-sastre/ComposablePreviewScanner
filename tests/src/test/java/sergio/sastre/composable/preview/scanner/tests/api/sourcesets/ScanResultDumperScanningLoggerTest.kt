package sergio.sastre.composable.preview.scanner.tests.api.sourcesets

import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import sergio.sastre.composable.preview.scanner.core.scanner.config.classpath.Classpath
import sergio.sastre.composable.preview.scanner.core.scanner.config.classpath.SourceSet.ANDROID_TEST
import sergio.sastre.composable.preview.scanner.core.scanner.config.classpath.SourceSet.MAIN
import sergio.sastre.composable.preview.scanner.core.scanner.config.classpath.SourceSet.SCREENSHOT_TEST
import sergio.sastre.composable.preview.scanner.core.annotations.RequiresShowStandardStreams
import sergio.sastre.composable.preview.scanner.core.scanresult.dump.ScanResultDumper
import sergio.sastre.composable.preview.scanner.utils.SystemOutputTestRule
import java.nio.file.Files

@RunWith(Parameterized::class)
class ScanResultDumperScanningLoggerTest(
    val classpath: Classpath
) {

    companion object {
        @JvmStatic
        @Parameterized.Parameters
        fun parameters(): Array<Any> {
            return arrayOf(
                Classpath(
                    sourceSet = MAIN,
                    variantName = "release"
                ),
                Classpath(
                    sourceSet = ANDROID_TEST,
                ),
                Classpath(
                    sourceSet = SCREENSHOT_TEST
                ),
            )
        }
    }

    @get:Rule
    val systemOutputTestRule = SystemOutputTestRule()

    @RequiresShowStandardStreams
    @Test
    fun `WHEN dumping scan result in a given source set THEN outputs root dir and package path of that source set classpath`() {
        val tempAssetsDir = Files.createTempDirectory("scan-result-dumper-logger-test").toFile()

        try {
            ScanResultDumper()
                .enableScanningLogs()
                .setTargetSourceSet(classpath)
                .scanPackageTrees("sergio.sastre.composable.preview.scanner")
                .dumpScanResultToFileInAssets(
                    assetsDir = tempAssetsDir,
                    scanFileName = "scan_result.json",
                    customPreviewsFileName = "custom_previews.json"
                )

            // THEN
            assertTrue(
                "Output does contain source set",
                systemOutputTestRule.systemOutput.contains("Source set (compiled classes path): ${classpath.rootDir}/${classpath.packagePath}")
            )
        } finally {
            tempAssetsDir.deleteRecursively()
        }
    }
}