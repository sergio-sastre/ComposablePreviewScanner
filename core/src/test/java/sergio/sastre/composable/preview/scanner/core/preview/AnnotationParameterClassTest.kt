package sergio.sastre.composable.preview.scanner.core.preview

import org.junit.Assert.assertFalse
import org.junit.Test

class AnnotationParameterClassTest {

    private class TrackingClassLoader(parent: ClassLoader) : ClassLoader(parent) {
        fun isInitiatingLoaderOf(name: String): Boolean = findLoadedClass(name) != null
    }

    class Referenced

    @Test
    fun `resolving a KClass annotation parameter does not record the loader as its initiating loader`() {
        val name = Referenced::class.java.name
        val loader = TrackingClassLoader(Referenced::class.java.classLoader)

        loadAnnotationParameterClass(name, loader)

        // Class.forName records the loader as an initiating loader, binding the class to it for good.
        assertFalse(loader.isInitiatingLoaderOf(name))
    }
}
