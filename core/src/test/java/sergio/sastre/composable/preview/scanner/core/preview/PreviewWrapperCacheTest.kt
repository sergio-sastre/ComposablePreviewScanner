package sergio.sastre.composable.preview.scanner.core.preview

import org.junit.Assert.assertFalse
import org.junit.Test

class PreviewWrapperCacheTest {

    private class TrackingClassLoader(parent: ClassLoader) : ClassLoader(parent) {
        fun isInitiatingLoaderOf(name: String): Boolean = findLoadedClass(name) != null
    }

    class Wrapper

    @Test
    fun `resolving a wrapper does not record the loader as its initiating loader`() {
        val name = Wrapper::class.java.name
        val loader = TrackingClassLoader(Wrapper::class.java.classLoader)

        PreviewWrapperCache.getProviderAndWrapMethod(name, loader)

        // Class.forName records the loader as an initiating loader, binding the wrapper to it for good.
        assertFalse(loader.isInitiatingLoaderOf(name))
    }
}
