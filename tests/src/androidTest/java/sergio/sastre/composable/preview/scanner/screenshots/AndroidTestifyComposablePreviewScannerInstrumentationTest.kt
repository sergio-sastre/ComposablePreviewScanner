package sergio.sastre.composable.preview.scanner.screenshots

import android.content.res.AssetManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry.getInstrumentation
import dev.testify.annotation.ScreenshotInstrumentation
import dev.testify.core.processor.capture.pixelCopyCapture
import dev.testify.scenario.ScreenshotScenarioRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import sergio.sastre.composable.preview.scanner.ScreenshotTestActivity
import sergio.sastre.composable.preview.scanner.android.AndroidComposablePreviewScanner
import sergio.sastre.composable.preview.scanner.android.AndroidPreviewInfo
import sergio.sastre.composable.preview.scanner.android.screenshotid.AndroidPreviewScreenshotIdBuilder
import sergio.sastre.composable.preview.scanner.core.preview.ComposablePreview
import sergio.sastre.composable.preview.scanner.core.scanner.config.classpath.Classpath
import sergio.sastre.composable.preview.scanner.core.scanner.config.classpath.SourceSet.ANDROID_TEST
import sergio.sastre.composable.preview.scanner.core.scanner.config.classpath.SourceSet.MAIN
import sergio.sastre.composable.preview.scanner.core.scanner.config.classpath.SourceSet.SCREENSHOT_TEST
import sergio.sastre.uitesting.android_testify.screenshotscenario.assertSame
import sergio.sastre.uitesting.android_testify.screenshotscenario.generateDiffs
import sergio.sastre.uitesting.android_testify.screenshotscenario.waitForIdleSync
import sergio.sastre.uitesting.utils.activityscenario.activityScenarioForActivityRule
import sergio.sastre.uitesting.utils.utils.waitForActivity
import sergio.sastre.uitesting.utils.utils.waitForComposeView

/**
 * ./gradlew :tests:screenshotRecord -PtestClass=sergio.sastre.composable.preview.scanner.screenshots.TestifyComposablePreviewsTest -PincludeSourceSetScreenshotTest
 *
 * if executed without gradle property -PincludeSourceSetScreenshotTest,
 * it should throw ClassInScreenshotTestSourceSetNotFoundException
 */
@RunWith(Parameterized::class)
class TestifyComposablePreviewsTest(
    private val preview: ComposablePreview<AndroidPreviewInfo>,
) {

    companion object {
        private val assets: AssetManager by lazy {
            getInstrumentation().context.assets
        }

        private val cachedMainPreviews: List<ComposablePreview<AndroidPreviewInfo>> by lazy {
            AndroidComposablePreviewScanner()
                .setTargetSourceSet(Classpath(MAIN))
                .scanFile(
                    targetInputStream = assets.open("scan_result_gradle_main_android.json"),
                    customPreviewsInfoInputStream = assets.open("custom_previews_gradle.json")
                )
                .includePrivatePreviews()
                .getPreviews()
        }

        private val cachedScreenshotTestPreviews: List<ComposablePreview<AndroidPreviewInfo>> by lazy {
            AndroidComposablePreviewScanner()
                .setTargetSourceSet(Classpath(SCREENSHOT_TEST))
                .scanFile(
                    targetInputStream = getInstrumentation().context.assets.open("scan_result_gradle_screenshot_test.json"),
                    customPreviewsInfoInputStream = getInstrumentation().context.assets.open("custom_previews_gradle.json")
                )
                .includePrivatePreviews()
                .getPreviews()
        }

        private val cachedAndroidTestPreviews: List<ComposablePreview<AndroidPreviewInfo>> by lazy {
            AndroidComposablePreviewScanner()
                .setTargetSourceSet(Classpath(ANDROID_TEST))
                .scanFile(
                    targetInputStream = getInstrumentation().context.assets.open("scan_result_gradle_android_test.json"),
                    customPreviewsInfoInputStream = getInstrumentation().context.assets.open("custom_previews_gradle.json")
                )
                .includePrivatePreviews()
                .getPreviews()
        }

        @JvmStatic
        @Parameterized.Parameters
        fun values(): List<ComposablePreview<AndroidPreviewInfo>> =
            cachedMainPreviews + cachedScreenshotTestPreviews + cachedAndroidTestPreviews
    }

    @get:Rule
    val screenshotRule = ScreenshotScenarioRule()

    @get:Rule
    val composableRule = activityScenarioForActivityRule<ScreenshotTestActivity>()

    @ScreenshotInstrumentation
    @Test
    fun snapshot() {

        screenshotRule
            .withScenario(composableRule.activityScenario)
            .setScreenshotViewProvider {
                composableRule
                    .activityScenario.onActivity {
                        it.setContent {
                            PreviewWearBackground(
                                showBackground = preview.previewInfo.showBackground,
                                backgroundColor = preview.previewInfo.backgroundColor
                            ) { preview() }
                        }
                    }
                    .waitForActivity()
                    .waitForComposeView()
            }
            .configure {
                captureMethod = ::pixelCopyCapture
                hideSoftKeyboard = false
            }
            .generateDiffs(true)
            .waitForIdleSync()
            .assertSame(
                name = AndroidPreviewScreenshotIdBuilder(preview)
                    .doNotIgnoreMethodParametersType()
                    .encodeUnsafeCharacters()
                    .build()
                    .replace("sergio.sastre.composable.preview.scanner.", "")
            )
    }
}

// Additional to support @Preview's 'showBackground' and 'backgroundColor' properties
@Composable
private fun PreviewWearBackground(
    showBackground: Boolean,
    backgroundColor: Long,
    content: @Composable () -> Unit
) {
    when (showBackground) {
        false -> content()
        true -> {
            val color = when (backgroundColor != 0L) {
                true -> Color(backgroundColor)
                false -> Color.Black
            }
            Box(Modifier.background(color)) {
                content()
            }
        }
    }
}