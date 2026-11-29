package sergio.sastre.composable.preview.scanner.scanning

import androidx.test.platform.app.InstrumentationRegistry.getInstrumentation
import com.google.testing.junit.testparameterinjector.TestParameter
import com.google.testing.junit.testparameterinjector.TestParameterInjector
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import sergio.sastre.composable.preview.scanner.android.AndroidComposablePreviewScanner
import sergio.sastre.composable.preview.scanner.core.preview.ComposablePreviewWithResult
import sergio.sastre.composable.preview.scanner.core.scanner.config.SourceScannerWithResult
import sergio.sastre.composable.preview.scanner.core.scanner.config.classpath.Classpath
import sergio.sastre.composable.preview.scanner.core.scanner.config.classpath.SourceSet.MAIN
import sergio.sastre.composable.preview.scanner.glance.GlanceComposablePreviewScanner
import sergio.sastre.composable.preview.scanner.wear.WearTilePreviewScanner

/**
 * Verifies on-device (ART) that scanning from `androidTest/assets` via `scanFile(InputStream)`
 * yields the exact same previews as the host `buildTime` scan.
 *
 * Because `scanPackageTrees` throws `ScanSourceNotSupported` in instrumentation tests,
 * `SaveScanResultInAssets` writes `expected_build_time_previews_*.txt` into `androidTest/assets`
 * during the host build-time validation step (also checked on JVM by
 * `MainSourceSetAndBuildTimeParityTest`). Running this on-device guarantees that:
 * 1. `ScanResultDumper` wrote the JSONs into the module's `androidTest/assets` and they were
 *    bundled into the test APK.
 * 2. `ReflectionClassLoader` on ART resolves every preview identically to the JVM build-time scan.
 */
@RunWith(TestParameterInjector::class)
class AssetsBuildTimeParityInstrumentationTest {

    enum class Provider(
        val scanResultAssetName: String,
        val expectedPreviewsAssetName: String,
        val createScanner: () -> SourceScannerWithResult<*, *>,
    ) {
        ANDROID(
            scanResultAssetName = "scan_result_main_android.json",
            expectedPreviewsAssetName = "expected_build_time_previews_android.txt",
            createScanner = { AndroidComposablePreviewScanner().setTargetSourceSet(Classpath(MAIN)) },
        ),
        GLANCE(
            scanResultAssetName = "scan_result_main_glance.json",
            expectedPreviewsAssetName = "expected_build_time_previews_glance.txt",
            createScanner = { GlanceComposablePreviewScanner().setTargetSourceSet(Classpath(MAIN)) },
        ),
        WEAR_TILE(
            scanResultAssetName = "scan_result_main_wear.json",
            expectedPreviewsAssetName = "expected_build_time_previews_wear_tile.txt",
            createScanner = { WearTilePreviewScanner().setTargetSourceSet(Classpath(MAIN)) },
        ),
    }

    @Test
    fun GIVEN_assets_dump_WHEN_scanning_on_device_THEN_matches_build_time_previews(
        @TestParameter provider: Provider,
    ) {
        // GIVEN
        val assets = getInstrumentation().context.assets
        val expectedBuildTimePreviews = assets.open(provider.expectedPreviewsAssetName)
            .bufferedReader()
            .useLines { lines -> lines.filter { it.isNotEmpty() }.toList() }
        val scanner = provider.createScanner()

        // WHEN
        val actualOnDevicePreviews = scanner
            .scanFile(
                targetInputStream = assets.open(provider.scanResultAssetName),
                customPreviewsInfoInputStream = assets.open("custom_previews.json"),
            )
            .includePrivatePreviews()
            .getPreviews()
            .map { it.toComparableString() }
            .sorted()

        // THEN
        assertEquals(
            "Mismatch in preview count between host buildTime and on-device assets for ${provider.name} (${provider.scanResultAssetName})",
            expectedBuildTimePreviews.size,
            actualOnDevicePreviews.size,
        )
        assertEquals(
            "Mismatch between host buildTime and on-device assets previews for ${provider.name} (${provider.scanResultAssetName})",
            expectedBuildTimePreviews,
            actualOnDevicePreviews,
        )
    }

    private fun ComposablePreviewWithResult<*, *>.toComparableString(): String =
        "$previewInfo|$declaringClass|$methodName|$methodParametersType|$previewIndex"
}
