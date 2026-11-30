package classreloading.fixture

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.tooling.preview.PreviewWrapperProvider
import sergio.sastre.composable.preview.scanner.tests.api.main.scanner.ReloadRecorder
import sergio.sastre.composable.preview.scanner.tests.api.main.scanner.ReloadableConfig
import java.lang.invoke.MethodHandles

class ReloadableReferencedClass

class ReloadableWrapper : PreviewWrapperProvider {
    @Composable
    override fun Wrap(content: @Composable () -> Unit) {
        ReloadRecorder.lastWrapperInstance = this
        content()
    }
}

@Preview
@PreviewWrapper(wrapper = ReloadableWrapper::class)
@ReloadableConfig(target = ReloadableReferencedClass::class)
@Composable
private fun ReloadablePreview() {
    ReloadRecorder.lastPreviewClass = MethodHandles.lookup().lookupClass()
}
