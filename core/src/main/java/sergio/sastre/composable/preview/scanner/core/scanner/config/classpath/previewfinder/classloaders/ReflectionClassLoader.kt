package sergio.sastre.composable.preview.scanner.core.scanner.config.classpath.previewfinder.classloaders

import io.github.classgraph.ClassInfo

internal class ReflectionClassLoader(
    private val classLoader: java.lang.ClassLoader = ReflectionClassLoader::class.java.classLoader,
) : ClassLoader {
    override fun loadClass(classInfo: ClassInfo): Class<*> =
        Class.forName(classInfo.name, false, classLoader)
}
