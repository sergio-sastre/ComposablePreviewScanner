package sergio.sastre.composable.preview.scanner.tests.api.main

import com.google.testing.junit.testparameterinjector.TestParameter
import com.google.testing.junit.testparameterinjector.TestParameterInjector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import sergio.sastre.composable.preview.scanner.android.AndroidComposablePreviewScanner
import sergio.sastre.composable.preview.scanner.core.scanner.config.classpath.Classpath
import sergio.sastre.composable.preview.scanner.core.scanner.config.classpath.SourceSet.*
import sergio.sastre.composable.preview.scanner.core.scanresult.RequiresLargeHeap
import sergio.sastre.composable.preview.scanner.core.scanresult.dump.ScanResultDumper
import sergio.sastre.composable.preview.scanner.core.utils.assetsFilePath
import sergio.sastre.composable.preview.scanner.core.utils.testFilePath
import sergio.sastre.composable.preview.scanner.utils.ScanResultFileName
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths

@RunWith(TestParameterInjector::class)
class ScanResultDumperTest {

    @OptIn(RequiresLargeHeap::class)
    @Test
    fun `GIVEN a scan result file doesn't exist WHEN scan result for all previews is dumped into that file THEN that file exists and contains all previews`() {
        val scanResultFile = testFilePath(ScanResultFileName.SCAN_RESULT_DUMPER_TEST)
        scanResultFile.delete()
        assertFalse(scanResultFile.exists())

        try {
            ScanResultDumper()
                .scanAllPackages()
                .dumpScanResultToFile(scanResultFile)

            assert(scanResultFile.exists())

            val allPreviews = AndroidComposablePreviewScanner()
                .scanAllPackages()
                .getPreviews()

            val previewsFromFile =
                AndroidComposablePreviewScanner()
                    .scanFile(scanResultFile)
                    .getPreviews()

            assert(allPreviews.toString() == previewsFromFile.toString())

        } finally {
            scanResultFile.delete()
        }
    }

    @Test
    fun `GIVEN a scan result file does not exist WHEN scan result is dumped into that file with a flavour THEN that file exists in that flavour`() {
        val scanResultFile = assetsFilePath(
            fileName = ScanResultFileName.SCAN_RESULT_DUMPER_TEST,
            variantName = "debug"
        )
        scanResultFile.delete()
        assertFalse(scanResultFile.exists())

        try {
            ScanResultDumper()
                .scanPackageTrees("sergio.sastre.composable.preview.scanner")
                .dumpScanResultToFileInAssets(
                    scanFileName = ScanResultFileName.SCAN_RESULT_DUMPER_TEST,
                    variantName = "debug"
                )

            assert(scanResultFile.exists())
            assert(scanResultFile.path.contains("src/androidTestDebug/assets"))
        } finally {
            scanResultFile.delete()
            assetsFilePath(
                fileName = "custom_previews.json",
                variantName = "debug"
            ).delete()
        }
    }

    @Test
    fun `GIVEN a scan result file does not exist WHEN scan result for some previews is dumped into that file THEN that file contains those previews`() {
        val scanResultFile = assetsFilePath(
            fileName = ScanResultFileName.SCAN_RESULT_DUMPER_TEST,
            variantName = "debug"
        )
        scanResultFile.delete()
        assertFalse(scanResultFile.exists())

        try {
            ScanResultDumper()
                .scanPackageTrees("sergio.sastre.composable.preview.scanner")
                .dumpScanResultToFileInAssets(
                    scanFileName = ScanResultFileName.SCAN_RESULT_DUMPER_TEST,
                    variantName = "debug"
                )

            val previews = AndroidComposablePreviewScanner()
                .scanPackageTrees("sergio.sastre.composable.preview.scanner")
                .getPreviews()

            val previewsFromFile =
                AndroidComposablePreviewScanner()
                    .scanFile(scanResultFile)
                    .getPreviews()

            assert(previews.toString() == previewsFromFile.toString())
        } finally {
            scanResultFile.delete()
            assetsFilePath(
                fileName = "custom_previews.json",
                variantName = "debug"
            ).delete()
        }
    }

    @Test
    fun `GIVEN a scan result file does not exist WHEN scan result for some previews in MAIN is dumped into that file THEN that file contains those previews`() {
        val scanResultFile = assetsFilePath(
            fileName = ScanResultFileName.SCAN_RESULT_DUMPER_TEST,
            variantName = "debug"
        )
        scanResultFile.delete()
        assertFalse(scanResultFile.exists())

        try {
            ScanResultDumper()
                .setTargetSourceSet(Classpath(MAIN))
                .scanPackageTrees("sergio.sastre.composable.preview.scanner")
                .dumpScanResultToFileInAssets(
                    scanFileName = ScanResultFileName.SCAN_RESULT_DUMPER_TEST,
                    variantName = "debug"
                )

            val previews = AndroidComposablePreviewScanner()
                .setTargetSourceSet(Classpath(MAIN))
                .scanPackageTrees("sergio.sastre.composable.preview.scanner")
                .getPreviews()

            val previewsFromFile =
                AndroidComposablePreviewScanner()
                    .setTargetSourceSet(Classpath(MAIN))
                    .scanFile(scanResultFile)
                    .getPreviews()

            assert(previews.toString() == previewsFromFile.toString())
        } finally {
            scanResultFile.delete()
            assetsFilePath(
                fileName = "custom_previews.json",
                variantName = "debug"
            ).delete()
        }
    }

    private val repeatablePreviewPackages = arrayOf(
        // @PreviewFontScale, @PreviewScreenSizes, and wear subpackage (@WearPreviewDevices, @WearPreviewFontScales, @WearPreviewSmallRound, @WearPreviewLargeRound, @WearPreviewSquare)
        "sergio.sastre.composable.preview.scanner.android.multiplepreviews",
        // @PreviewLightDark
        "sergio.sastre.composable.preview.scanner.android.previewwrapper",
        // @PreviewDynamicColors (also uses @MyCustomDarkModePreview from custompreviewannotation)
        "sergio.sastre.composable.preview.scanner.android.multiplepreviewswithpreviewparameters",
        "sergio.sastre.composable.preview.scanner.android.custompreviewannotation",
    )

    private fun assertDumpedPreviewsMatchBuildTime(
        scanResultFile: File,
        customPreviewsFile: File,
        vararg packages: String,
    ) {
        val expectedPreviews = AndroidComposablePreviewScanner()
            .scanPackageTrees(*packages)
            .getPreviews()

        val previewsFromFile = AndroidComposablePreviewScanner()
            .setTargetSourceSet(Classpath(MAIN))
            .scanFile(
                targetInputStream = scanResultFile.inputStream(),
                customPreviewsInfoInputStream = customPreviewsFile.inputStream()
            )
            .getPreviews()

        assertTrue(
            "Expected at least one preview in ${packages.joinToString()}",
            expectedPreviews.isNotEmpty()
        )
        assertEquals(
            expectedPreviews.map { "${it.previewInfo}|${it.declaringClass}|${it.methodName}" }.sorted(),
            previewsFromFile.map { "${it.previewInfo}|${it.declaringClass}|${it.methodName}" }.sorted()
        )
    }

    @Test
    fun `GIVEN wear and repeatable android compose previews WHEN scan result is dumped with default custom previews THEN scanFile finds all of them`() {
        val scanResultFile = assetsFilePath(
            fileName = ScanResultFileName.SCAN_RESULT_DUMPER_TEST,
            variantName = "debug"
        )
        val customPreviewsFile = assetsFilePath(
            fileName = "custom_previews.json",
            variantName = "debug"
        )
        scanResultFile.delete()
        customPreviewsFile.delete()
        assertFalse(scanResultFile.exists())

        try {
            ScanResultDumper()
                .setTargetSourceSet(Classpath(MAIN))
                .scanPackageTrees(*repeatablePreviewPackages)
                .dumpScanResultToFileInAssets(
                    scanFileName = ScanResultFileName.SCAN_RESULT_DUMPER_TEST,
                    variantName = "debug"
                )

            assertDumpedPreviewsMatchBuildTime(
                scanResultFile = scanResultFile,
                customPreviewsFile = customPreviewsFile,
                *repeatablePreviewPackages,
            )
        } finally {
            scanResultFile.delete()
            customPreviewsFile.delete()
        }
    }

    @Test
    fun `GIVEN custom assets directory WHEN dumping scan result to file in assets THEN custom_previews is also dumped in that directory`() {
        val customAssetsDir = Files.createTempDirectory("custom-assets-dir").toFile()
        val scanResultFile = File(customAssetsDir, ScanResultFileName.SCAN_RESULT_DUMPER_TEST)
        val customPreviewsFile = File(customAssetsDir, "custom_previews.json")
        val targetPackage = "sergio.sastre.composable.preview.scanner.android.multiplepreviewscrossmodule"

        try {
            ScanResultDumper()
                .setTargetSourceSet(Classpath(MAIN))
                .scanPackageTrees(targetPackage)
                .dumpScanResultToFileInAssets(
                    assetsDir = customAssetsDir,
                    scanFileName = ScanResultFileName.SCAN_RESULT_DUMPER_TEST,
                    packageTreesOfCustomPreviews = listOf(
                        "sergio.sastre.composable.preview.custompreviews"
                    )
                )

            assertTrue(
                "Expected ${scanResultFile.name} in custom assets dir (${customAssetsDir.absolutePath}), but it was not created",
                scanResultFile.exists()
            )
            assertTrue(
                "Expected custom_previews.json in custom assets dir (${customAssetsDir.absolutePath}), but it was not created",
                customPreviewsFile.exists()
            )
            assertDumpedPreviewsMatchBuildTime(
                scanResultFile = scanResultFile,
                customPreviewsFile = customPreviewsFile,
                targetPackage,
            )
        } finally {
            customAssetsDir.deleteRecursively()
        }
    }

    @Test
    fun `GIVEN wear and repeatable android compose previews WHEN scan result is dumped into custom assetsDir with default custom previews THEN scanFile finds all of them`() {
        val customAssetsDir = Files.createTempDirectory("custom-assets-dir").toFile()
        val scanResultFile = File(customAssetsDir, ScanResultFileName.SCAN_RESULT_DUMPER_TEST)
        val customPreviewsFile = File(customAssetsDir, "custom_previews.json")

        try {
            ScanResultDumper()
                .setTargetSourceSet(Classpath(MAIN))
                .scanPackageTrees(*repeatablePreviewPackages)
                .dumpScanResultToFileInAssets(
                    assetsDir = customAssetsDir,
                    scanFileName = ScanResultFileName.SCAN_RESULT_DUMPER_TEST,
                )

            assertDumpedPreviewsMatchBuildTime(
                scanResultFile = scanResultFile,
                customPreviewsFile = customPreviewsFile,
                *repeatablePreviewPackages,
            )
        } finally {
            customAssetsDir.deleteRecursively()
        }
    }

    @Test
    fun `GIVEN built-in and cross-module custom previews WHEN dumping with only custom preview package THEN scanFile still finds built-in and custom previews`() {
        val customAssetsDir = Files.createTempDirectory("custom-assets-dir").toFile()
        val scanResultFile = File(customAssetsDir, ScanResultFileName.SCAN_RESULT_DUMPER_TEST)
        val customPreviewsFile = File(customAssetsDir, "custom_previews.json")
        val targetPackages = arrayOf(
            *repeatablePreviewPackages,
            "sergio.sastre.composable.preview.scanner.android.multiplepreviewscrossmodule",
        )

        try {
            // WHEN
            ScanResultDumper()
                .setTargetSourceSet(Classpath(MAIN))
                .scanPackageTrees(*targetPackages)
                .dumpScanResultToFileInAssets(
                    assetsDir = customAssetsDir,
                    scanFileName = ScanResultFileName.SCAN_RESULT_DUMPER_TEST,
                    packageTreesOfCustomPreviews = listOf(
                        "sergio.sastre.composable.preview.custompreviews"
                    )
                )

            // THEN
            assertDumpedPreviewsMatchBuildTime(
                scanResultFile = scanResultFile,
                customPreviewsFile = customPreviewsFile,
                *targetPackages,
            )
        } finally {
            customAssetsDir.deleteRecursively()
        }
    }

    @Test
    fun `GIVEN packageTreesOfCustomPreviews is empty WHEN dumping scan result to file in assets THEN custom_previews is not created`() {
        val customAssetsDir = Files.createTempDirectory("custom-assets-dir").toFile()
        val scanResultFile = File(customAssetsDir, ScanResultFileName.SCAN_RESULT_DUMPER_TEST)
        val customPreviewsFile = File(customAssetsDir, "custom_previews.json")

        try {
            // WHEN
            ScanResultDumper()
                .setTargetSourceSet(Classpath(MAIN))
                .scanPackageTrees("sergio.sastre.composable.preview.scanner.android.androidvals")
                .dumpScanResultToFileInAssets(
                    assetsDir = customAssetsDir,
                    scanFileName = ScanResultFileName.SCAN_RESULT_DUMPER_TEST,
                    packageTreesOfCustomPreviews = emptyList(),
                )

            // THEN
            assertTrue(
                "Expected ${scanResultFile.name} in custom assets dir (${customAssetsDir.absolutePath}), but it was not created",
                scanResultFile.exists()
            )
            assertFalse(
                "Expected custom_previews.json not to be created when packageTreesOfCustomPreviews is empty",
                customPreviewsFile.exists()
            )
        } finally {
            customAssetsDir.deleteRecursively()
        }
    }

    @Test
    fun `GIVEN user_dir differs from module dir WHEN using Classpath(MAIN, rootDir) THEN ScanResultDumper finds all expected previews`() {
        val originalUserDir = System.getProperty("user.dir")
        val simulatedGradleRootDir = Files.createTempDirectory("simulated-gradle-root").toFile()
        val outputDir = Files.createTempDirectory("scan-output").toFile()
        val scanResultFile = File(outputDir, ScanResultFileName.SCAN_RESULT_DUMPER_TEST)
        val targetPackage = "sergio.sastre.composable.preview.scanner.android.androidvals"

        try {
            // GIVEN
            System.setProperty("user.dir", simulatedGradleRootDir.absolutePath)
            assertFalse(System.getProperty("user.dir") == originalUserDir )

            // WHEN
            ScanResultDumper()
                .setTargetSourceSet(Classpath(MAIN, rootDir = "$originalUserDir/build"))
                .scanPackageTrees(targetPackage)
                .dumpScanResultToFile(scanResultFile)

            // THEN
            assertTrue(scanResultFile.exists())

            val expectedPreviews = AndroidComposablePreviewScanner()
                .scanPackageTrees(targetPackage)
                .getPreviews()
            val previewsFromFile = AndroidComposablePreviewScanner()
                .scanFile(scanResultFile)
                .getPreviews()

            assertTrue(expectedPreviews.isNotEmpty())
            assertEquals(
                expectedPreviews.map { "${it.previewInfo}|${it.declaringClass}|${it.methodName}" }.sorted(),
                previewsFromFile.map { "${it.previewInfo}|${it.declaringClass}|${it.methodName}" }.sorted()
            )
        } finally {
            System.setProperty("user.dir", originalUserDir)
            simulatedGradleRootDir.deleteRecursively()
            outputDir.deleteRecursively()
        }
    }

    // Canonical path resolution catches equivalent relative paths and symlinks (e.g. "./custom_previews.json",
    // "link/custom_previews.json" where link -> .) that resolve to the same file as the default custom_previews.json.
    @Test
    fun `GIVEN scanFileName resolves to default custom_previews_json WHEN dumping scan result to file in assets THEN throws IllegalArgumentException before writing`(
        @TestParameter(
            "custom_previews.json",
            "./custom_previews.json",
            "sub/../custom_previews.json",
            "link/custom_previews.json",
        )
        collidingScanFileName: String
    ) {
        val customAssetsDir = Files.createTempDirectory("custom-assets-dir").toFile()
        Files.createSymbolicLink(customAssetsDir.toPath().resolve("link"), Paths.get("."))

        try {
            assertThrows(IllegalArgumentException::class.java) {
                ScanResultDumper()
                    .setTargetSourceSet(Classpath(MAIN))
                    .scanPackageTrees("sergio.sastre.composable.preview.scanner.android.androidvals")
                    .dumpScanResultToFileInAssets(
                        assetsDir = customAssetsDir,
                        scanFileName = collidingScanFileName,
                    )
            }
            assertTrue(
                "Expected no files to be written when scanFileName collides with customPreviewsFileName",
                customAssetsDir.listFiles()?.filterNot { it.name == "link" }.isNullOrEmpty()
            )
        } finally {
            customAssetsDir.deleteRecursively()
        }
    }

    @Test
    fun `GIVEN scanFileName contains a symlink followed by parent traversal to a distinct directory WHEN dumping scan result to file in assets THEN writes both files without collision`() {
        val customAssetsDir = Files.createTempDirectory("custom-assets-dir").toFile()
        val distinctParentDir = Files.createTempDirectory("distinct-parent-dir").toFile()
        val symlinkTargetDir = File(distinctParentDir, "sub").apply { mkdirs() }
        Files.createSymbolicLink(customAssetsDir.toPath().resolve("link"), symlinkTargetDir.toPath())

        val scanResultFile = File(distinctParentDir, "custom_previews.json")
        val customPreviewsFile = File(customAssetsDir, "custom_previews.json")

        try {
            ScanResultDumper()
                .setTargetSourceSet(Classpath(MAIN))
                .scanPackageTrees("sergio.sastre.composable.preview.scanner.android.androidvals")
                .dumpScanResultToFileInAssets(
                    assetsDir = customAssetsDir,
                    scanFileName = "link/../custom_previews.json",
                )

            assertTrue(scanResultFile.exists())
            assertTrue(customPreviewsFile.exists())
        } finally {
            customAssetsDir.deleteRecursively()
            distinctParentDir.deleteRecursively()
        }
    }

    @Test
    fun `GIVEN scanFileName is custom_previews_json and packageTreesOfCustomPreviews is empty WHEN dumping scan result to file in assets THEN succeeds`() {
        val customAssetsDir = Files.createTempDirectory("custom-assets-dir").toFile()
        val scanResultFile = File(customAssetsDir, "custom_previews.json")

        try {
            ScanResultDumper()
                .setTargetSourceSet(Classpath(MAIN))
                .scanPackageTrees("sergio.sastre.composable.preview.scanner.android.androidvals")
                .dumpScanResultToFileInAssets(
                    assetsDir = customAssetsDir,
                    scanFileName = "custom_previews.json",
                    packageTreesOfCustomPreviews = emptyList(),
                )

            assertTrue(scanResultFile.exists())
        } finally {
            customAssetsDir.deleteRecursively()
        }
    }
}