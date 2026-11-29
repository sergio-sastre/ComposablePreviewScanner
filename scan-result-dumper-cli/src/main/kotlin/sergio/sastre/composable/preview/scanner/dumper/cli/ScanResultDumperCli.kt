package sergio.sastre.composable.preview.scanner.dumper.cli

import sergio.sastre.composable.preview.scanner.core.annotations.RequiresShowStandardStreams
import sergio.sastre.composable.preview.scanner.core.scanner.config.classpath.Classpath
import sergio.sastre.composable.preview.scanner.core.scanner.config.classpath.SourceSet
import sergio.sastre.composable.preview.scanner.core.scanresult.dump.ScanResultDumper
import java.io.File

private data class DumpSpec(
    val sourceSet: SourceSet,
    val packageTree: String,
    val scanFileName: String,
    val customPreviewPackages: List<String>,
    val customPreviewsFileName: String,
)

private data class CliArgs(
    val specs: List<DumpSpec>,
    val customPreviewsClasspath: List<File>,
    val moduleBuildDir: String,
    val assetsDir: File,
)

@OptIn(RequiresShowStandardStreams::class)
fun main(args: Array<String>) {
    val cliArgs = parseArgs(args)
    require(cliArgs.specs.isNotEmpty()) {
        "At least one --spec <sourceSet>|<packageTree>|<scanFileName>|<commaSeparatedCustomPackages>|<customPreviewsFileName> argument is required"
    }

    cliArgs.specs.forEach { spec ->
        ScanResultDumper()
            .enableScanningLogs()
            .setExternalPreviewsClasspath(cliArgs.customPreviewsClasspath)
            .setTargetSourceSet(Classpath(sourceSet = spec.sourceSet, rootDir = cliArgs.moduleBuildDir))
            .scanPackageTrees(spec.packageTree)
            .dumpScanResultToFileInAssets(
                assetsDir = cliArgs.assetsDir,
                scanFileName = spec.scanFileName,
                packageTreesOfCustomPreviews = spec.customPreviewPackages,
                customPreviewsFileName = spec.customPreviewsFileName,
            )
    }
}

private fun parseArgs(args: Array<String>): CliArgs {
    val specs = mutableListOf<DumpSpec>()
    var customPreviewsClasspath: List<File> = emptyList()
    var moduleBuildDir = "${System.getProperty("user.dir")}/build"
    var assetsDir = File("${System.getProperty("user.dir")}/src/androidTest/assets")
    var index = 0
    while (index < args.size) {
        when (args[index]) {
            "--spec" -> {
                require(index + 1 < args.size) { "Missing value after --spec" }
                val parts = args[index + 1].split("|")
                require(parts.size == 5) {
                    "Invalid --spec format: '${args[index + 1]}'. Expected <sourceSet>|<packageTree>|<scanFileName>|<commaSeparatedCustomPackages>|<customPreviewsFileName>"
                }
                val customPackages = parts[3]
                    .split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                specs += DumpSpec(
                    sourceSet = SourceSet.valueOf(parts[0].trim()),
                    packageTree = parts[1].trim(),
                    scanFileName = parts[2].trim(),
                    customPreviewPackages = customPackages,
                    customPreviewsFileName = parts[4].trim(),
                )
                index += 2
            }

            "--custom-previews-classpath" -> {
                require(index + 1 < args.size) { "Missing value after --custom-previews-classpath" }
                customPreviewsClasspath = args[index + 1]
                    .split(File.pathSeparator)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .map(::File)
                index += 2
            }

            "--module-build-dir" -> {
                require(index + 1 < args.size) { "Missing value after --module-build-dir" }
                moduleBuildDir = args[index + 1].trim()
                index += 2
            }

            "--assets-dir" -> {
                require(index + 1 < args.size) { "Missing value after --assets-dir" }
                assetsDir = File(args[index + 1].trim())
                index += 2
            }

            else -> throw IllegalArgumentException("Unknown argument: ${args[index]}")
        }
    }
    return CliArgs(
        specs = specs,
        customPreviewsClasspath = customPreviewsClasspath,
        moduleBuildDir = moduleBuildDir,
        assetsDir = assetsDir,
    )
}
