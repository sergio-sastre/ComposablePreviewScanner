import java.io.File
import java.net.URI
import java.util.Locale

// ==============================================================================
// CONFIGURATION THRESHOLDS WITH PERCENTAGE TOLERANCE OFFSET
// ==============================================================================
fun readNumericProperty(name: String, default: Double): Double {
    val raw = project.findProperty(name) as? String ?: return default
    return raw.toDoubleOrNull() ?: throw GradleException("Property '$name' must be a number, but was '$raw'.")
}

fun Double.fmt(): String = String.format(Locale.US, "%.2f", this)
fun Double.fmt1(): String = String.format(Locale.US, "%.1f", this)

val baselineDir: File = File(project.projectDir, "baseline")

val activeRuntimeJdkVersion: Int = (project.findProperty("runtimeJdkVersion") as? String)
    ?.trim()
    ?.takeIf { it.isNotEmpty() }
    ?.toInt()
    ?: 17

val appendBenchmarkResults: Boolean = (project.findProperty("appendBenchmarkResults") as? String)
    ?.trim()
    ?.equals("true", ignoreCase = true)
    ?: false

data class BenchmarkThresholdConfig(
    val expectedScoreMs: Double,
    val improvementFloorScoreMs: Double,
    val maxAllowedScoreMs: Double,
    val expectedRamMb: Double,
    val improvementFloorRamMb: Double,
    val maxAllowedRamMb: Double,
    val tolerancePercent: Double
)

enum class BenchmarkGroup(
    val id: String,
    val title: String,
    val description: String,
    val reportFileName: String,
    val reportTitle: String,
    val order: Int
) {
    BUILD_TIME("build-time", "⚡ Build Time Scanner", "Full classpath scanning across all packages", "report-buildtime.html", "Build Time Scanner Benchmark Report", 1),
    MAIN_SOURCE_SET("main-source-set", "📁 Main Source Set Scanner", "Scans compiled classes of the main source set only (via setTargetSourceSet, excluding dependencies & test classpath)", "report-mainsourceset.html", "Main Source Set Benchmark Report", 2),
    JDK_COMPARISON("jdk-comparison", "☕ JDK Comparison (Memory Mapping ON vs OFF)", "Direct comparison of the same benchmark across JDK versions to measure ClassGraph enableMemoryMapping() impact", "report-jdk-comparison.html", "JDK Comparison Benchmark Report", 3);

    companion object {
        fun fromClassName(simpleClassName: String): BenchmarkGroup =
            if (simpleClassName.startsWith("MainSourceSet")) MAIN_SOURCE_SET else BUILD_TIME
    }
}

fun tolerancePercentFor(group: BenchmarkGroup, propKey: String): Double {
    val specific = (project.findProperty("tolerancePercent$propKey") as? String)?.toDoubleOrNull()
    if (specific != null) return specific

    val groupPropName = if (group == BenchmarkGroup.MAIN_SOURCE_SET) "tolerancePercentMainSourceSet" else "tolerancePercentBuildTime"
    val groupSpecific = (project.findProperty(groupPropName) as? String)?.toDoubleOrNull()
    if (groupSpecific != null) return groupSpecific

    val global = (project.findProperty("tolerancePercent") as? String)?.toDoubleOrNull()
    if (global != null) return global

    return when (group) {
        BenchmarkGroup.MAIN_SOURCE_SET -> 5.0
        BenchmarkGroup.BUILD_TIME, BenchmarkGroup.JDK_COMPARISON -> 8.0
    }
}

fun variantLabelFor(simpleClassName: String): String {
    val clean = simpleClassName.removeSuffix("Benchmark")
    val variantPart = clean
        .removePrefix("BuildTime")
        .removePrefix("MainSourceSet")
    return if (variantPart.isEmpty()) {
        "Include Private Previews"
    } else {
        variantPart.replace(Regex("(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])"), " ")
    }
}

fun thresholdConfigFor(simpleClassName: String, jdkVersion: Int = activeRuntimeJdkVersion): BenchmarkThresholdConfig {
    val group = BenchmarkGroup.fromClassName(simpleClassName)
    val defaultScore = when (group) {
        BenchmarkGroup.MAIN_SOURCE_SET -> readNumericProperty("expectedScoreMs", 85.0)
        BenchmarkGroup.BUILD_TIME, BenchmarkGroup.JDK_COMPARISON -> readNumericProperty("expectedBuildTimeScoreMs", 1400.0)
    }
    val defaultRam = when (group) {
        BenchmarkGroup.MAIN_SOURCE_SET -> readNumericProperty("expectedRamMb", 2.50)
        BenchmarkGroup.BUILD_TIME, BenchmarkGroup.JDK_COMPARISON -> readNumericProperty("expectedBuildTimeRamMb", 210.0)
    }

    val propKey = simpleClassName.removeSuffix("Benchmark")
    val scorePropNames = buildList {
        add("expected${propKey}Jdk${jdkVersion}ScoreMs")
        add("expected${propKey}ScoreMs")
        if (simpleClassName == "MainSourceSetBenchmark") add("expectedScoreMs")
        if (simpleClassName.contains("Filter")) add("expectedBuildTimePreviewIterationScoreMs")
        if (simpleClassName.contains("Iteration")) add("expectedBuildTimePreviewFiltersScoreMs")
    }
    val ramPropNames = buildList {
        add("expected${propKey}Jdk${jdkVersion}RamMb")
        add("expected${propKey}RamMb")
        if (simpleClassName == "MainSourceSetBenchmark") add("expectedRamMb")
        if (simpleClassName.contains("Filter")) add("expectedBuildTimePreviewIterationRamMb")
        if (simpleClassName.contains("Iteration")) add("expectedBuildTimePreviewFiltersRamMb")
    }

    val expScore = scorePropNames.firstNotNullOfOrNull { (project.findProperty(it) as? String)?.toDoubleOrNull() }
        ?: defaultScore
    val expRam = ramPropNames.firstNotNullOfOrNull { (project.findProperty(it) as? String)?.toDoubleOrNull() }
        ?: defaultRam

    val tolerance = tolerancePercentFor(group, propKey)

    val floorScore = expScore * (1.0 - tolerance / 100.0)
    val maxScore = listOf("maxAllowed${propKey}Jdk${jdkVersion}ScoreMs", "maxAllowed${propKey}ScoreMs")
        .firstNotNullOfOrNull { (project.findProperty(it) as? String)?.toDoubleOrNull() }
        ?: (expScore * (1.0 + tolerance / 100.0))
    val floorRam = expRam * (1.0 - tolerance / 100.0)
    val maxRam = listOf("maxAllowed${propKey}Jdk${jdkVersion}RamMb", "maxAllowed${propKey}RamMb")
        .firstNotNullOfOrNull { (project.findProperty(it) as? String)?.toDoubleOrNull() }
        ?: (expRam * (1.0 + tolerance / 100.0))

    return BenchmarkThresholdConfig(expScore, floorScore, maxScore, expRam, floorRam, maxRam, tolerance)
}

data class BaselineComparison(
    val verdict: String,
    val badgeClass: String,
    val delta: Double,
    val percent: Double,
    val summary: String
)

data class MedianIqrResult(
    val median: Double,
    val q1: Double,
    val q3: Double,
    val iqr: Double
) {
    fun overlaps(other: MedianIqrResult): Boolean =
        maxOf(q1, other.q1) <= minOf(q3, other.q3)
}

data class BenchmarkEntryResult(
    val fullName: String,
    val simpleClassName: String,
    val methodName: String,
    val score: Double,
    val scoreError: Double,
    val rawSpeedValues: List<Double>,
    val speedMedian: Double,
    val speedIqr: MedianIqrResult,
    val ramValues: List<Double>,
    val avgRam: Double,
    val ramMedian: Double,
    val ramIqr: MedianIqrResult,
    val thresholdConfig: BenchmarkThresholdConfig,
    val jdkVersion: Int = 17
) {
    val group: BenchmarkGroup get() = BenchmarkGroup.fromClassName(simpleClassName)
    val variantLabel: String get() = variantLabelFor(simpleClassName)
    val memoryMappingEnabled: Boolean get() = jdkVersion < 24
    val jdkBadgeLabel: String
        get() = if (memoryMappingEnabled) "JDK $jdkVersion · Memory Mapping ON" else "JDK $jdkVersion · Memory Mapping OFF"
    val baselineLookupKeys: List<String> get() = listOf("${simpleClassName}_jdk$jdkVersion", simpleClassName)
    val displayName: String get() = "$simpleClassName.$methodName"
    val speedPassed: Boolean get() = speedMedian <= thresholdConfig.maxAllowedScoreMs
    val ramPassed: Boolean get() = ramValues.isNotEmpty() && ramMedian <= thresholdConfig.maxAllowedRamMb
}

val isSavingBaseline: Boolean
    get() = gradle.startParameter.taskNames.any { it.contains("saveBaseline") } ||
            project.providers.gradleProperty("saveBaseline").isPresent

val generateBenchmarkHtmlReport = tasks.register("generateBenchmarkHtmlReport") {
    group = "Verification"
    description = "Generates an interactive Chart.js HTML report from the latest benchmark json results"
    dependsOn("mainBenchmark")
    onlyIf {
        val mainState = tasks.named("mainBenchmark").get().state
        val reportsDir = layout.buildDirectory.dir("reports/benchmarks").get().asFile
        (mainState.executed && mainState.failure == null) ||
            findLatestJsonReport(reportsDir) != null ||
            findRunSnapshotDirs(reportsDir).isNotEmpty()
    }
    doLast {
        val reportsDir = layout.buildDirectory.dir("reports/benchmarks").get().asFile
        buildHtmlReportFile(reportsDir)
    }
}

val verifyBenchmarkThreshold = tasks.register("verifyBenchmarkThreshold") {
    group = "Verification"
    description = "Fails the build if benchmark speed or allocated memory per scan exceeds configured thresholds"
    dependsOn("mainBenchmark")
    onlyIf {
        val mainState = tasks.named("mainBenchmark").get().state
        val reportsDir = layout.buildDirectory.dir("reports/benchmarks").get().asFile
        !isSavingBaseline && mainState.failure == null && findLatestJsonReport(reportsDir) != null
    }
    doLast {
        val reportsDir = layout.buildDirectory.dir("reports/benchmarks").get().asFile
        val jsonFile = findLatestJsonReport(reportsDir)
            ?: throw GradleException("No benchmark JSON report found in ${reportsDir.absolutePath}")
        checkPerformanceThreshold(jsonFile, reportsDir)
    }
}

fun currentGitInfo(): String = runCatching {
    val branch = java.lang.ProcessBuilder("git", "rev-parse", "--abbrev-ref", "HEAD")
        .directory(project.rootDir).start().inputStream.bufferedReader().readText().trim()
    val hash = java.lang.ProcessBuilder("git", "rev-parse", "--short", "HEAD")
        .directory(project.rootDir).start().inputStream.bufferedReader().readText().trim()
    "$branch@$hash"
}.getOrElse { "Saved Snapshot" }

val saveBaseline = tasks.register("saveBaseline") {
    group = "benchmark"
    description = "Saves the latest benchmark results and RAM metrics as the baseline for A/B comparison"
    dependsOn("benchmark")
    doLast {
        val reportsDir = layout.buildDirectory.dir("reports/benchmarks").get().asFile
        val jsonFile = findLatestJsonReport(reportsDir)
            ?: throw GradleException("No benchmark JSON report found to save as baseline.")
        baselineDir.mkdirs()
        jsonFile.copyTo(File(baselineDir, "main.json"), overwrite = true)
        reportsDir.listFiles { _, name -> name.startsWith("ram_") }?.forEach { file ->
            file.copyTo(File(baselineDir, file.name), overwrite = true)
        }
        val timestamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        val gitInfo = currentGitInfo()
        File(baselineDir, "baseline-meta.txt").writeText("$gitInfo | JDK $activeRuntimeJdkVersion ($timestamp)")

        println("\n=======================================================")
        println("💾 Benchmark Baseline Snapshot saved successfully!")
        println("• Location: file://${baselineDir.absolutePath}")
        println("• Reference: $gitInfo | JDK $activeRuntimeJdkVersion ($timestamp)")
        println("• Run any benchmark now to see A/B comparison diffs.")
        println("=======================================================\n")
    }
}

val clearBaseline = tasks.register("clearBaseline") {
    group = "benchmark"
    description = "Clears the saved benchmark reference baseline"
    doLast {
        if (baselineDir.exists()) {
            baselineDir.deleteRecursively()
            println("\n🗑️ Benchmark baseline snapshot cleared.\n")
        } else {
            println("\nNo benchmark baseline snapshot found to clear.\n")
        }
    }
}

afterEvaluate {
    listOf("mainBenchmarkCompile", "mainBenchmark").forEach { taskName ->
        tasks.named(taskName).configure {
            dependsOn(":tests:compileDebugKotlin", ":custompreviews:compileDebugKotlin")
        }
    }

    tasks.named("mainBenchmark").configure {
        doFirst {
            val reportsDir = layout.buildDirectory.dir("reports/benchmarks").get().asFile
            val runsDir = File(reportsDir, "runs")
            if (!appendBenchmarkResults && runsDir.exists()) {
                runsDir.deleteRecursively()
            }
            reportsDir.listFiles()?.forEach { child ->
                if (child.name == "main") {
                    child.deleteRecursively()
                } else if (child.isFile && (child.extension == "json" || child.name.startsWith("ram_"))) {
                    child.delete()
                }
            }
        }
        doLast {
            val reportsDir = layout.buildDirectory.dir("reports/benchmarks").get().asFile
            archiveCurrentRunSnapshot(reportsDir, activeRuntimeJdkVersion)
        }
        finalizedBy(generateBenchmarkHtmlReport, verifyBenchmarkThreshold)
    }
}

// ==============================================================================
// HELPER FUNCTIONS
// ==============================================================================
fun calculateMedianAndIqr(values: List<Double>): MedianIqrResult {
    if (values.isEmpty()) return MedianIqrResult(0.0, 0.0, 0.0, 0.0)
    val sorted = values.sorted()
    fun percentile(p: Double): Double {
        val index = p * (sorted.size - 1)
        val lower = Math.floor(index).toInt()
        val upper = Math.ceil(index).toInt()
        val weight = index - lower
        return if (lower == upper) sorted[lower] else sorted[lower] * (1.0 - weight) + sorted[upper] * weight
    }
    val median = percentile(0.50)
    val q1 = percentile(0.25)
    val q3 = percentile(0.75)
    return MedianIqrResult(median, q1, q3, q3 - q1)
}

fun evaluateBaselineComparison(
    candidateIqr: MedianIqrResult,
    baselineIqr: MedianIqrResult,
    noiseTolerancePercent: Double,
    unit: String,
    lowerLabel: String,
    higherLabel: String
): BaselineComparison {
    val candidateMedian = candidateIqr.median
    val baselineMedian = baselineIqr.median
    val delta = candidateMedian - baselineMedian
    val percent = if (baselineMedian > 0.0) (delta / baselineMedian) * 100.0 else 0.0
    val absPercent = Math.abs(percent)
    val sign = if (percent >= 0.0) "+" else ""
    val iqrOverlaps = candidateIqr.overlaps(baselineIqr)

    return when {
        absPercent <= noiseTolerancePercent -> BaselineComparison(
            verdict = "➖ NEUTRAL ($sign${percent.fmt()}%, within ±${noiseTolerancePercent.fmt1()}% noise)",
            badgeClass = "diff-neutral",
            delta = delta,
            percent = percent,
            summary = "➖ $sign${percent.fmt()}% vs baseline ${baselineMedian.fmt()}$unit (Within ±${noiseTolerancePercent.fmt1()}% noise)"
        )
        delta < 0.0 && !iqrOverlaps -> BaselineComparison(
            verdict = "🚀 CLEAR IMPROVEMENT ($lowerLabel by ${percent.fmt()}% | IQR [${candidateIqr.q1.fmt()}..${candidateIqr.q3.fmt()}] < base [${baselineIqr.q1.fmt()}..${baselineIqr.q3.fmt()}])",
            badgeClass = "diff-pass",
            delta = delta,
            percent = percent,
            summary = "🚀 Clear Improvement: ${percent.fmt()}% vs baseline ${baselineMedian.fmt()}$unit (IQR [${candidateIqr.q1.fmt()}..${candidateIqr.q3.fmt()}] < [${baselineIqr.q1.fmt()}..${baselineIqr.q3.fmt()}])"
        )
        delta < 0.0 -> BaselineComparison(
            verdict = "🌱 POSSIBLE IMPROVEMENT ($lowerLabel by ${percent.fmt()}%, but IQRs overlap [${candidateIqr.q1.fmt()}..${candidateIqr.q3.fmt()}] ∩ [${baselineIqr.q1.fmt()}..${baselineIqr.q3.fmt()}])",
            badgeClass = "diff-possible-pass",
            delta = delta,
            percent = percent,
            summary = "🌱 Possible Improvement: ${percent.fmt()}% vs baseline ${baselineMedian.fmt()}$unit (IQRs overlap)"
        )
        !iqrOverlaps -> BaselineComparison(
            verdict = "❌ CLEAR REGRESSION ($higherLabel by +${percent.fmt()}% | IQR [${candidateIqr.q1.fmt()}..${candidateIqr.q3.fmt()}] > base [${baselineIqr.q1.fmt()}..${baselineIqr.q3.fmt()}])",
            badgeClass = "diff-fail",
            delta = delta,
            percent = percent,
            summary = "❌ Clear Regression: +${percent.fmt()}% vs baseline ${baselineMedian.fmt()}$unit (IQR [${candidateIqr.q1.fmt()}..${candidateIqr.q3.fmt()}] > [${baselineIqr.q1.fmt()}..${baselineIqr.q3.fmt()}])"
        )
        else -> BaselineComparison(
            verdict = "⚠️ POSSIBLE REGRESSION ($higherLabel by +${percent.fmt()}%, but IQRs overlap [${candidateIqr.q1.fmt()}..${candidateIqr.q3.fmt()}] ∩ [${baselineIqr.q1.fmt()}..${baselineIqr.q3.fmt()}])",
            badgeClass = "diff-possible-fail",
            delta = delta,
            percent = percent,
            summary = "⚠️ Possible Regression: +${percent.fmt()}% vs baseline ${baselineMedian.fmt()}$unit (IQRs overlap)"
        )
    }
}

fun findLatestJsonReport(reportsDir: File): File? =
    reportsDir.walkTopDown()
        .onEnter { it.name != "runs" }
        .filter { it.extension == "json" && it.length() > 10 }
        .maxByOrNull { it.lastModified() }

fun findRunSnapshotDirs(reportsDir: File): List<Pair<Int, File>> {
    val runsDir = File(reportsDir, "runs")
    if (!runsDir.exists()) return emptyList()
    return runsDir.listFiles()
        ?.filter { it.isDirectory && it.name.startsWith("jdk") && File(it, "main.json").exists() }
        ?.mapNotNull { dir ->
            val jdk = dir.name.removePrefix("jdk").toIntOrNull() ?: return@mapNotNull null
            jdk to dir
        }
        ?.sortedBy { it.first }
        ?: emptyList()
}

fun archiveCurrentRunSnapshot(reportsDir: File, jdkVersion: Int) {
    val jsonFile = findLatestJsonReport(reportsDir) ?: return
    val targetDir = File(reportsDir, "runs/jdk$jdkVersion")
    if (targetDir.exists()) {
        targetDir.deleteRecursively()
    }
    targetDir.mkdirs()
    jsonFile.copyTo(File(targetDir, "main.json"), overwrite = true)
    reportsDir.listFiles { file -> file.isFile && file.name.startsWith("ram_") }?.forEach { file ->
        file.copyTo(File(targetDir, file.name), overwrite = true)
    }
}

fun loadAllRunEntries(reportsDir: File): List<BenchmarkEntryResult> {
    val snapshots = findRunSnapshotDirs(reportsDir)
    if (snapshots.isNotEmpty()) {
        return snapshots.flatMap { (jdkVersion, dir) ->
            parseBenchmarkEntries(File(dir, "main.json").readText(), dir, jdkVersion)
        }
    }
    val jsonFile = findLatestJsonReport(reportsDir)
        ?: throw GradleException("No benchmark JSON report found in ${reportsDir.absolutePath}")
    return parseBenchmarkEntries(jsonFile.readText(), reportsDir, activeRuntimeJdkVersion)
}

fun calculatePercentDiff(actual: Double, baseline: Double): String {
    if (baseline <= 0.0) return "N/A"
    val diff = ((actual - baseline) / baseline) * 100.0
    return "${if (diff >= 0.0) "+" else ""}${diff.fmt()}%"
}

fun loadBaselineEntries(): Pair<String?, Map<String, BenchmarkEntryResult>> {
    val jsonFile = File(baselineDir, "main.json")
    if (!jsonFile.exists() || (project.findProperty("compareBaseline") as? String) == "false") {
        return null to emptyMap()
    }
    val metaFile = File(baselineDir, "baseline-meta.txt")
    val meta = if (metaFile.exists()) metaFile.readText().trim() else "Saved Baseline"
    val entries = runCatching {
        parseBenchmarkEntries(jsonFile.readText(), baselineDir).associateBy { it.simpleClassName }
    }.getOrElse { emptyMap() }
    return meta to entries
}

fun parseBenchmarkEntries(
    jsonText: String,
    reportsDir: File,
    jdkVersion: Int = activeRuntimeJdkVersion
): List<BenchmarkEntryResult> {
    val entryRegex = Regex(
        """"benchmark"\s*:\s*"([^"]+)"[\s\S]*?"primaryMetric"\s*:\s*\{[\s\S]*?"score"\s*:\s*([^,\s{}]+)[\s\S]*?"rawData"\s*:\s*\[\s*\[([\d.,\s]+)\]\s*\]"""
    )
    val matches = entryRegex.findAll(jsonText).toList().ifEmpty {
        throw GradleException("Invalid benchmark report: no benchmark entries with 'primaryMetric.score' found.")
    }

    return matches.map { match ->
        val fullName = match.groupValues[1]
        val parts = fullName.split(".")
        val methodName = parts.lastOrNull() ?: fullName
        val simpleClassName = if (parts.size >= 2) parts[parts.size - 2] else fullName

        val rawToken = match.groupValues[2].trim()
        val score = rawToken.takeUnless { it.startsWith("\"") }?.toDoubleOrNull()
            ?: throw GradleException("Invalid benchmark report: 'primaryMetric.score' is invalid: $rawToken")
        if (!score.isFinite()) {
            throw GradleException("Invalid benchmark report: 'primaryMetric.score' must be finite: $score")
        }

        val scoreError = Regex(""""scoreError"\s*:\s*([^,\s{}]+)""").find(match.value)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0

        val rawSpeedValues = match.groupValues[3].split(",").mapNotNull { it.trim().toDoubleOrNull() }
        val speedIqrResult = calculateMedianAndIqr(rawSpeedValues)
        val speedMedian = if (rawSpeedValues.isNotEmpty()) speedIqrResult.median else score

        val ramFile = listOf("ram_usage_$simpleClassName.txt", "ram_usage.txt")
            .map { File(reportsDir, it) }
            .firstOrNull { it.exists() }

        val ramValues = ramFile?.readLines()
            ?.mapNotNull { it.trim().toDoubleOrNull() }
            ?.takeLast(rawSpeedValues.size.coerceAtLeast(1))
            ?: emptyList()

        val ramIqrResult = calculateMedianAndIqr(ramValues)
        val ramMedian = if (ramValues.isNotEmpty()) ramIqrResult.median else 0.0

        BenchmarkEntryResult(
            fullName = fullName,
            simpleClassName = simpleClassName,
            methodName = methodName,
            score = score,
            scoreError = scoreError,
            rawSpeedValues = rawSpeedValues,
            speedMedian = speedMedian,
            speedIqr = speedIqrResult,
            ramValues = ramValues,
            avgRam = ramValues.takeIf { it.isNotEmpty() }?.average() ?: 0.0,
            ramMedian = ramMedian,
            ramIqr = ramIqrResult,
            thresholdConfig = thresholdConfigFor(simpleClassName, jdkVersion),
            jdkVersion = jdkVersion
        )
    }
}

fun checkPerformanceThreshold(jsonFile: File, reportsDir: File) {
    val entries = parseBenchmarkEntries(jsonFile.readText(), reportsDir, activeRuntimeJdkVersion)
    val (baselineMeta, baselineMap) = loadBaselineEntries()
    val errors = mutableListOf<String>()

    val speedNoisePercent = readNumericProperty("speedNoisePercent", 5.0)
    val ramNoisePercent = readNumericProperty("ramNoisePercent", 3.0)

    println("\n=======================================================")
    val mmapStatus = if (activeRuntimeJdkVersion < 24) "Memory Mapping ON" else "Memory Mapping OFF"
    println("🔍 Performance Threshold Verification [JDK $activeRuntimeJdkVersion · $mmapStatus] (Median & IQR vs Static Ceiling):")
    if (baselineMeta != null) {
        println("⚖️ Active A/B Comparison vs Saved Baseline Snapshot: $baselineMeta")
    }

    entries.groupBy { it.group }.toSortedMap(compareBy { it.order }).forEach { (group, groupEntries) ->
        println("\n=======================================================")
        println("${group.title} (${group.description})")
        println("=======================================================")

        groupEntries.forEachIndexed { index, entry ->
            if (index > 0) println("-------------------------------------------------------")
            val cfg = entry.thresholdConfig
            if (entry.ramValues.isEmpty()) {
                throw GradleException("No valid allocated memory samples found for ${entry.displayName} in ${reportsDir.absolutePath}")
            }

            val speedDiff = calculatePercentDiff(entry.speedMedian, cfg.expectedScoreMs)
            val ramDiff = calculatePercentDiff(entry.ramMedian, cfg.expectedRamMb)
            val speedMargin = cfg.maxAllowedScoreMs - entry.speedMedian
            val ramMargin = cfg.maxAllowedRamMb - entry.ramMedian

            val speedStatus = when {
                !entry.speedPassed -> "❌ FAILS BUILD (exceeded ceiling of ${cfg.maxAllowedScoreMs.fmt()} ms by +${(-speedMargin).fmt()} ms)"
                entry.speedMedian < cfg.improvementFloorScoreMs -> "🚀 POSSIBLE IMPROVEMENT (< ${cfg.improvementFloorScoreMs.fmt()} ms floor | safe margin: +${speedMargin.fmt()} ms)"
                else -> "✅ WITHIN TARGET BAND (fails if > ${cfg.maxAllowedScoreMs.fmt()} ms | safe margin: +${speedMargin.fmt()} ms)"
            }
            val ramStatus = when {
                !entry.ramPassed -> "❌ FAILS BUILD (exceeded ceiling of ${cfg.maxAllowedRamMb.fmt()} MB by +${(-ramMargin).fmt()} MB)"
                entry.ramMedian < cfg.improvementFloorRamMb -> "🚀 POSSIBLE IMPROVEMENT (< ${cfg.improvementFloorRamMb.fmt()} MB floor | safe margin: +${ramMargin.fmt()} MB)"
                else -> "✅ WITHIN TARGET BAND (fails if > ${cfg.maxAllowedRamMb.fmt()} MB | safe margin: +${ramMargin.fmt()} MB)"
            }

            println("📌 Benchmark: ${entry.displayName} [${entry.variantLabel} | ${entry.jdkBadgeLabel}]")
            println("• Speed Threshold: Target = ${cfg.expectedScoreMs.fmt()} ms (±${cfg.tolerancePercent.fmt1()}%) | Improvement < ${cfg.improvementFloorScoreMs.fmt()} ms | Fail > ${cfg.maxAllowedScoreMs.fmt()} ms")
            println("• Actual Speed:    ${entry.speedMedian.fmt()} ms (IQR: [${entry.speedIqr.q1.fmt()}..${entry.speedIqr.q3.fmt()}] ms | Raw Avg: ${entry.score.fmt()} ms ± ${entry.scoreError.fmt()} ms) [$speedDiff vs target] -> $speedStatus")
            println("• Alloc Threshold: Target = ${cfg.expectedRamMb.fmt()} MB (±${cfg.tolerancePercent.fmt1()}%) | Improvement < ${cfg.improvementFloorRamMb.fmt()} MB | Fail > ${cfg.maxAllowedRamMb.fmt()} MB")
            println("• Actual Alloc:    ${entry.ramMedian.fmt()} MB (IQR: [${entry.ramIqr.q1.fmt()}..${entry.ramIqr.q3.fmt()}] MB | Raw Avg: ${entry.avgRam.fmt()} MB) [$ramDiff vs target] -> $ramStatus")

            val baselineEntry = entry.baselineLookupKeys.firstNotNullOfOrNull { baselineMap[it] }
            if (baselineEntry != null) {
                val speedComp = evaluateBaselineComparison(
                    candidateIqr = entry.speedIqr,
                    baselineIqr = baselineEntry.speedIqr,
                    noiseTolerancePercent = speedNoisePercent,
                    unit = " ms",
                    lowerLabel = "FASTER",
                    higherLabel = "SLOWER"
                )

                val ramComp = evaluateBaselineComparison(
                    candidateIqr = entry.ramIqr,
                    baselineIqr = baselineEntry.ramIqr,
                    noiseTolerancePercent = ramNoisePercent,
                    unit = " MB",
                    lowerLabel = "LOWER",
                    higherLabel = "HIGHER"
                )

                println("  ↳ ⚖️ A/B Diff vs Baseline ($baselineMeta):")
                println("     Speed: ${baselineEntry.speedMedian.fmt()} ms ──> ${entry.speedMedian.fmt()} ms  [${speedComp.verdict}]")
                println("     Alloc: ${baselineEntry.ramMedian.fmt()} MB ──> ${entry.ramMedian.fmt()} MB  [${ramComp.verdict}]")
            }

            if (!entry.speedPassed) {
                errors.add("[${entry.displayName}] Median speed (${entry.speedMedian.fmt()} ms, $speedDiff vs static target ${cfg.expectedScoreMs.fmt()} ms) exceeded max allowed ceiling of ${cfg.maxAllowedScoreMs.fmt()} ms")
            }
            if (!entry.ramPassed) {
                errors.add("[${entry.displayName}] Median allocated memory per scan (${entry.ramMedian.fmt()} MB, $ramDiff vs static target ${cfg.expectedRamMb.fmt()} MB) exceeded max allowed ceiling of ${cfg.maxAllowedRamMb.fmt()} MB")
            }
        }
    }

    if (errors.isNotEmpty()) {
        println("\n=======================================================")
        println("❌ Benchmark FAILED! Threshold exceeded.")
        println("=======================================================")
        println(errors.joinToString("\n• ", prefix = "• "))
        println()
        throw GradleException("Benchmark Failed! ${errors.joinToString(" & ")}")
    } else {
        println("\n=======================================================")
        println("✅ All Performance Checks Passed!")
        println("=======================================================\n")
    }
}

fun buildReportSections(entries: List<BenchmarkEntryResult>): List<Pair<BenchmarkGroup, List<BenchmarkEntryResult>>> {
    val entriesByClass = entries.groupBy { it.simpleClassName }
    val multiJdkClasses = entriesByClass.filterValues { list -> list.map { it.jdkVersion }.distinct().size > 1 }
    val primaryJdkByClass = entriesByClass.mapValues { (_, list) -> list.minOf { it.jdkVersion } }

    val standardEntries = entries.filter { entry ->
        entry.simpleClassName !in multiJdkClasses || entry.jdkVersion == primaryJdkByClass[entry.simpleClassName]
    }
    val sections = standardEntries
        .groupBy { it.group }
        .toList()
        .sortedBy { it.first.order }
        .toMutableList()

    if (multiJdkClasses.isNotEmpty()) {
        val comparisonEntries = multiJdkClasses.values
            .flatten()
            .sortedWith(compareBy<BenchmarkEntryResult> { it.simpleClassName }.thenBy { it.jdkVersion })
        sections.add(BenchmarkGroup.JDK_COMPARISON to comparisonEntries)
    }

    return sections
}

// ==============================================================================
// HTML REPORT RENDERING
// ==============================================================================
fun htmlId(raw: String): String = raw.replace(Regex("[^A-Za-z0-9_-]"), "-")

fun escapeHtml(raw: String): String = raw
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
    .replace("\"", "&quot;")

fun jsNum(value: Double): String = String.format(Locale.US, "%.4f", value)
fun jsNumbers(values: List<Double>): String = values.joinToString(",", "[", "]") { jsNum(it) }
fun jsNumberOrNull(value: Double?): String = value?.let { jsNum(it) } ?: "null"
fun jsString(raw: String): String = "'" + raw
    .replace("\\", "\\\\")
    .replace("'", "\\'")
    .replace("\n", "\\n")
    .replace("</", "<\\/") + "'"

fun Double.pctIn(min: Double, max: Double): Double =
    if (max <= min) 50.0 else ((this - min) / (max - min) * 100.0).coerceIn(0.0, 100.0)

fun Double.signed(): String = (if (this >= 0.0) "+" else "") + this.fmt()

fun jdkTagClass(entry: BenchmarkEntryResult): String =
    if (entry.memoryMappingEnabled) "chip jdk-tag" else "chip jdk-tag jdk-no-mmap"

fun variantTagClass(entry: BenchmarkEntryResult): String =
    if (entry.variantLabel.contains("Filter", ignoreCase = true) || entry.variantLabel.contains("Iteration", ignoreCase = true)) {
        "chip variant-tag variant-iteration"
    } else {
        "chip variant-tag"
    }

fun statusChipHtml(status: String): String = when (status) {
    "fail" -> """<span class="chip status-chip fail">✕ Threshold exceeded</span>"""
    "warn" -> """<span class="chip status-chip warn">⚠ Regression vs baseline</span>"""
    else -> """<span class="chip status-chip pass">✓ Within thresholds</span>"""
}

fun detailRow(label: String, value: String): String =
    """<li><span>$label</span><strong>$value</strong></li>"""

fun sparklineSvg(values: List<Double>, colorVar: String, width: Int = 96, height: Int = 26): String {
    if (values.size < 2) return ""
    val min = values.minOrNull() ?: 0.0
    val max = values.maxOrNull() ?: 0.0
    val range = max - min
    val stepX = (width - 4).toDouble() / (values.size - 1)
    val points = values.mapIndexed { i, v ->
        val x = 2.0 + i * stepX
        val y = if (range <= 0.0) height / 2.0 else 2.0 + (height - 4) * (1.0 - (v - min) / range)
        "${x.fmt()},${y.fmt()}"
    }.joinToString(" ")
    return """<svg class="sparkline" width="$width" height="$height" viewBox="0 0 $width $height" aria-hidden="true"><polyline style="stroke: var($colorVar)" points="$points"/></svg>"""
}

/**
 * Horizontal bullet chart: shaded bands for improvement / target / fail zones,
 * a diamond marker for the median, a thin bar for the IQR and ticks for target & baseline.
 */
fun bulletChartHtml(
    median: Double,
    iqr: MedianIqrResult,
    floor: Double,
    target: Double,
    ceiling: Double,
    baseline: Double?,
    unit: String,
    accentVar: String
): String {
    val low = listOfNotNull(floor * 0.85, iqr.q1 * 0.95, median * 0.95, baseline?.times(0.95)).minOrNull()?.coerceAtLeast(0.0) ?: 0.0
    val high = listOfNotNull(ceiling * 1.15, iqr.q3 * 1.05, median * 1.05, baseline?.times(1.05)).maxOrNull() ?: 1.0
    val floorPct = floor.pctIn(low, high)
    val ceilPct = ceiling.pctIn(low, high)
    val q1Pct = iqr.q1.pctIn(low, high)
    val q3Pct = iqr.q3.pctIn(low, high)
    val baselineTick = baseline?.let {
        """<div class="bullet-tick tick-baseline" style="left:${it.pctIn(low, high).fmt()}%" title="Baseline median: ${it.fmt()} $unit"></div>"""
    } ?: ""
    val baselineLegend = baseline?.let { """<span><i class="lg lg-baseline"></i>Baseline ${it.fmt()}</span>""" } ?: ""
    val title = escapeHtml("Median ${median.fmt()} $unit · IQR [${iqr.q1.fmt()}..${iqr.q3.fmt()}] · Target ${target.fmt()} · Improvement < ${floor.fmt()} · Fail > ${ceiling.fmt()}")
    return """
        <div class="bullet" title="$title">
          <div class="bullet-track">
            <div class="bullet-band band-improve" style="left:0%;width:${floorPct.fmt()}%"></div>
            <div class="bullet-band band-target" style="left:${floorPct.fmt()}%;width:${(ceilPct - floorPct).fmt()}%"></div>
            <div class="bullet-band band-fail" style="left:${ceilPct.fmt()}%;width:${(100.0 - ceilPct).fmt()}%"></div>
            <div class="bullet-iqr" style="left:${q1Pct.fmt()}%;width:${maxOf(q3Pct - q1Pct, 0.8).fmt()}%;background:var($accentVar)"></div>
            <div class="bullet-tick tick-target" style="left:${target.pctIn(low, high).fmt()}%"></div>
            $baselineTick
            <div class="bullet-marker" style="left:${median.pctIn(low, high).fmt()}%;background:var($accentVar)"></div>
          </div>
          <div class="bullet-scale"><span>${low.fmt()} $unit</span><span>${high.fmt()} $unit</span></div>
          <div class="bullet-legend">
            <span><i class="lg lg-improve"></i>Improvement &lt; ${floor.fmt()}</span>
            <span><i class="lg lg-target"></i>Target ${target.fmt()}</span>
            <span><i class="lg lg-fail"></i>Fail &gt; ${ceiling.fmt()}</span>
            $baselineLegend
          </div>
        </div>
    """
}

data class DumbbellPoint(val label: String, val value: Double, val colorVar: String, val isWinner: Boolean)

/** Two dots on a shared axis connected by a line, with the gap labelled in the middle. */
fun dumbbellHtml(base: DumbbellPoint, target: DumbbellPoint, unit: String, deltaText: String): String {
    val lo = minOf(base.value, target.value)
    val hi = maxOf(base.value, target.value)
    val pad = (hi - lo) * 0.6 + hi * 0.01
    val min = lo - pad
    val max = hi + pad
    val pBase = base.value.pctIn(min, max)
    val pTarget = target.value.pctIn(min, max)
    val (leftColor, rightColor) = if (pBase <= pTarget) base.colorVar to target.colorVar else target.colorVar to base.colorVar
    val left = minOf(pBase, pTarget)
    val width = kotlin.math.abs(pTarget - pBase)
    val mid = (pBase + pTarget) / 2.0
    fun dotClass(p: DumbbellPoint) = if (p.isWinner) "dumbbell-dot winner" else "dumbbell-dot"
    return """
        <div class="dumbbell">
          <div class="dumbbell-track">
            <div class="dumbbell-axis"></div>
            <div class="dumbbell-line" style="left:${left.fmt()}%;width:${width.fmt()}%;background:linear-gradient(90deg, var($leftColor), var($rightColor))"></div>
            <div class="${dotClass(base)}" style="left:${pBase.fmt()}%;background:var(${base.colorVar})"></div>
            <div class="dumbbell-label top" style="left:${pBase.fmt()}%"><strong>${base.value.fmt()} $unit</strong><span>${base.label}${if (base.isWinner) " 🏆" else ""}</span></div>
            <div class="${dotClass(target)}" style="left:${pTarget.fmt()}%;background:var(${target.colorVar})"></div>
            <div class="dumbbell-label bottom" style="left:${pTarget.fmt()}%"><span>${target.label}${if (target.isWinner) " 🏆" else ""}</span><strong>${target.value.fmt()} $unit</strong></div>
            <div class="dumbbell-delta" style="left:${mid.fmt()}%">$deltaText</div>
          </div>
        </div>
    """
}

fun renderReportHtml(
    entries: List<BenchmarkEntryResult>,
    chartJsScriptSrc: String,
    reportTitle: String,
    filterGroupId: String? = null,
    baselineMap: Map<String, BenchmarkEntryResult> = emptyMap(),
    baselineMeta: String? = null
): String {
    val allSections = buildReportSections(entries)
    val grouped = if (filterGroupId != null) allSections.filter { it.first.id == filterGroupId } else allSections
    val displayedEntries = grouped.flatMap { it.second }.distinctBy { it.simpleClassName to it.jdkVersion }
    val allPassed = displayedEntries.all { it.speedPassed && it.ramPassed }

    val speedNoisePercent = readNumericProperty("speedNoisePercent", 5.0)
    val ramNoisePercent = readNumericProperty("ramNoisePercent", 3.0)

    val sectionsHtml = StringBuilder()
    val chartsJs = StringBuilder()
    val insightsJs = StringBuilder()
    var chartIdx = 0

    fun entryKey(e: BenchmarkEntryResult) = e.simpleClassName to e.jdkVersion
    fun standardAnchor(e: BenchmarkEntryResult) = "b-${htmlId(e.simpleClassName)}-jdk${e.jdkVersion}"
    fun comparisonAnchor(e: BenchmarkEntryResult) = "cmp-${htmlId(e.simpleClassName)}"
    fun baselineFor(e: BenchmarkEntryResult) = e.baselineLookupKeys.firstNotNullOfOrNull { baselineMap[it] }
    fun speedCompFor(e: BenchmarkEntryResult, b: BenchmarkEntryResult?) =
        b?.let { evaluateBaselineComparison(e.speedIqr, it.speedIqr, speedNoisePercent, " ms", "FASTER", "SLOWER") }
    fun ramCompFor(e: BenchmarkEntryResult, b: BenchmarkEntryResult?) =
        b?.let { evaluateBaselineComparison(e.ramIqr, it.ramIqr, ramNoisePercent, " MB", "LOWER", "HIGHER") }
    fun statusFor(e: BenchmarkEntryResult): String {
        if (!e.speedPassed || !e.ramPassed) return "fail"
        val b = baselineFor(e)
        val regressed = listOfNotNull(speedCompFor(e, b), ramCompFor(e, b)).any { it.badgeClass == "diff-fail" }
        return if (regressed) "warn" else "pass"
    }

    val standardKeys = grouped
        .filter { it.first != BenchmarkGroup.JDK_COMPARISON }
        .flatMap { it.second }
        .map { entryKey(it) }
        .toSet()
    val groupsByKey: Map<Pair<String, Int>, List<String>> = grouped
        .flatMap { (g, list) -> list.map { entryKey(it) to g.id } }
        .groupBy({ it.first }, { it.second })

    // --------------------------------------------------------------------------
    // Standard benchmark card
    // --------------------------------------------------------------------------
    fun renderStandardItem(entry: BenchmarkEntryResult) {
        val idx = chartIdx++
        val cfg = entry.thresholdConfig
        val baselineEntry = baselineFor(entry)
        val speedComp = speedCompFor(entry, baselineEntry)
        val ramComp = ramCompFor(entry, baselineEntry)
        val speedDiff = calculatePercentDiff(entry.speedMedian, cfg.expectedScoreMs)
        val ramDiff = if (entry.ramValues.isEmpty()) "N/A" else calculatePercentDiff(entry.ramMedian, cfg.expectedRamMb)
        val status = statusFor(entry)

        val speedBadge = speedComp?.let { it.badgeClass to it.summary } ?: when {
            !entry.speedPassed -> "diff-fail" to "✕ $speedDiff vs target (${cfg.expectedScoreMs.fmt()} ms)"
            entry.speedMedian < cfg.improvementFloorScoreMs -> "diff-pass" to "↗ Improvement: $speedDiff vs target (${cfg.expectedScoreMs.fmt()} ms)"
            else -> "diff-neutral" to "✓ $speedDiff vs target (${cfg.expectedScoreMs.fmt()} ms)"
        }
        val ramBadge = ramComp?.let { it.badgeClass to it.summary } ?: when {
            !entry.ramPassed -> "diff-fail" to "✕ $ramDiff vs target (${cfg.expectedRamMb.fmt()} MB)"
            entry.ramMedian < cfg.improvementFloorRamMb -> "diff-pass" to "↗ Improvement: $ramDiff vs target (${cfg.expectedRamMb.fmt()} MB)"
            else -> "diff-neutral" to "✓ $ramDiff vs target (${cfg.expectedRamMb.fmt()} MB)"
        }

        val speedBaselineRows = if (baselineEntry != null && speedComp != null) {
            detailRow("Baseline median", "${baselineEntry.speedMedian.fmt()} ms") +
                """<li class="verdict">${escapeHtml(speedComp.verdict)}</li>"""
        } else ""
        val ramBaselineRows = if (baselineEntry != null && ramComp != null) {
            detailRow("Baseline median", "${baselineEntry.ramMedian.fmt()} MB") +
                """<li class="verdict">${escapeHtml(ramComp.verdict)}</li>"""
        } else ""

        sectionsHtml.append(
            """
            <article class="benchmark-item status-$status" id="${standardAnchor(entry)}">
              <div class="benchmark-header">
                <h3 class="benchmark-name">${entry.displayName}</h3>
                <div class="badge-group">
                  ${statusChipHtml(status)}
                  <span class="${jdkTagClass(entry)}">${entry.jdkBadgeLabel}</span>
                  <span class="${variantTagClass(entry)}">${entry.variantLabel}</span>
                </div>
              </div>
              <div class="grid">
                <div class="metric-card metric-speed">
                  <div class="metric-head">
                    <div class="metric-head-left">
                      <h4>⚡ Execution Speed</h4>
                      <div class="metric-sub-row">
                        <span class="metric-sub">Median · IQR ${entry.speedIqr.q1.fmt()} – ${entry.speedIqr.q3.fmt()} ms</span>
                        <button type="button" class="iqr-help-btn" onclick="openIqrInspector('speed_$idx', this)" title="Interpret this Median &amp; IQR" aria-label="Interpret Speed Median and IQR">?</button>
                      </div>
                    </div>
                    <div class="metric-head-right">
                      <div class="metric-value">${entry.speedMedian.fmt()}<small> ms/op</small></div>
                      <div class="diff-tag ${speedBadge.first}">${escapeHtml(speedBadge.second)}</div>
                    </div>
                  </div>
                  ${bulletChartHtml(entry.speedMedian, entry.speedIqr, cfg.improvementFloorScoreMs, cfg.expectedScoreMs, cfg.maxAllowedScoreMs, baselineEntry?.speedMedian, "ms", "--speed")}
                  <div class="chart-toolbar">
                    <span class="chart-toolbar-label">Iteration trend</span>
                    <button type="button" class="chart-mode-btn" aria-pressed="false" onclick="toggleChartSummary('speedChart_$idx', this)" title="Show only IQR, Median, and Fail ceiling">IQR · Median only</button>
                  </div>
                  <div class="chart-wrap"><canvas id="speedChart_$idx"></canvas></div>
                </div>
                <div class="metric-card metric-mem">
                  <div class="metric-head">
                    <div class="metric-head-left">
                      <h4>💾 Allocated Memory</h4>
                      <div class="metric-sub-row">
                        <span class="metric-sub">Median · IQR ${entry.ramIqr.q1.fmt()} – ${entry.ramIqr.q3.fmt()} MB</span>
                        <button type="button" class="iqr-help-btn" onclick="openIqrInspector('ram_$idx', this)" title="Interpret this Median &amp; IQR" aria-label="Interpret Allocated Memory Median and IQR">?</button>
                      </div>
                    </div>
                    <div class="metric-head-right">
                      <div class="metric-value">${if (entry.ramValues.isEmpty()) "N/A" else entry.ramMedian.fmt()}<small> MB/scan</small></div>
                      <div class="diff-tag ${ramBadge.first}">${escapeHtml(ramBadge.second)}</div>
                    </div>
                  </div>
                  ${bulletChartHtml(entry.ramMedian, entry.ramIqr, cfg.improvementFloorRamMb, cfg.expectedRamMb, cfg.maxAllowedRamMb, baselineEntry?.ramMedian, "MB", "--mem")}
                  <div class="chart-toolbar">
                    <span class="chart-toolbar-label">Iteration trend</span>
                    <button type="button" class="chart-mode-btn" aria-pressed="false" onclick="toggleChartSummary('ramChart_$idx', this)" title="Show only IQR, Median, and Fail ceiling">IQR · Median only</button>
                  </div>
                  <div class="chart-wrap"><canvas id="ramChart_$idx"></canvas></div>
                </div>
              </div>
              <details class="details">
                <summary>Thresholds &amp; statistics</summary>
                <div class="details-grid">
                  <div>
                    <h5>⚡ Speed</h5>
                    <ul>
                      ${detailRow("Target", "${cfg.expectedScoreMs.fmt()} ms (±${cfg.tolerancePercent.fmt1()}%)")}
                      ${detailRow("Improvement floor", "&lt; ${cfg.improvementFloorScoreMs.fmt()} ms")}
                      ${detailRow("Fail ceiling", "&gt; ${cfg.maxAllowedScoreMs.fmt()} ms")}
                      ${detailRow("Margin to ceiling", "${(cfg.maxAllowedScoreMs - entry.speedMedian).signed()} ms")}
                      ${detailRow("Median vs target", speedDiff)}
                      ${detailRow("Raw average", "${entry.score.fmt()} ± ${entry.scoreError.fmt()} ms")}
                      ${detailRow("Iterations", "${entry.rawSpeedValues.size}")}
                      $speedBaselineRows
                    </ul>
                  </div>
                  <div>
                    <h5>💾 Allocated memory</h5>
                    <ul>
                      ${detailRow("Target", "${cfg.expectedRamMb.fmt()} MB (±${cfg.tolerancePercent.fmt1()}%)")}
                      ${detailRow("Improvement floor", "&lt; ${cfg.improvementFloorRamMb.fmt()} MB")}
                      ${detailRow("Fail ceiling", "&gt; ${cfg.maxAllowedRamMb.fmt()} MB")}
                      ${detailRow("Margin to ceiling", "${(cfg.maxAllowedRamMb - entry.ramMedian).signed()} MB")}
                      ${detailRow("Median vs target", ramDiff)}
                      ${detailRow("Raw average", "${entry.avgRam.fmt()} MB")}
                      ${detailRow("Samples", "${entry.ramValues.size}")}
                      $ramBaselineRows
                    </ul>
                  </div>
                </div>
              </details>
            </article>
            """
        ).append("\n")

        chartsJs.append(
            "metricChart('speedChart_$idx', { label: 'Speed per iteration', unit: 'ms', colorVar: '--speed', " +
                "values: ${jsNumbers(entry.rawSpeedValues)}, median: ${jsNum(entry.speedMedian)}, q1: ${jsNum(entry.speedIqr.q1)}, q3: ${jsNum(entry.speedIqr.q3)}, " +
                "ceiling: ${jsNum(cfg.maxAllowedScoreMs)}, baseline: ${jsNumberOrNull(baselineEntry?.speedMedian)} });\n"
        )
        chartsJs.append(
            "metricChart('ramChart_$idx', { label: 'Allocation per iteration', unit: 'MB', colorVar: '--mem', " +
                "values: ${jsNumbers(entry.ramValues)}, median: ${jsNum(entry.ramMedian)}, q1: ${jsNum(entry.ramIqr.q1)}, q3: ${jsNum(entry.ramIqr.q3)}, " +
                "ceiling: ${jsNum(cfg.maxAllowedRamMb)}, baseline: ${jsNumberOrNull(baselineEntry?.ramMedian)} });\n"
        )
        insightsJs.append(
            "registerInsight('speed_$idx', { kind: 'single', title: ${jsString("${entry.displayName} · Speed (JDK ${entry.jdkVersion})")}, unit: 'ms', colorVar: '--speed', " +
                "values: ${jsNumbers(entry.rawSpeedValues)}, median: ${jsNum(entry.speedMedian)}, q1: ${jsNum(entry.speedIqr.q1)}, q3: ${jsNum(entry.speedIqr.q3)}, iqr: ${jsNum(entry.speedIqr.iqr)}, " +
                "rawAvg: ${jsNum(entry.score)}, floor: ${jsNum(cfg.improvementFloorScoreMs)}, target: ${jsNum(cfg.expectedScoreMs)}, ceiling: ${jsNum(cfg.maxAllowedScoreMs)}, passed: ${entry.speedPassed} });\n"
        )
        insightsJs.append(
            "registerInsight('ram_$idx', { kind: 'single', title: ${jsString("${entry.displayName} · Allocated Memory (JDK ${entry.jdkVersion})")}, unit: 'MB', colorVar: '--mem', " +
                "values: ${jsNumbers(entry.ramValues)}, median: ${jsNum(entry.ramMedian)}, q1: ${jsNum(entry.ramIqr.q1)}, q3: ${jsNum(entry.ramIqr.q3)}, iqr: ${jsNum(entry.ramIqr.iqr)}, " +
                "rawAvg: ${jsNum(entry.avgRam)}, floor: ${jsNum(cfg.improvementFloorRamMb)}, target: ${jsNum(cfg.expectedRamMb)}, ceiling: ${jsNum(cfg.maxAllowedRamMb)}, passed: ${entry.ramPassed} });\n"
        )
    }

    // --------------------------------------------------------------------------
    // JDK comparison card (one per benchmark class, all JDK runs overlaid)
    // --------------------------------------------------------------------------
    fun renderComparisonCard(runs: List<BenchmarkEntryResult>) {
        val sortedRuns = runs.sortedBy { it.jdkVersion }
        val baseRun = sortedRuns.first()
        val targetRun = sortedRuns.last()
        val idx = chartIdx++
        fun runColorVar(i: Int, metricVar: String) = when (i) { 0 -> metricVar; 1 -> "--alt"; else -> "--baseline" }
        fun mmapShort(e: BenchmarkEntryResult) = if (e.memoryMappingEnabled) "MMap ON" else "MMap OFF"
        val status = if (sortedRuns.any { !it.speedPassed || !it.ramPassed }) "fail" else "pass"

        val speedDelta = targetRun.speedMedian - baseRun.speedMedian
        val speedPct = if (baseRun.speedMedian > 0.0) speedDelta / baseRun.speedMedian * 100.0 else 0.0
        val speedIsTie = Math.abs(speedPct) <= speedNoisePercent
        val speedOverlaps = targetRun.speedIqr.overlaps(baseRun.speedIqr)
        val speedWinner = if (baseRun.speedMedian <= targetRun.speedMedian) baseRun else targetRun
        val speedHeadline = if (speedIsTie) "⚖️ Tie — no meaningful speed difference"
        else "🏆 JDK ${speedWinner.jdkVersion} is faster by ${Math.abs(speedDelta).fmt()} ms (${Math.abs(speedPct).fmt1()}%)"
        val speedSub = if (speedIsTie) "Difference is within ±${speedNoisePercent.fmt1()}% noise"
        else "Winner: JDK ${speedWinner.jdkVersion} (${if (speedWinner.memoryMappingEnabled) "Memory Mapping ON" else "Memory Mapping OFF"})"
        val (speedConfClass, speedConfText) = when {
            speedIsTie -> "diff-neutral" to "➖ Within ±${speedNoisePercent.fmt1()}% noise"
            !speedOverlaps -> "diff-pass" to "✓ Statistically clear (IQRs do not overlap)"
            else -> "diff-possible-fail" to "⚠ Possible difference (IQRs overlap)"
        }

        val ramDelta = targetRun.ramMedian - baseRun.ramMedian
        val ramPct = if (baseRun.ramMedian > 0.0) ramDelta / baseRun.ramMedian * 100.0 else 0.0
        val ramIsTie = Math.abs(ramPct) <= ramNoisePercent
        val ramOverlaps = targetRun.ramIqr.overlaps(baseRun.ramIqr)
        val ramWinner = if (baseRun.ramMedian <= targetRun.ramMedian) baseRun else targetRun
        val ramHeadline = if (ramIsTie) "⚖️ Tie — no meaningful memory difference"
        else "🏆 JDK ${ramWinner.jdkVersion} allocates ${Math.abs(ramDelta).fmt()} MB less (${Math.abs(ramPct).fmt1()}%)"
        val ramSub = if (ramIsTie) "Difference is within ±${ramNoisePercent.fmt1()}% noise"
        else "Winner: JDK ${ramWinner.jdkVersion} (${if (ramWinner.memoryMappingEnabled) "Memory Mapping ON" else "Memory Mapping OFF"})"
        val (ramConfClass, ramConfText) = when {
            ramIsTie -> "diff-neutral" to "➖ Within ±${ramNoisePercent.fmt1()}% noise"
            !ramOverlaps -> "diff-pass" to "✓ Statistically clear (IQRs do not overlap)"
            else -> "diff-possible-fail" to "⚠ Possible difference (IQRs overlap)"
        }

        val baseIndex = 0
        val targetIndex = sortedRuns.size - 1
        val speedDumbbell = dumbbellHtml(
            DumbbellPoint("JDK ${baseRun.jdkVersion} · ${mmapShort(baseRun)}", baseRun.speedMedian, runColorVar(baseIndex, "--speed"), !speedIsTie && speedWinner == baseRun),
            DumbbellPoint("JDK ${targetRun.jdkVersion} · ${mmapShort(targetRun)}", targetRun.speedMedian, runColorVar(targetIndex, "--speed"), !speedIsTie && speedWinner == targetRun),
            "ms",
            "Δ ${Math.abs(speedDelta).fmt()} ms · ${Math.abs(speedPct).fmt1()}%"
        )
        val ramDumbbell = dumbbellHtml(
            DumbbellPoint("JDK ${baseRun.jdkVersion} · ${mmapShort(baseRun)}", baseRun.ramMedian, runColorVar(baseIndex, "--mem"), !ramIsTie && ramWinner == baseRun),
            DumbbellPoint("JDK ${targetRun.jdkVersion} · ${mmapShort(targetRun)}", targetRun.ramMedian, runColorVar(targetIndex, "--mem"), !ramIsTie && ramWinner == targetRun),
            "MB",
            "Δ ${Math.abs(ramDelta).fmt()} MB · ${Math.abs(ramPct).fmt1()}%"
        )

        val jdkChips = sortedRuns.joinToString("\n") { """<span class="${jdkTagClass(it)}">${it.jdkBadgeLabel}</span>""" }
        val thresholdRows = sortedRuns.joinToString("\n") { run ->
            val c = run.thresholdConfig
            """
            <tr>
              <td><span class="${jdkTagClass(run)} chip-sm">JDK ${run.jdkVersion}</span></td>
              <td>${run.speedMedian.fmt()} ms</td>
              <td>&gt; ${c.maxAllowedScoreMs.fmt()} ms</td>
              <td><span class="check ${if (run.speedPassed) "ok" else "ko"}">${if (run.speedPassed) "✓ pass" else "✗ fail"}</span></td>
              <td>${run.ramMedian.fmt()} MB</td>
              <td>&gt; ${c.maxAllowedRamMb.fmt()} MB</td>
              <td><span class="check ${if (run.ramPassed) "ok" else "ko"}">${if (run.ramPassed) "✓ pass" else "✗ fail"}</span></td>
            </tr>
            """
        }

        sectionsHtml.append(
            """
            <article class="benchmark-item status-$status" id="${comparisonAnchor(baseRun)}">
              <div class="benchmark-header">
                <h3 class="benchmark-name">${baseRun.displayName}</h3>
                <div class="badge-group">
                  ${statusChipHtml(status)}
                  <span class="${variantTagClass(baseRun)}">${baseRun.variantLabel}</span>
                  $jdkChips
                </div>
              </div>
              <div class="jdk-diff-summary">
                <h4>📊 Comparison summary · JDK ${baseRun.jdkVersion} vs. JDK ${targetRun.jdkVersion}</h4>
                <div class="grid">
                  <div class="metric-card metric-speed">
                    <div class="metric-head"><h4>⚡ Execution Speed</h4></div>
                    <div class="winner-headline">$speedHeadline</div>
                    <div class="winner-sub">$speedSub</div>
                    <div class="conf-row">
                      <div class="diff-tag $speedConfClass">$speedConfText</div>
                      <button type="button" class="iqr-help-btn" onclick="openIqrInspector('cmpSpeed_$idx', this)" title="Interpret this IQR comparison" aria-label="Interpret Speed IQR comparison">?</button>
                    </div>
                    $speedDumbbell
                  </div>
                  <div class="metric-card metric-mem">
                    <div class="metric-head"><h4>💾 Allocated Memory</h4></div>
                    <div class="winner-headline">$ramHeadline</div>
                    <div class="winner-sub">$ramSub</div>
                    <div class="conf-row">
                      <div class="diff-tag $ramConfClass">$ramConfText</div>
                      <button type="button" class="iqr-help-btn" onclick="openIqrInspector('cmpRam_$idx', this)" title="Interpret this IQR comparison" aria-label="Interpret Allocated Memory IQR comparison">?</button>
                    </div>
                    $ramDumbbell
                  </div>
                </div>
              </div>
              <div class="grid overlay-grid">
                <div class="metric-card metric-speed">
                  <div class="metric-head">
                    <h4>⚡ Speed per iteration</h4>
                    <button type="button" class="chart-mode-btn" aria-pressed="false" onclick="toggleChartSummary('cmpSpeed_$idx', this)" title="Show only median lines">Medians only</button>
                  </div>
                  <div class="chart-wrap"><canvas id="cmpSpeed_$idx"></canvas></div>
                </div>
                <div class="metric-card metric-mem">
                  <div class="metric-head">
                    <h4>💾 Allocation per iteration</h4>
                    <button type="button" class="chart-mode-btn" aria-pressed="false" onclick="toggleChartSummary('cmpRam_$idx', this)" title="Show only median lines">Medians only</button>
                  </div>
                  <div class="chart-wrap"><canvas id="cmpRam_$idx"></canvas></div>
                </div>
              </div>
              <details class="details">
                <summary>Thresholds per JDK</summary>
                <table class="jdk-threshold-table">
                  <thead>
                    <tr><th>JDK</th><th>Speed median</th><th>Speed ceiling</th><th></th><th>Alloc median</th><th>Alloc ceiling</th><th></th></tr>
                  </thead>
                  <tbody>
                    $thresholdRows
                  </tbody>
                </table>
              </details>
            </article>
            """
        ).append("\n")

        val speedRunsJs = sortedRuns.mapIndexed { i, run ->
            "{ label: 'JDK ${run.jdkVersion} · ${mmapShort(run)}', colorVar: '${runColorVar(i, "--speed")}', values: ${jsNumbers(run.rawSpeedValues)}, median: ${jsNum(run.speedMedian)} }"
        }.joinToString(", ")
        val ramRunsJs = sortedRuns.mapIndexed { i, run ->
            "{ label: 'JDK ${run.jdkVersion} · ${mmapShort(run)}', colorVar: '${runColorVar(i, "--mem")}', values: ${jsNumbers(run.ramValues)}, median: ${jsNum(run.ramMedian)} }"
        }.joinToString(", ")
        chartsJs.append("overlayChart('cmpSpeed_$idx', { unit: 'ms', runs: [$speedRunsJs] });\n")
        chartsJs.append("overlayChart('cmpRam_$idx', { unit: 'MB', runs: [$ramRunsJs] });\n")
        insightsJs.append(
            "registerInsight('cmpSpeed_$idx', { kind: 'compare', title: ${jsString("${baseRun.displayName} · Speed Comparison")}, unit: 'ms', noisePercent: ${jsNum(speedNoisePercent)}, " +
                "base: { label: ${jsString("JDK ${baseRun.jdkVersion} (${mmapShort(baseRun)})")}, colorVar: '${runColorVar(baseIndex, "--speed")}', values: ${jsNumbers(baseRun.rawSpeedValues)}, median: ${jsNum(baseRun.speedMedian)}, q1: ${jsNum(baseRun.speedIqr.q1)}, q3: ${jsNum(baseRun.speedIqr.q3)}, iqr: ${jsNum(baseRun.speedIqr.iqr)} }, " +
                "target: { label: ${jsString("JDK ${targetRun.jdkVersion} (${mmapShort(targetRun)})")}, colorVar: '${runColorVar(targetIndex, "--speed")}', values: ${jsNumbers(targetRun.rawSpeedValues)}, median: ${jsNum(targetRun.speedMedian)}, q1: ${jsNum(targetRun.speedIqr.q1)}, q3: ${jsNum(targetRun.speedIqr.q3)}, iqr: ${jsNum(targetRun.speedIqr.iqr)} } });\n"
        )
        insightsJs.append(
            "registerInsight('cmpRam_$idx', { kind: 'compare', title: ${jsString("${baseRun.displayName} · Memory Comparison")}, unit: 'MB', noisePercent: ${jsNum(ramNoisePercent)}, " +
                "base: { label: ${jsString("JDK ${baseRun.jdkVersion} (${mmapShort(baseRun)})")}, colorVar: '${runColorVar(baseIndex, "--mem")}', values: ${jsNumbers(baseRun.ramValues)}, median: ${jsNum(baseRun.ramMedian)}, q1: ${jsNum(baseRun.ramIqr.q1)}, q3: ${jsNum(baseRun.ramIqr.q3)}, iqr: ${jsNum(baseRun.ramIqr.iqr)} }, " +
                "target: { label: ${jsString("JDK ${targetRun.jdkVersion} (${mmapShort(targetRun)})")}, colorVar: '${runColorVar(targetIndex, "--mem")}', values: ${jsNumbers(targetRun.ramValues)}, median: ${jsNum(targetRun.ramMedian)}, q1: ${jsNum(targetRun.ramIqr.q1)}, q3: ${jsNum(targetRun.ramIqr.q3)}, iqr: ${jsNum(targetRun.ramIqr.iqr)} } });\n"
        )
    }

    // --------------------------------------------------------------------------
    // Group sections
    // --------------------------------------------------------------------------
    grouped.forEach { (group, groupEntries) ->
        val groupBannerClass = when (group) {
            BenchmarkGroup.MAIN_SOURCE_SET -> "group-main-source-set"
            BenchmarkGroup.JDK_COMPARISON -> "group-jdk-comparison"
            BenchmarkGroup.BUILD_TIME -> "group-build-time"
        }
        val countLabel = if (group == BenchmarkGroup.JDK_COMPARISON) {
            val n = groupEntries.map { it.simpleClassName }.distinct().size
            "$n ${if (n == 1) "comparison" else "comparisons"}"
        } else {
            "${groupEntries.size} ${if (groupEntries.size == 1) "benchmark" else "benchmarks"}"
        }
        sectionsHtml.append(
            """
            <section class="benchmark-group-section $groupBannerClass" data-group="${group.id}">
              <div class="group-header">
                <div>
                  <h2 class="group-title">${group.title}</h2>
                  <div class="group-desc">${group.description}</div>
                </div>
                <span class="group-count-badge">$countLabel</span>
              </div>
              <div class="group-body">
            """
        ).append("\n")

        if (group == BenchmarkGroup.JDK_COMPARISON) {
            groupEntries.groupBy { it.simpleClassName }.values.forEach { renderComparisonCard(it) }
        } else {
            groupEntries.forEach { renderStandardItem(it) }
        }

        sectionsHtml.append("</div>\n</section>\n")
    }

    // --------------------------------------------------------------------------
    // Overview dashboard
    // --------------------------------------------------------------------------
    val overviewRows = displayedEntries
        .sortedWith(compareBy<BenchmarkEntryResult> { it.group.order }.thenBy { it.simpleClassName }.thenBy { it.jdkVersion })
        .joinToString("\n") { e ->
            val key = entryKey(e)
            val anchor = if (key in standardKeys) standardAnchor(e) else comparisonAnchor(e)
            val groupsAttr = groupsByKey[key].orEmpty().joinToString(" ")
            val status = statusFor(e)
            val statusIcon = when (status) {
                "fail" -> "✕"
                "warn" -> "!"
                else -> "✓"
            }
            """
            <tr class="overview-row" data-groups="$groupsAttr" onclick="jumpTo('$anchor')" title="Jump to details">
              <td><span class="status-dot dot-$status" aria-label="$status">$statusIcon</span></td>
              <td>
                <div class="ov-name">${e.simpleClassName.removeSuffix("Benchmark")}</div>
                <div class="ov-variant">${e.variantLabel}</div>
              </td>
              <td><span class="${jdkTagClass(e)} chip-sm">JDK ${e.jdkVersion}</span></td>
              <td class="ov-metric"><div><strong>${e.speedMedian.fmt()}</strong> ms</div>${sparklineSvg(e.rawSpeedValues, "--speed")}</td>
              <td class="ov-metric"><div><strong>${e.ramMedian.fmt()}</strong> MB</div>${sparklineSvg(e.ramValues, "--mem")}</td>
              <td class="ov-checks">
                <span class="check ${if (e.speedPassed) "ok" else "ko"}" title="Speed vs fail ceiling">⚡ ${if (e.speedPassed) "✓" else "✗"}</span>
                <span class="check ${if (e.ramPassed) "ok" else "ko"}" title="Allocation vs fail ceiling">💾 ${if (e.ramPassed) "✓" else "✗"}</span>
              </td>
            </tr>
            """
        }

    val filterTabsHtml = if (filterGroupId == null) {
        val tabButtons = grouped.joinToString("\n") { (group, groupList) ->
            val n = if (group == BenchmarkGroup.JDK_COMPARISON) groupList.map { it.simpleClassName }.distinct().size else groupList.size
            """<button class="filter-btn" onclick="filterGroup('${group.id}', this)">${group.title} ($n)</button>"""
        }
        """
        <div class="filter-tabs">
          <button class="filter-btn active" onclick="filterGroup('all', this)">All</button>
          $tabButtons
        </div>
        """
    } else ""

    val baselineHeaderBanner = if (baselineMeta != null) {
        """<div class="baseline-banner">⚖️ A/B comparison active — baseline: <strong>${escapeHtml(baselineMeta)}</strong></div>"""
    } else ""

    val jdkList = displayedEntries.map { it.jdkVersion }.distinct().sorted().joinToString(", ")
    val generatedAt = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))

    return """
    <!DOCTYPE html>
    <html lang="en">
    <head>
      <meta charset="UTF-8">
      <meta name="viewport" content="width=device-width, initial-scale=1.0">
      <title>$reportTitle</title>
      <script src="$chartJsScriptSrc"></script>
      <style>
        :root, :root[data-theme="light"] {
          color-scheme: light;
          --bg: #f1f5f9; --card: #ffffff; --surface: #f8fafc; --border: #e2e8f0; --border-strong: #cbd5e1;
          --text: #1e293b; --heading: #0f172a; --muted: #64748b;
          --speed: #1d4ed8; --speed-rgb: 29, 78, 216;
          --mem: #0284c7; --mem-rgb: 2, 132, 199;
          --alt: #b45309; --alt-rgb: 180, 83, 9;
          --baseline: #7e22ce; --baseline-rgb: 126, 34, 206;
          --pass: #0369a1; --pass-rgb: 3, 105, 161;
          --fail: #c2410c; --fail-rgb: 194, 65, 12;
          --warn: #a21caf; --warn-rgb: 162, 28, 175;
          --grid: rgba(15, 23, 42, 0.08);
          --shadow: 0 1px 2px rgba(15, 23, 42, 0.04), 0 6px 20px rgba(15, 23, 42, 0.06);
          --mono: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
        }
        @media (prefers-color-scheme: dark) {
          :root:not([data-theme="light"]) {
            color-scheme: dark;
            --bg: #0b1120; --card: #111827; --surface: #0f172a; --border: #1f2a3c; --border-strong: #334155;
            --text: #e2e8f0; --heading: #f8fafc; --muted: #94a3b8;
            --speed: #60a5fa; --speed-rgb: 96, 165, 250;
            --mem: #22d3ee; --mem-rgb: 34, 211, 238;
            --alt: #fbbf24; --alt-rgb: 251, 191, 36;
            --baseline: #c084fc; --baseline-rgb: 192, 132, 252;
            --pass: #38bdf8; --pass-rgb: 56, 189, 248;
            --fail: #fb923c; --fail-rgb: 251, 146, 60;
            --warn: #e879f9; --warn-rgb: 232, 121, 249;
            --grid: rgba(226, 232, 240, 0.09);
            --shadow: 0 1px 2px rgba(0, 0, 0, 0.3), 0 6px 20px rgba(0, 0, 0, 0.35);
          }
        }
        :root[data-theme="dark"] {
          color-scheme: dark;
          --bg: #0b1120; --card: #111827; --surface: #0f172a; --border: #1f2a3c; --border-strong: #334155;
          --text: #e2e8f0; --heading: #f8fafc; --muted: #94a3b8;
          --speed: #60a5fa; --speed-rgb: 96, 165, 250;
          --mem: #22d3ee; --mem-rgb: 34, 211, 238;
          --alt: #fbbf24; --alt-rgb: 251, 191, 36;
          --baseline: #c084fc; --baseline-rgb: 192, 132, 252;
          --pass: #38bdf8; --pass-rgb: 56, 189, 248;
          --fail: #fb923c; --fail-rgb: 251, 146, 60;
          --warn: #e879f9; --warn-rgb: 232, 121, 249;
          --grid: rgba(226, 232, 240, 0.09);
          --shadow: 0 1px 2px rgba(0, 0, 0, 0.3), 0 6px 20px rgba(0, 0, 0, 0.35);
        }
        * { box-sizing: border-box; }
        body { margin: 0; background: var(--bg); color: var(--text); font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Helvetica, Arial, sans-serif; -webkit-font-smoothing: antialiased; }
        .container { max-width: 1040px; margin: 40px auto; padding: 0 16px; }
        .card { background: var(--card); border: 1px solid var(--border); border-radius: 16px; box-shadow: var(--shadow); padding: 24px 28px; margin-bottom: 24px; }

        /* Header */
        .header-card { position: relative; overflow: hidden; }
        .header-card::before { content: ''; position: absolute; top: 0; left: 0; right: 0; height: 4px; background: linear-gradient(90deg, var(--speed), var(--mem), var(--alt)); }
        .header-top { display: flex; justify-content: space-between; align-items: center; flex-wrap: nowrap; gap: 16px; }
        .header-btn { background: transparent; border: 1px solid var(--border); color: var(--text); border-radius: 8px; padding: 5px 12px; font-size: 12px; font-weight: 600; cursor: pointer; display: inline-flex; align-items: center; gap: 6px; transition: all 0.15s; font-family: inherit; }
        .header-btn:hover { color: var(--heading); border-color: var(--border-strong); background: var(--surface); }
        .header-btn-right { margin-left: auto; }
        h1 { margin: 0; font-size: 24px; font-weight: 800; color: var(--heading); letter-spacing: -0.02em; min-width: 0; }
        .header-subtitle { color: var(--muted); font-size: 14px; margin: 6px 0 0; }
        .meta-row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; margin-top: 14px; }
        .meta-chip { font-size: 12.5px; color: var(--muted); background: none; border: none; padding: 0; }
        .meta-row > .meta-chip::before { content: '·'; margin-right: 8px; color: var(--border-strong); }
        .status-pill { font-size: 13px; font-weight: 700; padding: 0; border: none; background: none; }
        .status-pill.pass { color: var(--pass); }
        .status-pill.fail { color: var(--fail); }

        /* Sky Sun/Moon Theme Switch */
        .theme-switch { width: 64px; height: 32px; border-radius: 999px; flex-shrink: 0; position: relative; cursor: pointer; padding: 0; overflow: hidden; border: 1px solid rgba(14, 165, 233, 0.4); background: linear-gradient(135deg, #38bdf8 0%, #7dd3fc 60%, #bae6fd 100%); box-shadow: inset 0 2px 6px rgba(2, 132, 199, 0.25); transition: border-color 0.45s cubic-bezier(0.22, 1, 0.36, 1), box-shadow 0.45s cubic-bezier(0.22, 1, 0.36, 1), transform 0.2s cubic-bezier(0.22, 1, 0.36, 1); }
        .theme-switch::before { content: ''; position: absolute; inset: 0; border-radius: inherit; background: linear-gradient(135deg, #0f172a 0%, #1e1b4b 55%, #312e81 100%); opacity: 0; transition: opacity 0.45s cubic-bezier(0.22, 1, 0.36, 1); will-change: opacity; pointer-events: none; }
        .theme-switch:hover { transform: translateY(-1px); }
        .theme-switch:focus-visible { outline: 2px solid var(--speed); outline-offset: 2px; }
        .theme-switch[aria-checked="true"] { border-color: rgba(129, 140, 248, 0.45); box-shadow: inset 0 2px 6px rgba(0, 0, 0, 0.55); }
        .theme-switch[aria-checked="true"]::before { opacity: 1; }
        .switch-clouds { position: absolute; right: 9px; top: 50%; z-index: 1; width: 14px; height: 6px; border-radius: 999px; background: rgba(255, 255, 255, 0.92); transform: translateY(-30%); transition: opacity 0.38s cubic-bezier(0.22, 1, 0.36, 1), transform 0.45s cubic-bezier(0.22, 1, 0.36, 1); will-change: opacity, transform; pointer-events: none; box-shadow: -5px 3px 0 0 rgba(255, 255, 255, 0.72); }
        .switch-clouds::before { content: ''; position: absolute; width: 7px; height: 7px; border-radius: 50%; background: rgba(255, 255, 255, 0.95); top: -3px; left: 3px; }
        .theme-switch[aria-checked="true"] .switch-clouds { opacity: 0; transform: translateY(8px); }
        .switch-stars { position: absolute; left: 7px; top: 50%; z-index: 1; width: 20px; height: 18px; transform: translateY(-50%) scale(0.75); opacity: 0; transition: opacity 0.42s cubic-bezier(0.22, 1, 0.36, 1), transform 0.45s cubic-bezier(0.22, 1, 0.36, 1); will-change: opacity, transform; pointer-events: none; }
        .theme-switch[aria-checked="true"] .switch-stars { opacity: 1; transform: translateY(-50%) scale(1); }
        .switch-thumb { position: absolute; top: 3px; left: 3px; z-index: 2; width: 24px; height: 24px; border-radius: 50%; display: flex; align-items: center; justify-content: center; background: radial-gradient(circle at 35% 35%, #fef08a, #f59e0b); box-shadow: 0 0 10px rgba(245, 158, 11, 0.65); transition: transform 0.45s cubic-bezier(0.22, 1, 0.36, 1), box-shadow 0.45s cubic-bezier(0.22, 1, 0.36, 1); will-change: transform; pointer-events: none; }
        .switch-thumb::before { content: ''; position: absolute; inset: 0; border-radius: inherit; background: radial-gradient(circle at 35% 35%, #f8fafc, #cbd5e1); opacity: 0; transition: opacity 0.4s cubic-bezier(0.22, 1, 0.36, 1); will-change: opacity; pointer-events: none; }
        .theme-switch[aria-checked="true"] .switch-thumb { transform: translateX(32px); box-shadow: 0 0 10px rgba(165, 180, 252, 0.55); }
        .theme-switch[aria-checked="true"] .switch-thumb::before { opacity: 1; }
        .switch-thumb svg { position: absolute; z-index: 1; width: 14px; height: 14px; transition: opacity 0.35s cubic-bezier(0.22, 1, 0.36, 1), transform 0.45s cubic-bezier(0.22, 1, 0.36, 1); }
        .icon-sun { color: #78350f; opacity: 1; transform: rotate(0deg) scale(1); }
        .theme-switch[aria-checked="true"] .icon-sun { opacity: 0; transform: rotate(90deg) scale(0.5); }
        .icon-moon { color: #1e1b4b; opacity: 0; transform: rotate(-90deg) scale(0.5); }
        .theme-switch[aria-checked="true"] .icon-moon { opacity: 1; transform: rotate(0deg) scale(1); }
        html.theme-transitioning body,
        html.theme-transitioning .card,
        html.theme-transitioning .modal-dialog,
        html.theme-transitioning .overview-row,
        html.theme-transitioning .header-btn,
        html.theme-transitioning .chart-mode-btn,
        html.theme-transitioning .iqr-help-btn {
          transition: background-color 0.25s cubic-bezier(0.22, 1, 0.36, 1), border-color 0.25s cubic-bezier(0.22, 1, 0.36, 1), box-shadow 0.25s cubic-bezier(0.22, 1, 0.36, 1) !important;
        }
        .baseline-banner { margin-top: 12px; font-size: 13px; color: var(--baseline); background: rgba(var(--baseline-rgb), 0.08); padding: 6px 12px; border-radius: 8px; border-left: 3px solid var(--baseline); display: inline-block; }
        .filter-tabs { display: flex; gap: 4px; flex-wrap: wrap; margin-top: 18px; padding-top: 0; border-top: none; border-bottom: 1px solid var(--border); }
        .filter-btn { background: transparent; border: none; border-bottom: 2px solid transparent; border-radius: 0; color: var(--muted); padding: 8px 12px; margin-bottom: -1px; cursor: pointer; font-weight: 600; font-size: 13px; transition: color 0.15s, border-color 0.15s; font-family: inherit; }
        .filter-btn:hover { color: var(--heading); }
        .filter-btn.active { background: transparent; color: var(--heading); border-bottom-color: var(--speed); }

        /* Overview */
        .overview-card h2 { margin: 0 0 12px; font-size: 15px; font-weight: 700; color: var(--heading); }
        .overview-table { width: 100%; border-collapse: collapse; font-size: 13px; }
        .overview-table th { text-align: left; font-size: 11px; text-transform: uppercase; letter-spacing: 0.06em; color: var(--muted); font-weight: 700; padding: 8px 10px; border-bottom: 1px solid var(--border); }
        .overview-table td { padding: 10px; border-bottom: 1px solid var(--border); vertical-align: middle; }
        .overview-row { cursor: pointer; transition: background 0.15s; }
        .overview-row:hover { background: var(--surface); }
        .overview-row:last-child td { border-bottom: none; }
        .ov-name { font-weight: 700; color: var(--heading); font-family: var(--mono); font-size: 13px; }
        .ov-variant { font-size: 12px; color: var(--muted); margin-top: 2px; }
        .ov-metric { white-space: nowrap; font-variant-numeric: tabular-nums; }
        .ov-checks { white-space: nowrap; }
        .sparkline { display: block; margin-top: 4px; }
        .sparkline polyline { fill: none; stroke-width: 1.6; stroke-linejoin: round; stroke-linecap: round; }
        .status-dot { display: inline-flex; align-items: center; justify-content: center; width: 18px; height: 18px; font-size: 11px; font-weight: 800; line-height: 1; }
        .dot-pass { border-radius: 50%; background: rgba(var(--pass-rgb), 0.14); color: var(--pass); border: 1.5px solid var(--pass); }
        .dot-fail { border-radius: 4px; background: rgba(var(--fail-rgb), 0.14); color: var(--fail); border: 1.5px solid var(--fail); }
        .dot-warn { border-radius: 4px; background: rgba(var(--warn-rgb), 0.14); color: var(--warn); border: 1.5px dashed var(--warn); }
        .check { display: inline-block; font-size: 12px; font-weight: 700; padding: 2px 4px; margin-right: 6px; background: none; border: none; }
        .check.ok { color: var(--pass); }
        .check.ko { color: var(--fail); border-bottom: 1.5px dashed var(--fail); border-radius: 0; }
        .legend-row { display: flex; flex-wrap: wrap; gap: 6px 16px; margin-top: 14px; padding-top: 12px; border-top: 1px dashed var(--border); font-size: 11px; color: var(--muted); }

        /* Groups */
        .benchmark-group-section { margin-top: 32px; margin-bottom: 36px; padding: 0; overflow: visible; }
        .group-header { display: flex; justify-content: space-between; align-items: baseline; flex-wrap: wrap; gap: 12px; padding: 0 4px 12px; border-bottom: 1px solid var(--border); }
        .group-title { margin: 0; font-size: 19px; font-weight: 800; color: var(--heading); }
        .group-desc { margin-top: 4px; font-size: 13px; color: var(--muted); }
        .group-count-badge { background: none; border: none; padding: 0; color: var(--muted); font-size: 12px; font-weight: 600; }
        .group-body { padding: 0; }

        /* Benchmark card */
        .benchmark-item { margin-top: 16px; padding: 22px 24px 16px; border-radius: 14px; border: 1px solid var(--border); border-left: 4px solid var(--border-strong); background: var(--card); box-shadow: var(--shadow); scroll-margin-top: 16px; }
        .benchmark-item.status-pass { border-left: 4px solid var(--pass); }
        .benchmark-item.status-fail { border-left: 5px double var(--fail); }
        .benchmark-item.status-warn { border-left: 4px dashed var(--warn); }
        .benchmark-item.flash { animation: flash 1.4s ease; }
        @keyframes flash { 0% { box-shadow: 0 0 0 0 rgba(var(--speed-rgb), 0.5); } 30% { box-shadow: 0 0 0 6px rgba(var(--speed-rgb), 0.25); } 100% { box-shadow: 0 0 0 0 rgba(var(--speed-rgb), 0); } }
        .benchmark-header { display: flex; flex-direction: column; align-items: flex-start; gap: 6px; margin-bottom: 18px; padding-bottom: 14px; border-bottom: 1px solid var(--border); }
        .benchmark-name { margin: 0; font-size: 16px; font-weight: 700; color: var(--heading); font-family: var(--mono); word-break: break-all; }
        .badge-group { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
        .badge-group > * + *::before { content: '·'; margin-right: 8px; color: var(--border-strong); font-weight: 400; }
        .chip { display: inline-flex; align-items: center; gap: 4px; font-size: 12.5px; font-weight: 600; padding: 0; border-radius: 0; border: none; background: none; white-space: nowrap; }
        .chip-sm { font-family: var(--mono); font-size: 12px; }
        .jdk-tag { color: var(--muted); }
        .jdk-tag.jdk-no-mmap { color: var(--alt); font-weight: 700; }
        .variant-tag, .variant-tag.variant-iteration { color: var(--muted); font-weight: 500; }
        .status-chip.pass { color: var(--pass); }
        .status-chip.fail { color: var(--fail); }
        .status-chip.warn { color: var(--warn); }

        .grid { display: grid; grid-template-columns: 1fr 1fr; gap: 28px; }
        .grid > .metric-card + .metric-card { border-left: 1px solid var(--border); padding-left: 28px; }
        .overlay-grid { margin-top: 20px; padding-top: 20px; border-top: 1px solid var(--border); }
        .metric-card { background: transparent; border: none; border-radius: 0; padding: 0; display: flex; flex-direction: column; gap: 8px; min-width: 0; }
        .metric-head { display: flex; justify-content: space-between; align-items: flex-start; gap: 12px; flex-wrap: nowrap; }
        .metric-head-left { display: flex; flex-direction: column; gap: 6px; flex: 1 1 auto; min-width: 0; }
        .metric-head-right { display: flex; flex-direction: column; align-items: flex-end; text-align: right; gap: 4px; flex: 0 0 auto; margin-left: auto; }
        .metric-head h4 { margin: 0; font-size: 12px; text-transform: uppercase; letter-spacing: 0.06em; color: var(--muted); font-weight: 700; }
        .metric-value { font-size: 26px; font-weight: 800; line-height: 1.1; letter-spacing: -0.02em; font-variant-numeric: tabular-nums; white-space: nowrap; }
        .metric-speed .metric-value { color: var(--speed); }
        .metric-mem .metric-value { color: var(--mem); }
        .metric-value small { font-size: 12px; font-weight: 600; color: var(--muted); letter-spacing: 0; }
        .metric-sub-row, .conf-row { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
        .metric-sub { font-size: 11.5px; color: var(--muted); font-variant-numeric: tabular-nums; }
        .iqr-help-btn { width: 20px; height: 20px; border-radius: 50%; border: 1px solid var(--border-strong); background: var(--surface); color: var(--muted); font-size: 11px; font-weight: 800; cursor: pointer; display: inline-flex; align-items: center; justify-content: center; padding: 0; line-height: 1; transition: all 0.15s; flex-shrink: 0; font-family: inherit; }
        .iqr-help-btn:hover { color: var(--speed); border-color: var(--speed); background: rgba(var(--speed-rgb), 0.1); }
        .diff-tag { font-size: 12.5px; font-weight: 600; padding: 0; border: none; border-radius: 0; background: none; line-height: 1.4; }
        .metric-head-right .diff-tag { font-size: 12px; }
        .diff-pass { color: var(--pass); }
        .diff-possible-pass { color: var(--mem); }
        .diff-possible-fail { color: var(--warn); border-bottom: 1px dashed currentColor; }
        .diff-fail { color: var(--fail); border-bottom: 1px dashed currentColor; }
        .diff-neutral { color: var(--muted); }
        .chart-wrap { position: relative; height: 220px; margin-top: 2px; }
        .chart-toolbar { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-top: 6px; }
        .chart-toolbar-label { font-size: 11px; font-weight: 600; color: var(--muted); text-transform: uppercase; letter-spacing: 0.05em; }
        .chart-mode-btn { background: transparent; border: 1px solid var(--border); color: var(--muted); border-radius: 6px; padding: 2px 9px; font-size: 11px; font-weight: 600; line-height: 1.5; cursor: pointer; font-family: inherit; white-space: nowrap; flex-shrink: 0; transition: color 0.15s, border-color 0.15s, background-color 0.15s; }
        .chart-mode-btn:hover { color: var(--heading); border-color: var(--border-strong); background: var(--surface); }
        .chart-mode-btn[aria-pressed="true"] { background: rgba(var(--speed-rgb), 0.12); border-color: var(--speed); color: var(--heading); }

        /* Bullet chart */
        .bullet { margin-top: auto; padding-top: 6px; }
        .bullet-track { position: relative; height: 22px; border-radius: 6px; background: var(--surface); border: 1px solid var(--border); }
        .bullet-band { position: absolute; top: 0; bottom: 0; }
        .band-improve { background: rgba(var(--pass-rgb), 0.22); border-radius: 6px 0 0 6px; }
        .band-target { background: rgba(100, 116, 139, 0.14); }
        .band-fail { background: repeating-linear-gradient(-45deg, rgba(var(--fail-rgb), 0.28), rgba(var(--fail-rgb), 0.28) 4px, rgba(var(--fail-rgb), 0.08) 4px, rgba(var(--fail-rgb), 0.08) 8px); border-radius: 0 6px 6px 0; }
        .bullet-iqr { position: absolute; top: 8px; height: 6px; border-radius: 3px; opacity: 0.45; }
        .bullet-tick { position: absolute; top: -3px; bottom: -3px; width: 2px; transform: translateX(-1px); border-radius: 1px; }
        .tick-target { background: var(--heading); }
        .tick-baseline { background: var(--baseline); }
        .bullet-marker { position: absolute; top: 50%; width: 12px; height: 12px; transform: translate(-50%, -50%) rotate(45deg); border: 2px solid var(--card); box-shadow: 0 0 0 1px rgba(15, 23, 42, 0.2); z-index: 2; }
        .bullet-scale { display: flex; justify-content: space-between; font-size: 10px; color: var(--muted); margin-top: 4px; font-variant-numeric: tabular-nums; }
        .bullet-legend { display: flex; flex-wrap: wrap; gap: 4px 12px; font-size: 11px; color: var(--muted); margin-top: 2px; }
        .lg { display: inline-block; width: 10px; height: 10px; border-radius: 2px; margin-right: 5px; vertical-align: -1px; }
        .lg-improve { background: rgba(var(--pass-rgb), 0.45); border: 1px solid rgba(var(--pass-rgb), 0.7); }
        .lg-target { background: var(--heading); width: 2px; }
        .lg-fail { background: repeating-linear-gradient(-45deg, rgba(var(--fail-rgb), 0.65), rgba(var(--fail-rgb), 0.65) 2px, rgba(var(--fail-rgb), 0.18) 2px, rgba(var(--fail-rgb), 0.18) 4px); border: 1px solid rgba(var(--fail-rgb), 0.7); }
        .lg-baseline { background: var(--baseline); width: 2px; }
        .lg-median { background: var(--muted); width: 8px; height: 8px; transform: rotate(45deg); }
        .lg-iqr { background: var(--muted); opacity: 0.45; width: 14px; height: 5px; vertical-align: 1px; }
        .lg-ceiling { width: 14px; height: 0; border-top: 2px dashed var(--fail); border-radius: 0; vertical-align: 3px; }

        /* JDK comparison */
        .jdk-diff-summary > h4 { margin: 0 0 12px; font-size: 12px; text-transform: uppercase; letter-spacing: 0.06em; color: var(--alt); font-weight: 800; }
        .winner-headline { font-size: 17px; font-weight: 800; color: var(--heading); line-height: 1.3; }
        .winner-sub { font-size: 12px; color: var(--muted); font-weight: 600; }
        .dumbbell { padding-top: 4px; }
        .dumbbell-track { position: relative; height: 100px; }
        .dumbbell-axis { position: absolute; left: 0; right: 0; top: 50%; height: 1px; background: var(--border-strong); }
        .dumbbell-line { position: absolute; top: 50%; height: 4px; transform: translateY(-50%); border-radius: 2px; }
        .dumbbell-dot { position: absolute; top: 50%; width: 16px; height: 16px; border-radius: 50%; transform: translate(-50%, -50%); border: 3px solid var(--card); box-shadow: 0 0 0 1px var(--border-strong); z-index: 2; }
        .dumbbell-dot.winner { box-shadow: 0 0 0 2px var(--card), 0 0 0 4.5px var(--pass); }
        .dumbbell-label { position: absolute; transform: translateX(-50%); text-align: center; font-size: 11px; color: var(--muted); white-space: nowrap; line-height: 1.35; }
        .dumbbell-label.top { top: 0; }
        .dumbbell-label.bottom { bottom: 0; }
        .dumbbell-label strong { display: block; font-size: 13px; color: var(--heading); font-variant-numeric: tabular-nums; }
        .dumbbell-delta { position: absolute; top: 50%; transform: translate(-50%, -50%); font-size: 11px; font-weight: 800; padding: 2px 8px; border-radius: 999px; background: var(--card); border: 1px solid var(--border-strong); color: var(--heading); z-index: 3; white-space: nowrap; font-variant-numeric: tabular-nums; }

        /* Details */
        .details { margin-top: 14px; border-top: 1px dashed var(--border); padding-top: 10px; }
        .details summary { cursor: pointer; font-size: 12px; font-weight: 700; color: var(--muted); list-style: none; user-select: none; }
        .details summary::-webkit-details-marker { display: none; }
        .details summary::before { content: '▸'; display: inline-block; margin-right: 6px; transition: transform 0.15s; }
        .details[open] summary::before { transform: rotate(90deg); }
        .details summary:hover { color: var(--heading); }
        .details-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 20px; margin-top: 10px; }
        .details h5 { margin: 0 0 6px; font-size: 12px; color: var(--heading); }
        .details ul { list-style: none; margin: 0; padding: 0; font-size: 12px; }
        .details li { display: flex; justify-content: space-between; gap: 12px; padding: 5px 0; border-bottom: 1px solid var(--border); }
        .details li span { color: var(--muted); }
        .details li strong { font-variant-numeric: tabular-nums; text-align: right; }
        .details li.verdict { display: block; color: var(--text); line-height: 1.45; }
        .jdk-threshold-table { width: 100%; border-collapse: collapse; font-size: 12px; margin-top: 10px; font-variant-numeric: tabular-nums; }
        .jdk-threshold-table th { text-align: left; font-size: 11px; color: var(--muted); font-weight: 700; padding: 6px 8px; border-bottom: 1px solid var(--border); }
        .jdk-threshold-table td { padding: 6px 8px; border-bottom: 1px solid var(--border); }

        /* Modal */
        [hidden] { display: none !important; }
        .modal-backdrop { position: fixed; inset: 0; z-index: 1000; background: rgba(2, 6, 23, 0.65); backdrop-filter: blur(3px); display: flex; align-items: center; justify-content: center; padding: 20px; }
        .modal-dialog { background: var(--card); border: 1px solid var(--border); border-radius: 16px; box-shadow: var(--shadow); width: 100%; max-width: 760px; max-height: 85vh; display: flex; flex-direction: column; overflow: hidden; }
        .modal-header { display: flex; justify-content: space-between; align-items: flex-start; gap: 12px; padding: 20px 24px; border-bottom: 1px solid var(--border); background: var(--card); }
        .modal-header h2 { margin: 0; font-size: 18px; font-weight: 800; color: var(--heading); }
        .modal-subtitle { margin: 4px 0 0; font-size: 13px; color: var(--muted); }
        .modal-close { background: var(--surface); border: 1px solid var(--border); color: var(--muted); width: 32px; height: 32px; border-radius: 999px; font-size: 14px; font-weight: 700; cursor: pointer; display: inline-flex; align-items: center; justify-content: center; flex-shrink: 0; transition: all 0.15s; }
        .modal-close:hover { color: var(--heading); border-color: var(--border-strong); }
        .modal-body { padding: 20px 24px 24px; overflow-y: auto; display: flex; flex-direction: column; gap: 14px; }
        .guide-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 18px 24px; }
        .guide-card { background: none; border: none; border-bottom: 1px solid var(--border); border-radius: 0; padding: 0 0 14px; }
        .guide-card.full { grid-column: 1 / -1; border-bottom: none; padding-bottom: 0; }
        .guide-card h3 { margin: 0 0 8px; font-size: 14px; font-weight: 700; color: var(--heading); display: flex; align-items: center; gap: 6px; }
        .guide-card p { margin: 0 0 8px; font-size: 12.5px; line-height: 1.55; color: var(--text); }
        .guide-card p:last-child, .guide-card ul:last-child { margin-bottom: 0; }
        .guide-card ul { margin: 0; padding-left: 18px; font-size: 12.5px; line-height: 1.55; color: var(--text); }
        .guide-card li + li { margin-top: 4px; }
        .guide-pill { display: inline; font-size: inherit; font-weight: 700; padding: 0; border-radius: 0; border: none; background: none; color: var(--heading); }

        /* IQR Interpreter Box-and-Whisker */
        .iqr-summary-top { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 8px; }
        .stability-pill { display: inline-flex; align-items: center; gap: 6px; font-size: 13px; font-weight: 700; padding: 0; border-radius: 0; border: none; background: none; }
        .box-viz { background: var(--surface); border: 1px solid var(--border); border-radius: 12px; padding: 14px 16px; }
        .box-viz-title { font-size: 11px; font-weight: 700; text-transform: uppercase; letter-spacing: 0.06em; color: var(--muted); margin-bottom: 10px; }
        .box-stage { position: relative; padding: 6px 0; }
        .box-row { display: grid; grid-template-columns: 155px 1fr; align-items: center; gap: 12px; margin: 8px 0; }
        .box-row.single { grid-template-columns: 1fr; margin: 4px 0; }
        .box-row-label { font-size: 12px; font-weight: 600; color: var(--heading); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
        .box-track { position: relative; height: 28px; background: var(--card); border: 1px solid var(--border); border-radius: 8px; overflow: visible; }
        .box-whisker { position: absolute; top: 50%; height: 2px; background: var(--border-strong); transform: translateY(-50%); }
        .box-endcap { position: absolute; top: 9px; bottom: 9px; width: 2px; background: var(--border-strong); transform: translateX(-1px); }
        .box-iqr { position: absolute; top: 4px; bottom: 4px; border-radius: 5px; border: 1.5px solid; opacity: 0.9; }
        .box-median { position: absolute; top: 2px; bottom: 2px; width: 3px; border-radius: 2px; transform: translateX(-1.5px); z-index: 3; }
        .box-ceiling { position: absolute; top: -4px; bottom: -4px; border-left: 2px dashed var(--fail); z-index: 4; }
        .box-zone-overlap, .box-zone-gap { position: absolute; top: 0; bottom: 0; border-radius: 4px; pointer-events: none; z-index: 1; }
        .box-zone-overlap { background: repeating-linear-gradient(-45deg, rgba(var(--warn-rgb), 0.22), rgba(var(--warn-rgb), 0.22) 4px, rgba(var(--warn-rgb), 0.06) 4px, rgba(var(--warn-rgb), 0.06) 8px); border-left: 1.5px dashed var(--warn); border-right: 1.5px dashed var(--warn); }
        .box-zone-gap { background: rgba(var(--pass-rgb), 0.16); border-left: 1.5px solid var(--pass); border-right: 1.5px solid var(--pass); }
        .box-ticks { display: flex; justify-content: space-between; font-size: 10px; color: var(--muted); margin-top: 6px; font-variant-numeric: tabular-nums; }
        .box-stats-chips { display: flex; flex-wrap: wrap; gap: 4px 10px; margin-top: 10px; }
        .stat-chip { font-size: 12px; padding: 0; border-radius: 0; background: none; border: none; color: var(--muted); font-variant-numeric: tabular-nums; }
        .box-stats-chips > .stat-chip + .stat-chip::before { content: '·'; margin-right: 10px; color: var(--border-strong); }
        .stat-chip strong { color: var(--heading); }
        .insight-list { display: flex; flex-direction: column; gap: 0; }
        .insight-row { background: none; border: none; border-bottom: 1px solid var(--border); border-radius: 0; padding: 12px 0; }
        .insight-row:last-child { border-bottom: none; padding-bottom: 0; }
        .insight-row h4 { margin: 0 0 4px; font-size: 13px; font-weight: 700; color: var(--heading); display: flex; align-items: center; gap: 6px; }
        .insight-row p { margin: 0; font-size: 12.5px; line-height: 1.55; color: var(--text); }
        .insight-compare-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 16px; margin-top: 6px; }
        .insight-mini { background: none; border: none; border-radius: 0; padding: 4px 0; font-size: 12px; font-variant-numeric: tabular-nums; }
        .insight-compare-grid > .insight-mini + .insight-mini { border-left: 1px solid var(--border); padding-left: 16px; }
        .insight-mini strong { display: block; color: var(--heading); margin-bottom: 2px; }

        @media (max-width: 760px) {
          .grid, .details-grid, .guide-grid, .insight-compare-grid { grid-template-columns: 1fr; }
          .grid > .metric-card + .metric-card { border-left: none; padding-left: 0; border-top: 1px solid var(--border); padding-top: 20px; }
          .insight-compare-grid > .insight-mini + .insight-mini { border-left: none; padding-left: 0; border-top: 1px solid var(--border); padding-top: 8px; }
          .box-row { grid-template-columns: 1fr; gap: 4px; }
          .card { padding: 20px; }
          .benchmark-item { padding: 18px; }
          .modal-header, .modal-body { padding-left: 16px; padding-right: 16px; }
          .hide-sm { display: none; }
        }
      </style>
    </head>
    <body>
      <div class="container">
        <div class="header-card card">
          <div class="header-top">
            <h1>🚀 $reportTitle</h1>
            <button type="button" class="theme-switch" id="themeBtn" role="switch" aria-checked="false" onclick="toggleTheme()" aria-label="Toggle light or dark theme" title="Switch to dark mode">
              <span class="switch-clouds" aria-hidden="true"></span>
              <span class="switch-stars" aria-hidden="true">
                <svg viewBox="0 0 20 18" width="20" height="18" fill="none">
                  <path d="M6 2.5L6.8 5.2L9.5 6L6.8 6.8L6 9.5L5.2 6.8L2.5 6L5.2 5.2Z" fill="#fde68a"/>
                  <circle cx="14.5" cy="4.5" r="1.2" fill="#e0e7ff"/>
                  <circle cx="11.5" cy="13.5" r="1.1" fill="#ffffff"/>
                  <circle cx="4" cy="13" r="0.85" fill="#c7d2fe"/>
                </svg>
              </span>
              <span class="switch-thumb" aria-hidden="true">
                <svg class="icon-sun" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">
                  <circle cx="12" cy="12" r="4.2"/>
                  <path d="M12 2v2.2M12 19.8V22M4.93 4.93l1.56 1.56M17.51 17.51l1.56 1.56M2 12h2.2M19.8 12H22M4.93 19.07l1.56-1.56M17.51 6.49l1.56-1.56"/>
                </svg>
                <svg class="icon-moon" viewBox="0 0 24 24" fill="currentColor">
                  <path d="M20.35 14.37A8.5 8.5 0 0 1 9.63 3.65a.5.5 0 0 0-.62-.64A9.5 9.5 0 1 0 21 15a.5.5 0 0 0-.65-.63Z"/>
                </svg>
              </span>
            </button>
          </div>
          <p class="header-subtitle">Performance &amp; memory allocation verification</p>
          <div class="meta-row">
            <span class="status-pill ${if (allPassed) "pass" else "fail"}">${if (allPassed) "✓ ALL CHECKS PASSED" else "✕ THRESHOLDS EXCEEDED"}</span>
            <span class="meta-chip">📦 ${displayedEntries.size} ${if (displayedEntries.size == 1) "run" else "runs"}</span>
            <span class="meta-chip">☕ JDK $jdkList</span>
            <span class="meta-chip">🕒 $generatedAt</span>
            <button type="button" class="header-btn header-btn-right" id="guideBtn" onclick="openGuide()" aria-haspopup="dialog">📖 How to read</button>
          </div>
          $baselineHeaderBanner
          $filterTabsHtml
        </div>

        <div class="card overview-card">
          <h2>📋 Overview</h2>
          <table class="overview-table">
            <thead>
              <tr><th></th><th>Benchmark</th><th>JDK</th><th>Median speed</th><th>Median alloc / scan</th><th>Checks</th></tr>
            </thead>
            <tbody>
              $overviewRows
            </tbody>
          </table>
          <div class="legend-row">
            <span><i class="lg lg-improve"></i>Improvement zone</span>
            <span><i class="lg lg-fail"></i>Fail zone</span>
            <span><i class="lg lg-target"></i>Target</span>
            <span><i class="lg lg-median"></i>Median</span>
            <span><i class="lg lg-iqr"></i>IQR (25–75%)</span>
            <span><i class="lg lg-ceiling"></i>Fail ceiling</span>
            <span><i class="lg lg-baseline"></i>Baseline</span>
          </div>
        </div>

        $sectionsHtml
      </div>

      <div id="guideModal" class="modal-backdrop" role="dialog" aria-modal="true" aria-labelledby="guideTitle" hidden>
        <div class="modal-dialog" role="document">
          <div class="modal-header">
            <div>
              <h2 id="guideTitle">📖 How to Interpret This Report</h2>
              <p class="modal-subtitle">Quick guide to metrics, charts, thresholds, and JDK comparisons</p>
            </div>
            <button type="button" class="modal-close" onclick="closeGuide()" aria-label="Close guide">✕</button>
          </div>
          <div class="modal-body">
            <div class="guide-grid">
              <div class="guide-card">
                <h3>📐 Median vs. IQR (Why not average?)</h3>
                <p><strong>Median</strong> ignores isolated GC pauses or OS jitter so a single slow iteration won't skew the verdict.</p>
                <p><strong>IQR (Q1–Q3)</strong> spans the middle 50% of iterations — a narrower IQR means more stable, reproducible runs.</p>
                <ul>
                  <li><span class="guide-pill">✓ Statistically clear</span> IQRs do not overlap and delta exceeds noise.</li>
                  <li><span class="guide-pill">⚠ Possible difference</span> Medians differ, but IQRs still overlap.</li>
                  <li><span class="guide-pill">➖ Within noise</span> Within ±${speedNoisePercent.fmt1()}% (speed) or ±${ramNoisePercent.fmt1()}% (memory).</li>
                </ul>
              </div>
              <div class="guide-card">
                <h3>🎯 Bullet Charts</h3>
                <p>Shows at a glance how the run compares against configured thresholds:</p>
                <ul>
                  <li><strong><i class="lg lg-improve"></i>Blue band:</strong> Improvement zone (&lt; improvement floor).</li>
                  <li><strong>Gray band:</strong> Target tolerance band.</li>
                  <li><strong><i class="lg lg-fail"></i>Hatched orange band:</strong> Fail zone (&gt; fail ceiling).</li>
                  <li><strong>Diamond &amp; bar:</strong> Actual median and IQR spread.</li>
                  <li><strong>Vertical ticks:</strong> Black/white = static target; purple = saved baseline.</li>
                </ul>
              </div>
              <div class="guide-card">
                <h3>📈 Iteration Line Charts</h3>
                <p>Each point is one JMH measurement iteration (<code>#1..#N</code>). Look for:</p>
                <ul>
                  <li><strong>Downward slope early on:</strong> Late JIT warmup still settling.</li>
                  <li><strong>Isolated spikes:</strong> Background OS activity or GC pauses.</li>
                  <li><strong>Reference overlays:</strong> Shaded band = IQR, dotted line = median, dashed vermilion line = fail ceiling, dash-dot purple = baseline.</li>
                </ul>
              </div>
              <div class="guide-card">
                <h3>☕ JDK Comparison (Memory Mapping)</h3>
                <p>ClassGraph's <code>enableMemoryMapping()</code> is active on JDK &lt; 24 and disabled on JDK ≥ 24 (where ClassGraph throws an exception).</p>
                <ul>
                  <li><strong>Dumbbell chart:</strong> Left is always better (faster or less allocation). The blue winner ring (🏆) marks the winner and the center <code>Δ</code> pill shows the exact gap.</li>
                  <li><strong>Overlaid iteration charts:</strong> Distinct marker shapes (circle vs. triangle) show whether one JDK wins consistently across iterations or if runs interleave.</li>
                </ul>
              </div>
              <div class="guide-card full">
                <h3>🧭 Navigation &amp; Tips</h3>
                <ul>
                  <li>Click any row in the <strong>Overview</strong> table to jump directly to and highlight its detailed card.</li>
                  <li>Use the <strong>filter pills</strong> at the top to narrow down both the Overview table and benchmark sections.</li>
                  <li>Expand <strong>▸ Thresholds &amp; statistics</strong> or <strong>▸ Thresholds per JDK</strong> inside any card for exact ceilings, safety margins, and raw averages.</li>
                </ul>
              </div>
            </div>
          </div>
        </div>
      </div>

      <div id="iqrModal" class="modal-backdrop" role="dialog" aria-modal="true" aria-labelledby="iqrModalTitle" hidden>
        <div class="modal-dialog" role="document">
          <div class="modal-header">
            <div>
              <h2 id="iqrModalTitle">📐 Median · IQR Interpretation</h2>
              <p class="modal-subtitle" id="iqrModalSubtitle"></p>
            </div>
            <button type="button" class="modal-close" onclick="closeIqrInspector()" aria-label="Close interpretation">✕</button>
          </div>
          <div class="modal-body" id="iqrModalBody"></div>
        </div>
      </div>

      <script>
        function css(name) { return getComputedStyle(document.documentElement).getPropertyValue(name).trim(); }
        function alpha(hex, a) {
          var h = hex.replace('#', '');
          if (h.length === 3) { h = h.split('').map(function (c) { return c + c; }).join(''); }
          var n = parseInt(h, 16);
          return 'rgba(' + ((n >> 16) & 255) + ',' + ((n >> 8) & 255) + ',' + (n & 255) + ',' + a + ')';
        }
        function flat(n, v) { return Array(n).fill(v); }
        function iterationLabels(n) { var l = []; for (var i = 1; i <= n; i++) { l.push('#' + i); } return l; }

        function getInitialTheme() {
          try {
            var saved = localStorage.getItem('cps-benchmark-theme');
            if (saved === 'light' || saved === 'dark') { return saved; }
          } catch (e) {}
          return (window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches) ? 'dark' : 'light';
        }

        function applyTheme(theme, persist) {
          document.documentElement.setAttribute('data-theme', theme);
          var btn = document.getElementById('themeBtn');
          if (btn) {
            var isDark = (theme === 'dark');
            btn.setAttribute('aria-checked', isDark ? 'true' : 'false');
            btn.setAttribute('title', isDark ? 'Switch to light mode' : 'Switch to dark mode');
          }
          if (persist) {
            try { localStorage.setItem('cps-benchmark-theme', theme); } catch (e) {}
          }
        }

        function syncChartDefaults() {
          Chart.defaults.color = css('--muted');
          Chart.defaults.borderColor = css('--grid');
          Chart.defaults.font.family = getComputedStyle(document.body).fontFamily;
          Chart.defaults.font.size = 11;
        }

        var chartSpecs = [];
        var chartSpecsById = {};
        var chartInstances = {};

        function toggleChartSummary(chartId, btn) {
          var spec = chartSpecsById[chartId];
          var chart = chartInstances[chartId];
          if (!spec || !chart) { return; }
          spec.summaryOnly = !spec.summaryOnly;
          if (btn) {
            btn.setAttribute('aria-pressed', spec.summaryOnly ? 'true' : 'false');
          }
          (chart.data.datasets || []).forEach(function (dsItem, idx) {
            if (dsItem.isIterationSeries) {
              dsItem.hidden = spec.summaryOnly;
              chart.setDatasetVisibility(idx, !spec.summaryOnly);
            }
          });
          chart.update();
        }

        function baseOptions(spec, animate, usePointStyle) {
          var unit = spec.cfg.unit;
          var opts = {
            responsive: true,
            maintainAspectRatio: false,
            interaction: { mode: 'index', intersect: false },
            plugins: {
              legend: {
                position: 'bottom',
                labels: {
                  usePointStyle: !!usePointStyle,
                  boxWidth: usePointStyle ? 10 : 14,
                  boxHeight: usePointStyle ? 10 : 2,
                  padding: 10,
                  filter: function (item, data) {
                    if (item.text === 'IQR_LOW') { return false; }
                    var dsItem = data && data.datasets && data.datasets[item.datasetIndex];
                    if (spec.summaryOnly && dsItem && dsItem.isIterationSeries) { return false; }
                    return true;
                  }
                }
              },
              tooltip: {
                filter: function (item) {
                  if (item.dataset.label === 'IQR_LOW' || item.dataset.label === 'IQR') { return false; }
                  if (spec.summaryOnly && item.dataset.isIterationSeries) { return false; }
                  return true;
                },
                callbacks: { label: function (ctx) { return ' ' + ctx.dataset.label + ': ' + ctx.parsed.y.toFixed(2) + ' ' + unit; } }
              }
            },
            scales: {
              x: { grid: { display: false } },
              y: { grace: '12%', title: { display: true, text: unit }, ticks: { maxTicksLimit: 6 } }
            }
          };
          if (!animate) { opts.animation = false; }
          return opts;
        }

        function drawChart(spec, animate) {
          if (chartInstances[spec.id]) {
            chartInstances[spec.id].destroy();
          }
          var ds = [];
          var n = 0;
          if (spec.kind === 'metric') {
            var c = spec.cfg;
            var color = css(c.colorVar);
            n = c.values.length;
            ds = [
              { label: 'IQR_LOW', data: flat(n, c.q1), borderWidth: 0, pointRadius: 0, pointHitRadius: 0, fill: false },
              { label: 'IQR', data: flat(n, c.q3), borderWidth: 0, pointRadius: 0, pointHitRadius: 0, backgroundColor: alpha(color, 0.15), fill: '-1' },
              { label: 'Median', data: flat(n, c.median), borderColor: color, borderWidth: 1.5, borderDash: [3, 3], pointRadius: 0 },
              { label: 'Fail ceiling', data: flat(n, c.ceiling), borderColor: css('--fail'), borderWidth: 1.5, borderDash: [6, 4], pointRadius: 0 }
            ];
            if (c.baseline !== null) {
              ds.push({ label: 'Baseline', data: flat(n, c.baseline), borderColor: css('--baseline'), borderWidth: 1.5, borderDash: [10, 4, 2, 4], pointRadius: 0 });
            }
            ds.push({ label: c.label, data: c.values, borderColor: color, backgroundColor: color, borderWidth: 2, pointRadius: 2.5, pointHoverRadius: 5, tension: 0.3, isIterationSeries: true, hidden: !!spec.summaryOnly });
          } else {
            var oc = spec.cfg;
            oc.runs.forEach(function (r) { n = Math.max(n, r.values.length); });
            oc.runs.forEach(function (r, i) {
              var rc = css(r.colorVar);
              var ptStyle = i === 0 ? 'circle' : (i === 1 ? 'triangle' : 'rect');
              var ptRadius = i === 0 ? 3 : 4.5;
              ds.push({ label: r.label, data: r.values, borderColor: rc, backgroundColor: rc, borderWidth: 2, pointStyle: ptStyle, pointRadius: ptRadius, pointHoverRadius: ptRadius + 2, tension: 0.3, isIterationSeries: true, hidden: !!spec.summaryOnly });
              ds.push({ label: r.label + ' median', data: flat(n, r.median), borderColor: alpha(rc, 0.7), borderWidth: 1.5, borderDash: [3, 3], pointStyle: 'line', pointRadius: 0 });
            });
          }
          chartInstances[spec.id] = new Chart(document.getElementById(spec.id), {
            type: 'line',
            data: { labels: iterationLabels(n), datasets: ds },
            options: baseOptions(spec, animate, spec.kind === 'overlay')
          });
        }

        function metricChart(id, c) {
          var spec = { kind: 'metric', id: id, cfg: c, summaryOnly: false };
          chartSpecs.push(spec);
          chartSpecsById[id] = spec;
          drawChart(spec, true);
        }

        function overlayChart(id, c) {
          var spec = { kind: 'overlay', id: id, cfg: c, summaryOnly: false };
          chartSpecs.push(spec);
          chartSpecsById[id] = spec;
          drawChart(spec, true);
        }

        var themeTransitionTimer = null;

        function updateChartTheme(spec) {
          var chart = chartInstances[spec.id];
          if (!chart) {
            drawChart(spec, false);
            return;
          }
          var muted = css('--muted');
          var grid = css('--grid');
          chart.options.color = muted;
          if (chart.options.plugins && chart.options.plugins.legend && chart.options.plugins.legend.labels) {
            chart.options.plugins.legend.labels.color = muted;
          }
          if (chart.options.scales && chart.options.scales.x) {
            chart.options.scales.x.ticks = Object.assign({}, chart.options.scales.x.ticks, { color: muted });
          }
          if (chart.options.scales && chart.options.scales.y) {
            chart.options.scales.y.ticks = Object.assign({}, chart.options.scales.y.ticks, { color: muted });
            chart.options.scales.y.title = Object.assign({}, chart.options.scales.y.title, { color: muted });
            chart.options.scales.y.grid = Object.assign({}, chart.options.scales.y.grid, { color: grid });
          }
          var datasets = chart.data.datasets || [];
          if (spec.kind === 'metric') {
            var color = css(spec.cfg.colorVar);
            var fail = css('--fail');
            var base = css('--baseline');
            datasets.forEach(function (dsItem) {
              if (dsItem.label === 'IQR') {
                dsItem.backgroundColor = alpha(color, 0.15);
              } else if (dsItem.label === 'Median') {
                dsItem.borderColor = color;
              } else if (dsItem.label === 'Fail ceiling') {
                dsItem.borderColor = fail;
              } else if (dsItem.label === 'Baseline') {
                dsItem.borderColor = base;
              } else if (dsItem.label === spec.cfg.label) {
                dsItem.borderColor = color;
                dsItem.backgroundColor = color;
              }
            });
          } else {
            spec.cfg.runs.forEach(function (r, i) {
              var rc = css(r.colorVar);
              var lineDs = datasets[i * 2];
              var medDs = datasets[i * 2 + 1];
              if (lineDs) {
                lineDs.borderColor = rc;
                lineDs.backgroundColor = rc;
              }
              if (medDs) {
                medDs.borderColor = alpha(rc, 0.7);
              }
            });
          }
          chart.update('none');
        }

        function toggleTheme() {
          var root = document.documentElement;
          root.classList.add('theme-transitioning');
          clearTimeout(themeTransitionTimer);
          themeTransitionTimer = setTimeout(function () {
            root.classList.remove('theme-transitioning');
          }, 420);

          var current = root.getAttribute('data-theme') || getInitialTheme();
          var next = (current === 'dark') ? 'light' : 'dark';
          applyTheme(next, true);

          requestAnimationFrame(function () {
            syncChartDefaults();
            chartSpecs.forEach(updateChartTheme);
          });
        }

        function openGuide() {
          var modal = document.getElementById('guideModal');
          if (!modal) { return; }
          modal.hidden = false;
          document.body.style.overflow = 'hidden';
          var closeBtn = modal.querySelector('.modal-close');
          if (closeBtn) { closeBtn.focus(); }
        }

        function closeGuide() {
          var modal = document.getElementById('guideModal');
          if (!modal) { return; }
          modal.hidden = true;
          document.body.style.overflow = '';
          var guideBtn = document.getElementById('guideBtn');
          if (guideBtn) { guideBtn.focus(); }
        }

        var lastIqrTrigger = null;
        var insightMap = {};
        function registerInsight(k, d) { insightMap[k] = d; }

        function escHtml(s) {
          return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
        }
        function fmtNum(v) { return Number(v).toFixed(2); }
        function pctPos(v, min, max) {
          if (max <= min) { return 50; }
          return Math.max(0, Math.min(100, (v - min) / (max - min) * 100));
        }

        function renderBoxTrack(values, q1, median, q3, axisMin, axisMax, colorCss, ceilingVal, zoneHtml) {
          var minV = values.length ? Math.min.apply(null, values) : q1;
          var maxV = values.length ? Math.max.apply(null, values) : q3;
          var pMin = pctPos(minV, axisMin, axisMax);
          var pMax = pctPos(maxV, axisMin, axisMax);
          var pQ1 = pctPos(q1, axisMin, axisMax);
          var pQ3 = pctPos(q3, axisMin, axisMax);
          var pMed = pctPos(median, axisMin, axisMax);
          var ceilingHtml = '';
          if (ceilingVal !== null && ceilingVal !== undefined && ceilingVal >= axisMin && ceilingVal <= axisMax) {
            ceilingHtml = '<div class="box-ceiling" style="left:' + pctPos(ceilingVal, axisMin, axisMax).toFixed(2) + '%" title="Fail ceiling: ' + fmtNum(ceilingVal) + '"></div>';
          }
          return '<div class="box-track">' +
            (zoneHtml || '') +
            '<div class="box-whisker" style="left:' + pMin.toFixed(2) + '%;width:' + Math.max(0, pMax - pMin).toFixed(2) + '%"></div>' +
            '<div class="box-endcap" style="left:' + pMin.toFixed(2) + '%"></div>' +
            '<div class="box-endcap" style="left:' + pMax.toFixed(2) + '%"></div>' +
            '<div class="box-iqr" style="left:' + pQ1.toFixed(2) + '%;width:' + Math.max(1.2, pQ3 - pQ1).toFixed(2) + '%;background:' + alpha(colorCss, 0.25) + ';border-color:' + colorCss + '"></div>' +
            ceilingHtml +
            '<div class="box-median" style="left:' + pMed.toFixed(2) + '%;background:' + colorCss + '"></div>' +
            '</div>';
        }

        function openIqrInspector(key, triggerEl) {
          var d = insightMap[key];
          var modal = document.getElementById('iqrModal');
          if (!d || !modal) { return; }
          lastIqrTrigger = triggerEl || document.activeElement;
          document.getElementById('iqrModalTitle').textContent = '📐 Median · IQR Interpretation';
          document.getElementById('iqrModalSubtitle').textContent = d.title;

          var bodyHtml = '';
          if (d.kind === 'single') {
            var vals = d.values || [];
            var minV = vals.length ? Math.min.apply(null, vals) : d.q1;
            var maxV = vals.length ? Math.max.apply(null, vals) : d.q3;
            var n = vals.length;
            var spreadPct = d.median > 0 ? (d.iqr / d.median) * 100 : 0;
            var avgDiffPct = d.median > 0 ? ((d.rawAvg - d.median) / d.median) * 100 : 0;
            var stabilityClass, stabilityText;
            if (spreadPct < 3) {
              stabilityClass = 'diff-pass';
              stabilityText = '◆ Rock-solid consistency (IQR is ' + spreadPct.toFixed(1) + '% of median)';
            } else if (spreadPct < 10) {
              stabilityClass = 'diff-pass';
              stabilityText = '✓ Stable run (IQR is ' + spreadPct.toFixed(1) + '% of median)';
            } else if (spreadPct < 25) {
              stabilityClass = 'diff-possible-fail';
              stabilityText = '⚠ Moderate jitter (IQR is ' + spreadPct.toFixed(1) + '% of median)';
            } else {
              stabilityClass = 'diff-fail';
              stabilityText = '✕ High spread / noisy run (IQR is ' + spreadPct.toFixed(1) + '% of median)';
            }

            var pad = (maxV - minV) * 0.08;
            if (pad <= 0) { pad = Math.max(0.5, d.median * 0.02); }
            var candidatesMin = [minV - pad];
            var candidatesMax = [maxV + pad];
            if (d.ceiling >= minV * 0.85 && d.ceiling <= maxV * 1.15) {
              candidatesMin.push(d.ceiling - pad);
              candidatesMax.push(d.ceiling + pad);
            }
            var axisMin = Math.min.apply(null, candidatesMin);
            var axisMax = Math.max.apply(null, candidatesMax);
            var colorCss = css(d.colorVar);
            var showCeiling = (d.ceiling >= axisMin && d.ceiling <= axisMax);

            var spreadDesc = spreadPct < 10
              ? 'This tight range shows reproducible runs with low variance.'
              : (spreadPct < 25 ? 'Expect moderate run-to-run jitter around the typical result.' : 'Wide spread means individual iterations varied noticeably, so watch the full Q1–Q3 band rather than a single sample.');

            var skewDesc;
            if (Math.abs(avgDiffPct) >= 2.0) {
              var dir = avgDiffPct > 0 ? 'slower / higher' : 'faster / lower';
              skewDesc = 'Raw average (<strong>' + fmtNum(d.rawAvg) + ' ' + d.unit + '</strong>) is ' + Math.abs(avgDiffPct).toFixed(1) + '% ' + dir + ' than the median (<strong>' + fmtNum(d.median) + ' ' + d.unit + '</strong>), indicating a few outlier iterations skewed the mean. Reporting median protects the verdict from those spikes.';
            } else {
              skewDesc = 'Raw average (<strong>' + fmtNum(d.rawAvg) + ' ' + d.unit + '</strong>) and median (<strong>' + fmtNum(d.median) + ' ' + d.unit + '</strong>) closely agree (' + (avgDiffPct >= 0 ? '+' : '') + avgDiffPct.toFixed(1) + '%), meaning the distribution is balanced without heavy outliers.';
            }

            var ceilingDesc;
            if (!d.passed) {
              var over = d.median - d.ceiling;
              var q1Note = d.q1 > d.ceiling
                ? '<strong>Q1 (' + fmtNum(d.q1) + ' ' + d.unit + ') is also above the ceiling</strong> — this is a consistent failure across >75% of iterations, not noise.'
                : '<strong>Q1 (' + fmtNum(d.q1) + ' ' + d.unit + ') sits below the ceiling</strong> — this is a borderline/noisy failure.';
              ceilingDesc = 'Median exceeded the fail ceiling (<strong>' + fmtNum(d.ceiling) + ' ' + d.unit + '</strong>) by <strong>+' + fmtNum(over) + ' ' + d.unit + '</strong>. ' + q1Note;
            } else if (d.q3 > d.ceiling) {
              var marginPass = d.ceiling - d.median;
              ceilingDesc = 'Median passes with <strong>+' + fmtNum(marginPass) + ' ' + d.unit + '</strong> headroom, <strong>but Q3 (' + fmtNum(d.q3) + ' ' + d.unit + ') crosses the fail ceiling (' + fmtNum(d.ceiling) + ' ' + d.unit + ')</strong> — noisy CI runs could occasionally fail.';
            } else {
              var marginOk = d.ceiling - d.median;
              ceilingDesc = 'The entire middle 50% (<strong>' + fmtNum(d.q1) + '–' + fmtNum(d.q3) + ' ' + d.unit + '</strong>) sits comfortably below the fail ceiling (<strong>' + fmtNum(d.ceiling) + ' ' + d.unit + '</strong>) with <strong>+' + fmtNum(marginOk) + ' ' + d.unit + '</strong> margin.';
            }

            bodyHtml =
              '<div class="iqr-summary-top">' +
                '<span class="stability-pill ' + stabilityClass + '">' + stabilityText + '</span>' +
                '<span class="stat-chip">Iterations: <strong>' + n + '</strong></span>' +
              '</div>' +
              '<div class="box-viz">' +
                '<div class="box-viz-title">5-Number Distribution (Whiskers: Min–Max · Box: Q1–Q3 · Line: Median' + (showCeiling ? ' · Dashed Line: Fail Ceiling' : '') + ')</div>' +
                '<div class="box-row single">' +
                  renderBoxTrack(vals, d.q1, d.median, d.q3, axisMin, axisMax, colorCss, d.ceiling, '') +
                '</div>' +
                '<div class="box-ticks"><span>' + fmtNum(axisMin) + ' ' + d.unit + '</span><span>' + fmtNum(axisMax) + ' ' + d.unit + '</span></div>' +
                '<div class="box-stats-chips">' +
                  '<span class="stat-chip">Min <strong>' + fmtNum(minV) + '</strong></span>' +
                  '<span class="stat-chip">Q1 (25%) <strong>' + fmtNum(d.q1) + '</strong></span>' +
                  '<span class="stat-chip">Median (50%) <strong>' + fmtNum(d.median) + '</strong></span>' +
                  '<span class="stat-chip">Q3 (75%) <strong>' + fmtNum(d.q3) + '</strong></span>' +
                  '<span class="stat-chip">Max <strong>' + fmtNum(maxV) + '</strong></span>' +
                  '<span class="stat-chip">Ceiling <strong>' + fmtNum(d.ceiling) + '</strong></span>' +
                '</div>' +
              '</div>' +
              '<div class="insight-list">' +
                '<div class="insight-row"><h4>📍 Typical run (Median)</h4><p>Half of the <strong>' + n + '</strong> iterations finished at or below <strong>' + fmtNum(d.median) + ' ' + d.unit + '</strong>, and half were at or above it.</p></div>' +
                '<div class="insight-row"><h4>📏 Middle 50% spread (IQR)</h4><p>The central half of iterations landed between <strong>' + fmtNum(d.q1) + '</strong> and <strong>' + fmtNum(d.q3) + ' ' + d.unit + '</strong> (width: <strong>' + fmtNum(d.iqr) + ' ' + d.unit + '</strong>, or <strong>' + spreadPct.toFixed(1) + '%</strong> of the median). ' + spreadDesc + '</p></div>' +
                '<div class="insight-row"><h4>⚖️ Outliers &amp; skew (Median vs. Average)</h4><p>' + skewDesc + '</p></div>' +
                '<div class="insight-row"><h4>🚦 Relation to fail ceiling</h4><p>' + ceilingDesc + '</p></div>' +
              '</div>';
          } else if (d.kind === 'compare') {
            var b = d.base;
            var t = d.target;
            var bVals = b.values || [];
            var tVals = t.values || [];
            var bMin = bVals.length ? Math.min.apply(null, bVals) : b.q1;
            var bMax = bVals.length ? Math.max.apply(null, bVals) : b.q3;
            var tMin = tVals.length ? Math.min.apply(null, tVals) : t.q1;
            var tMax = tVals.length ? Math.max.apply(null, tVals) : t.q3;
            var lo = Math.min(bMin, tMin);
            var hi = Math.max(bMax, tMax);
            var padC = (hi - lo) * 0.08;
            if (padC <= 0) { padC = Math.max(0.5, lo * 0.02); }
            var axisMinC = lo - padC;
            var axisMaxC = hi + padC;

            var delta = t.median - b.median;
            var pct = b.median > 0 ? (delta / b.median) * 100 : 0;
            var isTie = Math.abs(pct) <= d.noisePercent;
            var overlapLow = Math.max(b.q1, t.q1);
            var overlapHigh = Math.min(b.q3, t.q3);
            var overlaps = overlapLow <= overlapHigh;
            var overlapWidth = Math.max(0, overlapHigh - overlapLow);
            var gapWidth = Math.max(0, overlapLow - overlapHigh);
            var winner = b.median <= t.median ? b : t;

            var confClass, confPill;
            if (isTie) {
              confClass = 'diff-neutral';
              confPill = '➖ Within ±' + d.noisePercent.toFixed(1) + '% noise floor';
            } else if (!overlaps) {
              confClass = 'diff-pass';
              confPill = '✓ Clear separation — IQRs have a ' + fmtNum(gapWidth) + ' ' + d.unit + ' gap';
            } else {
              confClass = 'diff-possible-fail';
              confPill = '⚠ IQRs overlap by ' + fmtNum(overlapWidth) + ' ' + d.unit;
            }

            var zoneHtml = '';
            if (overlaps) {
              var zLeft = pctPos(overlapLow, axisMinC, axisMaxC);
              var zRight = pctPos(overlapHigh, axisMinC, axisMaxC);
              zoneHtml = '<div class="box-zone-overlap" style="left:' + zLeft.toFixed(2) + '%;width:' + Math.max(1.0, zRight - zLeft).toFixed(2) + '%" title="IQR overlap: ' + fmtNum(overlapLow) + ' – ' + fmtNum(overlapHigh) + ' ' + d.unit + '"></div>';
            } else {
              var gLeft = pctPos(overlapHigh, axisMinC, axisMaxC);
              var gRight = pctPos(overlapLow, axisMinC, axisMaxC);
              zoneHtml = '<div class="box-zone-gap" style="left:' + gLeft.toFixed(2) + '%;width:' + Math.max(1.0, gRight - gLeft).toFixed(2) + '%" title="Clean IQR separation gap: ' + fmtNum(gapWidth) + ' ' + d.unit + '"></div>';
            }

            var verdictDetail;
            if (isTie) {
              verdictDetail = 'The median difference of <strong>' + fmtNum(Math.abs(delta)) + ' ' + d.unit + ' (' + Math.abs(pct).toFixed(1) + '%)</strong> falls inside the configured <strong>±' + d.noisePercent.toFixed(1) + '%</strong> noise threshold, so neither JDK shows a meaningful difference.';
            } else if (!overlaps) {
              verdictDetail = 'The two middle-50% ranges are completely separated by a clean <strong>' + fmtNum(gapWidth) + ' ' + d.unit + '</strong> gap. <strong>' + escHtml(winner.label) + '</strong> is unambiguously better by <strong>' + fmtNum(Math.abs(delta)) + ' ' + d.unit + ' (' + Math.abs(pct).toFixed(1) + '%)</strong> — not measurement noise.';
            } else {
              verdictDetail = 'The two middle-50% ranges overlap across <strong>' + fmtNum(overlapLow) + '–' + fmtNum(overlapHigh) + ' ' + d.unit + '</strong> (overlap width: <strong>' + fmtNum(overlapWidth) + ' ' + d.unit + '</strong>). While <strong>' + escHtml(winner.label) + '</strong> has a better median by <strong>' + fmtNum(Math.abs(delta)) + ' ' + d.unit + ' (' + Math.abs(pct).toFixed(1) + '%)</strong>, part of that gap can come from run-to-run jitter.';
            }

            var bSpread = b.median > 0 ? (b.iqr / b.median) * 100 : 0;
            var tSpread = t.median > 0 ? (t.iqr / t.median) * 100 : 0;
            var stabilityNote;
            if (Math.abs(bSpread - tSpread) < 2.0) {
              stabilityNote = 'Both JDKs showed similar iteration-to-iteration stability (' + escHtml(b.label) + ' IQR ' + bSpread.toFixed(1) + '% vs. ' + escHtml(t.label) + ' IQR ' + tSpread.toFixed(1) + '% of median).';
            } else {
              var steadier = bSpread < tSpread ? b : t;
              var noisier = bSpread < tSpread ? t : b;
              var sPct = Math.min(bSpread, tSpread);
              var nPct = Math.max(bSpread, tSpread);
              stabilityNote = '<strong>' + escHtml(steadier.label) + '</strong> was steadier (IQR is <strong>' + sPct.toFixed(1) + '%</strong> of median) than <strong>' + escHtml(noisier.label) + '</strong> (<strong>' + nPct.toFixed(1) + '%</strong>).';
            }

            bodyHtml =
              '<div class="iqr-summary-top">' +
                '<span class="stability-pill ' + confClass + '">' + confPill + '</span>' +
              '</div>' +
              '<div class="box-viz">' +
                '<div class="box-viz-title">Shared-Scale Box Plot (' + (overlaps ? 'Hatched band = IQR overlap' : 'Blue band = IQR separation gap') + ')</div>' +
                '<div class="box-stage">' +
                  '<div class="box-row">' +
                    '<div class="box-row-label" title="' + escHtml(b.label) + '">' + escHtml(b.label) + '</div>' +
                    renderBoxTrack(bVals, b.q1, b.median, b.q3, axisMinC, axisMaxC, css(b.colorVar), null, zoneHtml) +
                  '</div>' +
                  '<div class="box-row">' +
                    '<div class="box-row-label" title="' + escHtml(t.label) + '">' + escHtml(t.label) + '</div>' +
                    renderBoxTrack(tVals, t.q1, t.median, t.q3, axisMinC, axisMaxC, css(t.colorVar), null, zoneHtml) +
                  '</div>' +
                '</div>' +
                '<div class="box-ticks"><span>' + fmtNum(axisMinC) + ' ' + d.unit + '</span><span>' + fmtNum(axisMaxC) + ' ' + d.unit + '</span></div>' +
              '</div>' +
              '<div class="insight-list">' +
                '<div class="insight-row"><h4>🔍 Overlap / separation verdict</h4><p>' + verdictDetail + '</p></div>' +
                '<div class="insight-row">' +
                  '<h4>📏 Exact middle-50% ranges</h4>' +
                  '<div class="insight-compare-grid">' +
                    '<div class="insight-mini"><strong>' + escHtml(b.label) + '</strong>Median: ' + fmtNum(b.median) + ' ' + d.unit + '<br>IQR: [' + fmtNum(b.q1) + ' .. ' + fmtNum(b.q3) + '] ' + d.unit + ' (' + bSpread.toFixed(1) + '%)</div>' +
                    '<div class="insight-mini"><strong>' + escHtml(t.label) + '</strong>Median: ' + fmtNum(t.median) + ' ' + d.unit + '<br>IQR: [' + fmtNum(t.q1) + ' .. ' + fmtNum(t.q3) + '] ' + d.unit + ' (' + tSpread.toFixed(1) + '%)</div>' +
                  '</div>' +
                '</div>' +
                '<div class="insight-row"><h4>📊 Consistency comparison</h4><p>' + stabilityNote + '</p></div>' +
              '</div>';
          }

          document.getElementById('iqrModalBody').innerHTML = bodyHtml;
          modal.hidden = false;
          document.body.style.overflow = 'hidden';
          var closeBtn = modal.querySelector('.modal-close');
          if (closeBtn) { closeBtn.focus(); }
        }

        function closeIqrInspector() {
          var modal = document.getElementById('iqrModal');
          if (!modal) { return; }
          modal.hidden = true;
          document.body.style.overflow = '';
          if (lastIqrTrigger && typeof lastIqrTrigger.focus === 'function') {
            lastIqrTrigger.focus();
          }
          lastIqrTrigger = null;
        }

        (function initModals() {
          var guideModal = document.getElementById('guideModal');
          var iqrModal = document.getElementById('iqrModal');
          if (guideModal) {
            guideModal.addEventListener('click', function (e) {
              if (e.target === guideModal) { closeGuide(); }
            });
          }
          if (iqrModal) {
            iqrModal.addEventListener('click', function (e) {
              if (e.target === iqrModal) { closeIqrInspector(); }
            });
          }
          document.addEventListener('keydown', function (e) {
            if (e.key === 'Escape') {
              if (iqrModal && !iqrModal.hidden) { closeIqrInspector(); }
              else if (guideModal && !guideModal.hidden) { closeGuide(); }
            }
          });
        })();

        applyTheme(getInitialTheme(), false);
        syncChartDefaults();

        $insightsJs
        $chartsJs

        function filterGroup(groupId, btn) {
          document.querySelectorAll('.filter-btn').forEach(function (b) { b.classList.remove('active'); });
          if (btn) { btn.classList.add('active'); }
          document.querySelectorAll('.benchmark-group-section').forEach(function (s) {
            s.style.display = (groupId === 'all' || s.getAttribute('data-group') === groupId) ? '' : 'none';
          });
          document.querySelectorAll('.overview-row').forEach(function (r) {
            var groups = (r.getAttribute('data-groups') || '').split(' ');
            r.style.display = (groupId === 'all' || groups.indexOf(groupId) >= 0) ? '' : 'none';
          });
        }

        function jumpTo(id) {
          var el = document.getElementById(id);
          if (!el) { return; }
          if (el.offsetParent === null) { filterGroup('all', document.querySelector('.filter-btn')); }
          el.scrollIntoView({ behavior: 'smooth', block: 'start' });
          el.classList.remove('flash');
          void el.offsetWidth;
          el.classList.add('flash');
        }
      </script>
    </body>
    </html>
    """.trimIndent()
}

fun ensureLocalChartJs(reportsDir: File) {
    val file = File(reportsDir, "chart.js")
    if (!file.exists()) {
        runCatching {
            val conn = URI("https://cdn.jsdelivr.net/npm/chart.js@4.4.1/dist/chart.umd.min.js").toURL().openConnection()
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            file.writeText(conn.getInputStream().bufferedReader().use { it.readText() })
        }.onFailure { println("Warning: Could not download chart.js locally: ${it.message}") }
    }
}

fun buildHtmlReportFile(reportsDir: File) {
    val entries = loadAllRunEntries(reportsDir)
    val (baselineMeta, baselineMap) = loadBaselineEntries()
    ensureLocalChartJs(reportsDir)
    val chartJsScriptSrc = if (File(reportsDir, "chart.js").exists()) "chart.js" else "https://cdn.jsdelivr.net/npm/chart.js@4.4.1/dist/chart.umd.min.js"

    val mainReport = File(reportsDir, "report.html").apply {
        writeText(renderReportHtml(entries, chartJsScriptSrc, "ComposablePreviewScanner Benchmark Report", baselineMap = baselineMap, baselineMeta = baselineMeta))
    }

    println("\n=======================================================")
    println("📊 Local HTML Benchmark Report generated at:\nfile://${mainReport.absolutePath}")

    val sections = buildReportSections(entries)
    sections.forEach { (group, _) ->
        val groupReport = File(reportsDir, group.reportFileName).apply {
            writeText(renderReportHtml(entries, chartJsScriptSrc, group.reportTitle, filterGroupId = group.id, baselineMap = baselineMap, baselineMeta = baselineMeta))
        }
        println("file://${groupReport.absolutePath}")
    }
    println("=======================================================\n")
}
