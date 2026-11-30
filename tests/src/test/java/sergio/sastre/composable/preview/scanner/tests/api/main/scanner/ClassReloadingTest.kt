package sergio.sastre.composable.preview.scanner.tests.api.main.scanner

import androidx.compose.runtime.Composer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import sergio.sastre.composable.preview.scanner.android.AndroidComposablePreviewScanner
import sergio.sastre.composable.preview.scanner.core.preview.ComposablePreviewWithResult
import sergio.sastre.composable.preview.scanner.core.preview.getAnnotation
import java.lang.reflect.Proxy
import kotlin.reflect.KClass

annotation class ReloadableConfig(val target: KClass<*>)

object ReloadRecorder {
    @JvmField
    var lastPreviewClass: Class<*>? = null

    @JvmField
    var lastWrapperInstance: Any? = null

    fun reset() {
        lastPreviewClass = null
        lastWrapperInstance = null
    }
}

object ClassReloadingSandboxRunner {
    private const val FIXTURE_PACKAGE = "classreloading.fixture"

    @JvmStatic
    fun scanAndInvoke() {
        val preview = AndroidComposablePreviewScanner()
            .scanPackageTrees(FIXTURE_PACKAGE)
            .includePrivatePreviews()
            .getPreviews()
            .single()

        ComposablePreviewWithResult::class.java
            .getMethod("invoke", Composer::class.java, Int::class.javaPrimitiveType)
            .invoke(preview, createStubComposer(), 0)
    }

    @JvmStatic
    fun scanAndGetAnnotationParamClass(): Class<*> {
        val preview = AndroidComposablePreviewScanner()
            .scanPackageTrees(FIXTURE_PACKAGE)
            .includeAnnotationInfoForAllOf(ReloadableConfig::class.java)
            .includePrivatePreviews()
            .getPreviews()
            .single()

        return preview.getAnnotation<ReloadableConfig>()!!.target.java
    }

    private fun createStubComposer(): Composer =
        Proxy.newProxyInstance(
            Composer::class.java.classLoader,
            arrayOf(Composer::class.java),
        ) { proxy, method, _ ->
            when {
                method.name == "shouldExecute" -> true
                method.returnType == Composer::class.java -> proxy
                method.returnType == Boolean::class.javaPrimitiveType -> false
                method.returnType == Int::class.javaPrimitiveType -> 0
                method.returnType == Long::class.javaPrimitiveType -> 0L
                method.returnType == Float::class.javaPrimitiveType -> 0f
                method.returnType == Double::class.javaPrimitiveType -> 0.0
                method.returnType == Short::class.javaPrimitiveType -> 0.toShort()
                method.returnType == Byte::class.javaPrimitiveType -> 0.toByte()
                method.returnType == Char::class.javaPrimitiveType -> '\u0000'
                else -> null
            }
        } as Composer
}

/**
 * Verifies that ComposablePreviewScanner works cleanly when host tools (such as hot-reload or
 * live-preview environments) keep a long-lived `ClassLoader` for the scanner while delegating
 * user project classes to a swappable child `ClassLoader` across reloads.
 *
 * Resolving user classes with `Class.forName` records the long-lived `ClassLoader` as an
 * initiating loader, permanently pinning the first loaded `Class` (serving stale code after
 * reload and preventing GC of old loaders). Likewise, caching `@PreviewWrapper` providers by
 * class name rather than `Class<*>` would keep returning instances of replaced wrapper classes.
 *
 * These tests run the public scanning, invocation, and `getAnnotation` APIs inside a sandboxed
 * [ReloadingClassLoader] to guard against both regressions.
 */
class ClassReloadingTest {

    private open class ChildFirstClassLoader(
        parent: ClassLoader,
        private val shouldSelfDefine: (String) -> Boolean,
    ) : ClassLoader(parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (!shouldSelfDefine(name)) {
                return super.loadClass(name, resolve)
            }
            synchronized(this) {
                val loaded = findLoadedClass(name) ?: defineFromParentBytes(name)
                if (resolve) resolveClass(loaded)
                return loaded
            }
        }

        private fun defineFromParentBytes(name: String): Class<*> {
            val resource = name.replace('.', '/') + ".class"
            val bytes = parent.getResourceAsStream(resource)?.use { it.readBytes() }
                ?: throw ClassNotFoundException(name)
            return defineClass(name, bytes, 0, bytes.size)
        }
    }

    private class ReloadingClassLoader(
        parent: ClassLoader,
        selfDefinedPrefixes: List<String>,
        runnerClassName: String,
        private val reloadablePrefix: String,
    ) : ChildFirstClassLoader(
        parent = parent,
        shouldSelfDefine = { name ->
            name == runnerClassName ||
                name.startsWith("$runnerClassName$") ||
                selfDefinedPrefixes.any { name.startsWith(it) }
        },
    ) {
        private var delegate: ClassLoader = newIsolatedDelegate()

        fun reload() {
            delegate = newIsolatedDelegate()
        }

        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name.startsWith(reloadablePrefix)) {
                return delegate.loadClass(name)
            }
            return super.loadClass(name, resolve)
        }

        private fun newIsolatedDelegate(): ClassLoader =
            ChildFirstClassLoader(
                parent = parent,
                shouldSelfDefine = { it.startsWith(reloadablePrefix) },
            )
    }

    private fun newSandboxLoader(): ReloadingClassLoader =
        ReloadingClassLoader(
            parent = requireNotNull(ClassReloadingTest::class.java.classLoader),
            selfDefinedPrefixes = listOf(
                "sergio.sastre.composable.preview.scanner.core.",
                "sergio.sastre.composable.preview.scanner.android.",
            ),
            runnerClassName = ClassReloadingSandboxRunner::class.java.name,
            reloadablePrefix = "classreloading.fixture.",
        )

    private fun ClassLoader.runScanAndInvoke() {
        ReloadRecorder.reset()
        val runner = loadClass(ClassReloadingSandboxRunner::class.java.name)
        runner.getMethod("scanAndInvoke").invoke(null)
    }

    private fun ClassLoader.runScanAndGetAnnotationParamClass(): Class<*> {
        val runner = loadClass(ClassReloadingSandboxRunner::class.java.name)
        return runner.getMethod("scanAndGetAnnotationParamClass").invoke(null) as Class<*>
    }

    @Before
    fun setUp() {
        ReloadRecorder.reset()
    }

    @Test
    fun `GIVEN a reloadable classloader WHEN a preview class is reloaded THEN scanning and invoking executes the reloaded preview class`() {
        val loader = newSandboxLoader()

        loader.runScanAndInvoke()
        val firstPreviewClass = ReloadRecorder.lastPreviewClass

        loader.reload()

        loader.runScanAndInvoke()
        val secondPreviewClass = ReloadRecorder.lastPreviewClass

        assertNotNull(firstPreviewClass)
        assertNotNull(secondPreviewClass)
        assertEquals("classreloading.fixture.ReloadablePreviewsKt", firstPreviewClass!!.name)
        assertEquals("classreloading.fixture.ReloadablePreviewsKt", secondPreviewClass!!.name)
        assertNotSame(firstPreviewClass, secondPreviewClass)
        assertNotSame(firstPreviewClass.classLoader, secondPreviewClass.classLoader)
        // Class.forName after reload returns v2 only if nothing in the v1 scan/invoke pipeline
        // bound `loader` as an initiating loader of v1.
        assertSame(secondPreviewClass, Class.forName(secondPreviewClass.name, false, loader))
    }

    @Test
    fun `GIVEN a reloadable classloader WHEN a preview wrapper class is reloaded THEN invoking the preview uses a new instance of the reloaded wrapper class`() {
        val loader = newSandboxLoader()

        loader.runScanAndInvoke()
        val firstWrapper = ReloadRecorder.lastWrapperInstance

        loader.runScanAndInvoke()
        val cachedWrapper = ReloadRecorder.lastWrapperInstance
        assertSame(firstWrapper, cachedWrapper)

        loader.reload()

        loader.runScanAndInvoke()
        val reloadedWrapper = ReloadRecorder.lastWrapperInstance

        assertNotNull(firstWrapper)
        assertNotNull(reloadedWrapper)
        assertEquals("classreloading.fixture.ReloadableWrapper", firstWrapper!!.javaClass.name)
        assertEquals("classreloading.fixture.ReloadableWrapper", reloadedWrapper!!.javaClass.name)
        assertNotSame(firstWrapper, reloadedWrapper)
        assertNotSame(firstWrapper.javaClass, reloadedWrapper.javaClass)
        assertNotSame(firstWrapper.javaClass.classLoader, reloadedWrapper.javaClass.classLoader)
        assertSame(reloadedWrapper.javaClass, Class.forName(reloadedWrapper.javaClass.name, false, loader))
    }

    @Test
    fun `GIVEN a reloadable classloader WHEN a KClass annotation parameter class is reloaded THEN getAnnotation resolves the reloaded class`() {
        val loader = newSandboxLoader()

        val firstClass = loader.runScanAndGetAnnotationParamClass()
        loader.reload()
        val secondClass = loader.runScanAndGetAnnotationParamClass()

        assertEquals("classreloading.fixture.ReloadableReferencedClass", firstClass.name)
        assertEquals("classreloading.fixture.ReloadableReferencedClass", secondClass.name)
        assertNotSame(firstClass, secondClass)
        assertNotSame(firstClass.classLoader, secondClass.classLoader)
        assertSame(secondClass, Class.forName(secondClass.name, false, loader))
    }
}
