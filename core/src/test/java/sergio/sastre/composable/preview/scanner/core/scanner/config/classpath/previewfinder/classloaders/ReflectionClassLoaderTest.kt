package sergio.sastre.composable.preview.scanner.core.scanner.config.classpath.previewfinder.classloaders

import io.github.classgraph.ClassGraph
import org.junit.Assert.assertFalse
import org.junit.Test

class ReflectionClassLoaderTest {

    private class TrackingClassLoader(parent: java.lang.ClassLoader) : java.lang.ClassLoader(parent) {
        fun isInitiatingLoaderOf(name: String): Boolean = findLoadedClass(name) != null
    }

    class Target

    @Test
    fun `loading a class does not record the loader as its initiating loader`() {
        val name = Target::class.java.name
        val loader = TrackingClassLoader(Target::class.java.classLoader)
        val classInfo = ClassGraph().enableClassInfo().acceptClasses(name).scan().use { it.getClassInfo(name) }

        ReflectionClassLoader(loader).loadClass(classInfo)

        // Class.forName(name, false, loader) records loader as an initiating loader, which binds the
        // class to it for good; a loader that later redefines project classes then sees the stale one.
        assertFalse(loader.isInitiatingLoaderOf(name))
    }
}
