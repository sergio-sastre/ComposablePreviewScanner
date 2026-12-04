package sergio.sastre.composable.preview.scanner.core.scanresult.dump

import io.github.classgraph.ClassGraph
import io.github.classgraph.ScanResult
import nonapi.io.github.classgraph.utils.VersionFinder
import sergio.sastre.composable.preview.scanner.core.scanner.config.classpath.Classpath
import sergio.sastre.composable.preview.scanner.core.scanresult.RequiresLargeHeap
import sergio.sastre.composable.preview.scanner.core.annotations.RequiresShowStandardStreams
import sergio.sastre.composable.preview.scanner.core.scanresult.logger.ScanResultLogger
import sergio.sastre.composable.preview.scanner.core.utils.assetsDirPath
import java.io.File
import java.io.FileNotFoundException

private val DEFAULT_CUSTOM_PREVIEWS_PACKAGES = listOf(
    "androidx.compose.ui.tooling.preview",
    "androidx.wear.compose.ui.tooling.preview",
)
private const val DEFAULT_CUSTOM_PREVIEWS_FILE_NAME = "custom_previews.json"

/**
 * Dumps the ScanResult of the target package trees into a file.
 *
 * WARNING: This is mainly intended for Instrumentation tests.
 * For that, one needs to create a unit test that dumps the Previews into a file, and that is
 * the purpose of this class
 */
class ScanResultDumper {
    private var updatedClassGraph = ClassGraph()
        .ignoreMethodVisibility()
        .enableClassInfo()
        .enableMethodInfo()
        .enableAnnotationInfo()
        .apply {
            // Otherwise Classgraph throws exception on Java 24+
            if (VersionFinder.JAVA_MAJOR_VERSION < 24) {
                enableMemoryMapping()
            }
        }

    private val scanResultLogger = ScanResultLogger()
    private var externalPreviewsClasspath: List<File> = emptyList()

    /**
     * Enables logging of the scanning process, like the time it takes to scan and dump the results among others
     */
    @RequiresShowStandardStreams
    fun enableScanningLogs() = apply {
        scanResultLogger.enableLogging(true)
    }

    /**
     * Overrides the classpath used to scan `packageTreesOfCustomPreviews` when dumping scan results.
     *
     * Required when running [ScanResultDumper] from a Gradle task whose buildscript classpath does not
     * include the target module's dependencies — even for built-in Compose and Wear multipreview
     * annotations (e.g. `@PreviewLightDark`, `@PreviewFontScale`, `@PreviewScreenSizes`,
     * `@WearPreviewDevices`), as well as custom preview annotations defined in other modules or libraries.
     */
    fun setExternalPreviewsClasspath(
        classpath: List<File>,
    ) = apply {
        externalPreviewsClasspath = classpath
    }

    /**
     * Prepares the dumper to find previews scanned from a Source Set like 'screenshotTest', 'androidTest', 'main' or a custom one via the given sourceSetClasspath
     * It uses compiled classes of that source set.
     * Check Classpath to find their locations under the /build folder of the corresponding module.
     *
     * Make sure those compiled classes exist and are up to date before scanning them.
     * For that you can execute ./gradlew :<module>:compile<variant><sourceSet>Kotlin,
     * for instance: ./gradlew :mymodule:compileReleaseScreenshotTestKotlin
     *
     * @param sourceSetClasspath the classpath pointing to the package where compiled classes of a Source Set are located
     */
    fun setTargetSourceSet(
        sourceSetClasspath: Classpath,
    ) = apply {
        val absolutePath =
            File(sourceSetClasspath.rootDir, sourceSetClasspath.packagePath).absolutePath
        updatedClassGraph.overrideClasspath(absolutePath)
        scanResultLogger.addSourceSetInfo(sourceSetClasspath)
    }

    @RequiresLargeHeap
    fun scanAllPackages(): ScanResultProcessor {
        scanResultLogger.useScanningSourceAllPackages()
        return ScanResultProcessor(updatedClassGraph.scan())
    }

    fun scanPackageTrees(vararg packages: String): ScanResultProcessor {
        updatedClassGraph = updatedClassGraph.acceptPackages(*packages)
        scanResultLogger.useScanningSourcePackageTrees(*packages)
        return ScanResultProcessor(updatedClassGraph.scan())
    }

    inner class ScanResultProcessor internal constructor(
        private val scanResult: ScanResult
    ) {

        private fun createDirectory(dir: File): File {
            if (!dir.exists()) {
                if (dir.mkdirs()) {
                    println("Assets Directory created: ${dir.absolutePath}")
                } else {
                    throw FileNotFoundException("Assets Directory has not been created: ${dir.absolutePath}")
                }
            }
            return dir
        }

        /**
         * Dumps the ScanResult of the target package trees for the given variantName (.e.g debug/release) into a file in assets,
         * so it can be read while executing instrumentation tests.
         *
         * @param scanFileName name of the file here the previews info is stored
         * @param variantName usually "debug" or "release" but could be any other custom buildType or flavour.
         * @param packageTreesOfCustomPreviews package where external previews (i.e. previews defined in another dependency or module)
         * different can be found.
         * In most cases, you just need the default "androidx.compose.ui.tooling.preview" package,
         * unless you see some custom-annotated-Previews missing, whose annotation packages should be added here.
         * @param customPreviewsFileName name of the file where the packageTreesOfCustomPreviews info is stored
         */
        @JvmOverloads
        fun dumpScanResultToFileInAssets(
            scanFileName: String,
            variantName: String = "",
            packageTreesOfCustomPreviews: List<String> = DEFAULT_CUSTOM_PREVIEWS_PACKAGES,
            customPreviewsFileName: String = DEFAULT_CUSTOM_PREVIEWS_FILE_NAME
        ): ScanResultProcessor = dumpScanResultToFileInAssets(
            assetsDir = assetsDirPath(variantName),
            scanFileName = scanFileName,
            packageTreesOfCustomPreviews = packageTreesOfCustomPreviews,
            customPreviewsFileName = customPreviewsFileName,
        )

        /**
         * Dumps the ScanResult of the target package trees into [assetsDir],
         * so it can be read while executing instrumentation tests even when the Gradle task's
         * working directory differs from the module directory or uses a custom assets directory.
         */
        @JvmOverloads
        fun dumpScanResultToFileInAssets(
            assetsDir: File,
            scanFileName: String,
            packageTreesOfCustomPreviews: List<String> = DEFAULT_CUSTOM_PREVIEWS_PACKAGES,
            customPreviewsFileName: String = DEFAULT_CUSTOM_PREVIEWS_FILE_NAME
        ): ScanResultProcessor = apply {
            if (packageTreesOfCustomPreviews.isNotEmpty()) {
                val basePath = assetsDir.toPath()
                require(
                    basePath.resolve(scanFileName).normalize() !=
                        basePath.resolve(customPreviewsFileName).normalize()
                ) {
                    "scanFileName ('$scanFileName') and customPreviewsFileName ('$customPreviewsFileName') must not resolve to the same file."
                }
            }
            scanResultLogger.measureDumpTime {
                createDirectory(assetsDir)

                val outputScanFile = File(assetsDir, scanFileName)
                outputScanFile.bufferedWriter().use { writer ->
                    writer.write(scanResult.toJSON())
                }
                scanResultLogger.addScanResultFileName(outputScanFile)

                if (packageTreesOfCustomPreviews.isNotEmpty()) {
                    val effectiveCustomPreviewPackages =
                        (DEFAULT_CUSTOM_PREVIEWS_PACKAGES + packageTreesOfCustomPreviews).distinct()
                    val customPreviewsScanResult = ClassGraph()
                        .apply {
                            if (externalPreviewsClasspath.isNotEmpty()) {
                                overrideClasspath(externalPreviewsClasspath)
                            }
                        }
                        .acceptPackages(*effectiveCustomPreviewPackages.toTypedArray())
                        .enableAnnotationInfo()
                        .scan()

                    val outputCustomPreviewsFile = File(assetsDir, customPreviewsFileName)
                    outputCustomPreviewsFile.bufferedWriter().use { writer ->
                        writer.write(customPreviewsScanResult.toJSON())
                    }
                    scanResultLogger.addCustomPreviewsFileName(outputCustomPreviewsFile)
                }
            }
            scanResultLogger.printFullInfoLog()
        }

        fun dumpScanResultToFile(
            outputFile: File
        ): ScanResultProcessor = apply {
            scanResultLogger.addScanResultFileName(outputFile)
            scanResultLogger.measureDumpTime {
                outputFile.bufferedWriter().use { writer ->
                    writer.write(scanResult.toJSON())
                }
            }
            scanResultLogger.printFullInfoLog()
        }
    }
}