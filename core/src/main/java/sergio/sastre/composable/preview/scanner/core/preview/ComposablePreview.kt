package sergio.sastre.composable.preview.scanner.core.preview

import androidx.compose.runtime.Composable
import io.github.classgraph.AnnotationClassRef
import io.github.classgraph.AnnotationInfoList
import java.lang.ref.SoftReference
import java.lang.reflect.Method
import java.util.WeakHashMap
import kotlin.reflect.KClass
import kotlin.reflect.KParameter
import kotlin.reflect.full.primaryConstructor

/**
 * A Unique ComposablePreview.
 *
 * @Composable methods annotated with multi @Preview result into
 * one ComposablePreview per @Preview, each of them identified by its [previewInfo]
 *
 * @Composable methods that take @PreviewParameter as argument result into
 * one ComposablePreview per parameter, each of them identified by its [previewIndex]
 */
interface ComposablePreviewWithResult<T, R> {
    val previewInfo: T
    val previewIndex: Int?
    val previewIndexDisplayName: String?
    val otherAnnotationsInfo: AnnotationInfoList?
    val declaringClass: String
    val methodName: String
    val methodParametersType: String

    @Composable
    operator fun invoke(): R
}

interface ComposablePreview<T> : ComposablePreviewWithResult<T, Unit>

/**
 * Gets the T annotation if saved via ScanResultFilter#includeAnnotationInfoForAllOf(...).
 * It uses reflection for that.
 *
 * WARNING: This might cause issues with:
 * 1. Repeatable annotations -> if duplicated only one is taken
 * 2. Annotations that have as params any of the following types (throws exceptions):
 *  2.1. Annotation
 */
inline fun <reified T : Annotation> ComposablePreview<*>.getAnnotation(): T? =
    (this as ComposablePreviewWithResult<*, *>).getAnnotation<T>()

inline fun <reified T : Annotation> ComposablePreviewWithResult<*, *>.getAnnotation(): T? {
    val annotationParams = otherAnnotationsInfo
        ?.filter { it.name == T::class.java.name }
        ?.firstOrNull()?.parameterValues
        ?: return null
    val annotationValues = mutableMapOf<KParameter, Any?>()

    val primaryConstructor = T::class.primaryConstructor
    for (paramName in annotationParams.map { it.name }) {
        val paramValue = annotationParams.getValue(paramName)
        val parameter = primaryConstructor?.parameters?.find { it.name == paramName }
        if (parameter != null) {
            val parameterType = parameter.type.classifier as? KClass<*>
            val value = when {
                parameterType?.java?.isEnum == true -> {
                    // Resolve enum constant by its name
                    parameterType.java.enumConstants.firstOrNull { enumConstant ->
                        (enumConstant as? Enum<*>)?.name == paramValue.toString()
                            .substringAfterLast(".")
                    }
                }

                parameterType == KClass::class -> {
                    (paramValue as? AnnotationClassRef)?.let {
                        loadAnnotationParameterClass(it.name)
                    } ?: paramValue
                }

                else -> paramValue
            }
            annotationValues[parameter] = value
        }
    }

    return when (primaryConstructor != null) {
        true -> {
            try {
                primaryConstructor.callBy(annotationValues)
            } catch (e: Exception) {
                throw e
            }
        }

        false -> null
    }
}

/**
 * Resolves a class referenced by a `KClass` annotation parameter, for [getAnnotation].
 */
@PublishedApi
internal fun loadAnnotationParameterClass(
    className: String,
    classLoader: ClassLoader = ComposablePreviewWithResult::class.java.classLoader,
): KClass<*> = classLoader.loadClass(className).kotlin

/**
 * A thread-safe in-memory cache for PreviewWrapperProvider instances and their Wrap method.
 * Internal to the core module to avoid leaking state to users while remaining accessible to extensions.
 */
internal object PreviewWrapperCache {
    // Keyed by class rather than name: a reloaded wrapper class is a different class that needs its
    // own instance. Values are wrapped in SoftReference so instance/Method strong refs back to
    // Class<*> do not defeat WeakHashMap's weak keys, letting discarded classes and loaders be
    // collected while staying compatible with all Android API levels (ClassValue requires API 34+).
    private val cache = WeakHashMap<Class<*>, SoftReference<Pair<Any, Method?>>>()

    private fun resolve(type: Class<*>): Pair<Any, Method?> {
        val instance = type
            .getDeclaredConstructor()
            .apply { isAccessible = true }
            .newInstance()
        // Find Wrap(Function2, Composer, Int)
        val wrapMethod = type.declaredMethods
            .find { method ->
                if (method.name != "Wrap") return@find false
                val parameterTypes = method.parameterTypes
                parameterTypes.size == 3 &&
                        parameterTypes[0].name == "kotlin.jvm.functions.Function2" &&
                        parameterTypes[1].name == "androidx.compose.runtime.Composer"
            }
            ?.apply { isAccessible = true }
        return instance to wrapMethod
    }

    fun getProviderAndWrapMethod(
        className: String,
        classLoader: ClassLoader = PreviewWrapperCache::class.java.classLoader,
    ): Pair<Any, Method?>? {
        return try {
            val type = classLoader.loadClass(className)
            synchronized(cache) {
                cache[type]?.get()?.let { return it }
            }
            val value = resolve(type)
            synchronized(cache) {
                cache[type]?.get()?.let { return it }
                cache[type] = SoftReference(value)
                value
            }
        } catch (e: Exception) {
            null
        }
    }
}
