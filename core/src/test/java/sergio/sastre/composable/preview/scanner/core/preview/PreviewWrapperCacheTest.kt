package sergio.sastre.composable.preview.scanner.core.preview

import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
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

    /** Defines its own copy of [isolated], as a tool that reloads project classes would. */
    private class IsolatingClassLoader(
        parent: ClassLoader,
        private val isolated: String,
    ) : ClassLoader(parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name != isolated) return super.loadClass(name, resolve)
            synchronized(getClassLoadingLock(name)) {
                findLoadedClass(name)?.let { return it }
                val bytes = parent.getResourceAsStream(name.replace('.', '/') + ".class")!!
                    .use { it.readBytes() }
                return defineClass(name, bytes, 0, bytes.size)
            }
        }
    }

    @Test
    fun `a reloaded wrapper class gets its own instance`() {
        val name = Wrapper::class.java.name
        val parent = Wrapper::class.java.classLoader
        val previous = IsolatingClassLoader(parent, name).loadClass(name)
        val reloaded = IsolatingClassLoader(parent, name).loadClass(name)

        PreviewWrapperCache.getProviderAndWrapMethod(name, previous.classLoader)
        val (provider, _) = PreviewWrapperCache.getProviderAndWrapMethod(name, reloaded.classLoader)!!

        // Caching by name would keep serving the instance of the class that was replaced.
        assertSame(reloaded, provider.javaClass)
    }
}
