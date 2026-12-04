import java.io.DataInputStream
import java.io.File
import java.util.Properties
import javax.xml.parsers.SAXParserFactory
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

/**
 * Checks compiled JVM bytecode (.class files) of pure-JVM modules (like :core and :android)
 * against the Android SDK's `api-versions.xml` (the same database Android Lint's NewApi uses)
 * to catch usages of JDK/Android APIs unavailable on `minSdk`.
 *
 * Uses only standard JDK APIs (zero extra plugins or dependencies).
 */
abstract class CheckAndroidApiCompatibilityTask : DefaultTask() {

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val classDirs: ConfigurableFileCollection

    @get:Input
    abstract val minSdk: Property<Int>

    private data class ApiClassInfo(
        val since: Int,
        val parents: MutableList<Pair<String, Int>> = mutableListOf(),
        val methods: MutableMap<String, Int> = mutableMapOf(),
        val fields: MutableMap<String, Int> = mutableMapOf(),
    )

    private sealed interface InheritedMemberResult {
        object Allowed : InheritedMemberResult
        data class RequiresApi(val platformOwner: String, val since: Int) : InheritedMemberResult
        data class NotAvailable(val platformOwner: String) : InheritedMemberResult
    }

    private data class ClassBytecodeRefs(
        val thisClass: String,
        val isInterface: Boolean,
        val superClass: String?,
        val interfaces: List<String>,
        val declaredMethods: Map<String, Int>, // name+descriptor -> access_flags
        val declaredFields: Set<String>,       // field name
        val referencedClasses: Set<String>,
        val referencedMethods: Set<Pair<String, String>>, // (owner, name+descriptor)
        val referencedFields: Set<Pair<String, String>>,  // (owner, name)
    )

    @TaskAction
    fun check() {
        val targetMinSdk = minSdk.get()
        val apiVersionsFile = findApiVersionsXml()
        val apiIndex = parseApiVersions(apiVersionsFile)

        val scannedClasses = linkedMapOf<String, ClassBytecodeRefs>()
        classDirs.asFileTree.matching { include("**/*.class") }.forEach { classFile ->
            val refs = readClassBytecodeRefs(classFile)
            if (refs.thisClass.isNotEmpty()) {
                scannedClasses[refs.thisClass] = refs
            }
        }

        val violations = sortedSetOf<String>()

        for (refs in scannedClasses.values) {
            val classDisplay = refs.thisClass.replace('/', '.')

            for (rawClassName in refs.referencedClasses) {
                val internalName = unwrapArrayType(rawClassName) ?: continue
                if (!isCheckedJdkOrAndroidType(internalName)) continue
                val info = apiIndex[internalName]
                if (info == null) {
                    violations.add(
                        "$classDisplay -> class ${internalName.replace('/', '.')} is not available on Android"
                    )
                } else if (info.since > targetMinSdk) {
                    violations.add(
                        "$classDisplay -> class ${internalName.replace('/', '.')} requires Android API ${info.since} (minSdk=$targetMinSdk)"
                    )
                }
            }

            for ((rawOwner, methodKey) in refs.referencedMethods) {
                val owner = unwrapArrayType(rawOwner) ?: continue
                if (isCheckedJdkOrAndroidType(owner)) {
                    if (isD8BackportedMethod(owner, methodKey)) continue
                    val ownerInfo = apiIndex[owner] ?: continue // already reported as missing class
                    if (ownerInfo.since > targetMinSdk) continue // already reported as class violation

                    val since = resolveMemberSince(apiIndex, owner, methodKey, isMethod = true)
                    if (since == null) {
                        violations.add(
                            "$classDisplay -> method ${owner.replace('/', '.')}.$methodKey is not available on Android"
                        )
                    } else if (since > targetMinSdk) {
                        violations.add(
                            "$classDisplay -> method ${owner.replace('/', '.')}.$methodKey requires Android API $since (minSdk=$targetMinSdk)"
                        )
                    }
                } else if (
                    owner in scannedClasses &&
                    !methodKey.startsWith("<init>(") &&
                    !methodKey.startsWith("<clinit>(")
                ) {
                    when (
                        val inherited = resolveInheritedPlatformMember(
                            scannedClasses = scannedClasses,
                            apiIndex = apiIndex,
                            localOwner = owner,
                            memberKey = methodKey,
                            isMethod = true,
                            targetMinSdk = targetMinSdk,
                        )
                    ) {
                        is InheritedMemberResult.RequiresApi -> violations.add(
                            "$classDisplay -> method ${owner.replace('/', '.')}.$methodKey " +
                                "(inherited from ${inherited.platformOwner.replace('/', '.')}) requires Android API ${inherited.since} (minSdk=$targetMinSdk)"
                        )
                        is InheritedMemberResult.NotAvailable -> violations.add(
                            "$classDisplay -> method ${owner.replace('/', '.')}.$methodKey " +
                                "(via ${inherited.platformOwner.replace('/', '.')}) is not available on Android"
                        )
                        InheritedMemberResult.Allowed -> Unit
                    }
                }
            }

            for ((rawOwner, fieldName) in refs.referencedFields) {
                val owner = unwrapArrayType(rawOwner) ?: continue
                if (isCheckedJdkOrAndroidType(owner)) {
                    val ownerInfo = apiIndex[owner] ?: continue
                    if (ownerInfo.since > targetMinSdk) continue

                    val since = resolveMemberSince(apiIndex, owner, fieldName, isMethod = false)
                    if (since == null) {
                        violations.add(
                            "$classDisplay -> field ${owner.replace('/', '.')}.$fieldName is not available on Android"
                        )
                    } else if (since > targetMinSdk) {
                        violations.add(
                            "$classDisplay -> field ${owner.replace('/', '.')}.$fieldName requires Android API $since (minSdk=$targetMinSdk)"
                        )
                    }
                } else if (owner in scannedClasses) {
                    when (
                        val inherited = resolveInheritedPlatformMember(
                            scannedClasses = scannedClasses,
                            apiIndex = apiIndex,
                            localOwner = owner,
                            memberKey = fieldName,
                            isMethod = false,
                            targetMinSdk = targetMinSdk,
                        )
                    ) {
                        is InheritedMemberResult.RequiresApi -> violations.add(
                            "$classDisplay -> field ${owner.replace('/', '.')}.$fieldName " +
                                "(inherited from ${inherited.platformOwner.replace('/', '.')}) requires Android API ${inherited.since} (minSdk=$targetMinSdk)"
                        )
                        is InheritedMemberResult.NotAvailable -> violations.add(
                            "$classDisplay -> field ${owner.replace('/', '.')}.$fieldName " +
                                "(via ${inherited.platformOwner.replace('/', '.')}) is not available on Android"
                        )
                        InheritedMemberResult.Allowed -> Unit
                    }
                }
            }
        }

        if (violations.isNotEmpty()) {
            val report = buildString {
                appendLine(
                    "Found ${violations.size} Android API compatibility violation(s) for minSdk=$targetMinSdk " +
                        "(checked against ${apiVersionsFile.name}):"
                )
                violations.forEach { appendLine("  - $it") }
            }
            throw GradleException(report)
        } else {
            logger.lifecycle("Android API compatibility check passed for minSdk=$targetMinSdk (0 violations).")
        }
    }

    /**
     * Reads class, method, and field references directly from a JVM `.class` file's constant pool.
     */
    private fun readClassBytecodeRefs(classFile: File): ClassBytecodeRefs {
        DataInputStream(classFile.inputStream().buffered()).use { input ->
            val magic = input.readInt()
            require(magic == 0xCAFEBABE.toInt()) { "Invalid class file: ${classFile.absolutePath}" }
            input.readUnsignedShort() // minor_version
            input.readUnsignedShort() // major_version

            val cpCount = input.readUnsignedShort()
            val utf8 = arrayOfNulls<String>(cpCount)
            val classNameIdx = IntArray(cpCount)
            val nameAndTypeNameIdx = IntArray(cpCount)
            val nameAndTypeDescIdx = IntArray(cpCount)
            val methodRefs = mutableListOf<Pair<Int, Int>>() // (classIdx, nameAndTypeIdx)
            val fieldRefs = mutableListOf<Pair<Int, Int>>()  // (classIdx, nameAndTypeIdx)

            var i = 1
            while (i < cpCount) {
                when (val tag = input.readUnsignedByte()) {
                    1 -> utf8[i] = input.readUTF() // CONSTANT_Utf8
                    3, 4 -> input.skipBytes(4) // Integer, Float
                    5, 6 -> { // Long, Double (occupy 2 constant pool entries)
                        input.skipBytes(8)
                        i++
                    }
                    7 -> classNameIdx[i] = input.readUnsignedShort() // CONSTANT_Class
                    8, 16, 19, 20 -> input.skipBytes(2) // String, MethodType, Module, Package
                    9 -> fieldRefs.add(input.readUnsignedShort() to input.readUnsignedShort()) // Fieldref
                    10, 11 -> methodRefs.add(input.readUnsignedShort() to input.readUnsignedShort()) // Methodref, InterfaceMethodref
                    12 -> { // CONSTANT_NameAndType
                        nameAndTypeNameIdx[i] = input.readUnsignedShort()
                        nameAndTypeDescIdx[i] = input.readUnsignedShort()
                    }
                    15 -> input.skipBytes(3) // CONSTANT_MethodHandle
                    17, 18 -> input.skipBytes(4) // CONSTANT_Dynamic, CONSTANT_InvokeDynamic
                    else -> throw GradleException("Unsupported constant pool tag $tag in ${classFile.name}")
                }
                i++
            }

            val classAccessFlags = input.readUnsignedShort()
            val isInterface = (classAccessFlags and 0x0200) != 0
            val thisClassIndex = input.readUnsignedShort()
            val thisClass = utf8[classNameIdx[thisClassIndex]].orEmpty()
            val superClassIndex = input.readUnsignedShort()
            val superClass = if (superClassIndex > 0) utf8[classNameIdx[superClassIndex]] else null

            val interfacesCount = input.readUnsignedShort()
            val interfaces = ArrayList<String>(interfacesCount)
            repeat(interfacesCount) {
                val ifaceIndex = input.readUnsignedShort()
                utf8[classNameIdx[ifaceIndex]]?.let(interfaces::add)
            }

            val classes = mutableSetOf<String>()
            for (idx in 1 until cpCount) {
                val nameIndex = classNameIdx[idx]
                if (nameIndex > 0) {
                    utf8[nameIndex]?.let(classes::add)
                }
            }

            val declaredFields = mutableSetOf<String>()
            val fieldsCount = input.readUnsignedShort()
            repeat(fieldsCount) {
                input.readUnsignedShort() // access_flags
                val nameIndex = input.readUnsignedShort()
                val descIndex = input.readUnsignedShort()
                utf8[nameIndex]?.let(declaredFields::add)
                utf8[descIndex]?.let { collectDescriptorClasses(it, classes) }
                skipAttributes(input)
            }

            val declaredMethods = mutableMapOf<String, Int>()
            val methodsCount = input.readUnsignedShort()
            repeat(methodsCount) {
                val methodAccessFlags = input.readUnsignedShort()
                val nameIndex = input.readUnsignedShort()
                val descIndex = input.readUnsignedShort()
                val name = utf8[nameIndex]
                val desc = utf8[descIndex]
                if (desc != null) {
                    collectDescriptorClasses(desc, classes)
                    if (name != null) {
                        declaredMethods["$name$desc"] = methodAccessFlags
                    }
                }
                skipAttributes(input)
            }

            val methods = mutableSetOf<Pair<String, String>>()
            for ((ownerIdx, natIdx) in methodRefs) {
                val owner = utf8[classNameIdx[ownerIdx]] ?: continue
                val name = utf8[nameAndTypeNameIdx[natIdx]] ?: continue
                val desc = utf8[nameAndTypeDescIdx[natIdx]] ?: continue
                if (!isD8DesugaredBootstrapOwner(owner)) {
                    collectDescriptorClasses(desc, classes)
                }
                methods.add(owner to "$name$desc")
            }

            val fields = mutableSetOf<Pair<String, String>>()
            for ((ownerIdx, natIdx) in fieldRefs) {
                val owner = utf8[classNameIdx[ownerIdx]] ?: continue
                val name = utf8[nameAndTypeNameIdx[natIdx]] ?: continue
                utf8[nameAndTypeDescIdx[natIdx]]?.let { collectDescriptorClasses(it, classes) }
                fields.add(owner to name)
            }

            return ClassBytecodeRefs(
                thisClass = thisClass,
                isInterface = isInterface,
                superClass = superClass,
                interfaces = interfaces,
                declaredMethods = declaredMethods,
                declaredFields = declaredFields,
                referencedClasses = classes,
                referencedMethods = methods,
                referencedFields = fields,
            )
        }
    }

    private fun collectDescriptorClasses(descriptor: String, out: MutableSet<String>) {
        var i = 0
        while (i < descriptor.length) {
            if (descriptor[i] == 'L') {
                val semi = descriptor.indexOf(';', i + 1)
                if (semi > i + 1) {
                    out.add(descriptor.substring(i + 1, semi))
                    i = semi + 1
                    continue
                }
            }
            i++
        }
    }

    private fun skipAttributes(input: DataInputStream) {
        val attributesCount = input.readUnsignedShort()
        repeat(attributesCount) {
            input.readUnsignedShort() // attribute_name_index
            val length = input.readInt()
            skipFully(input, length)
        }
    }

    private fun skipFully(input: DataInputStream, bytesToSkip: Int) {
        var remaining = bytesToSkip
        while (remaining > 0) {
            val skipped = input.skipBytes(remaining)
            if (skipped <= 0) break
            remaining -= skipped
        }
    }

    /**
     * Resolves a member referenced on a scanned local subclass by walking its local superclass/interface
     * hierarchy. Returns [InheritedMemberResult.Allowed] for locally declared members, D8 backports,
     * members available on [targetMinSdk], or when an unscanned non-platform supertype could declare it;
     * [InheritedMemberResult.RequiresApi] when the lowest platform `since` exceeds [targetMinSdk]; or
     * [InheritedMemberResult.NotAvailable] when all reachable parents are platform types and none
     * declares the member in `api-versions.xml`.
     */
    private fun resolveInheritedPlatformMember(
        scannedClasses: Map<String, ClassBytecodeRefs>,
        apiIndex: Map<String, ApiClassInfo>,
        localOwner: String,
        memberKey: String,
        isMethod: Boolean,
        targetMinSdk: Int,
    ): InheritedMemberResult {
        val visitedLocal = mutableSetOf<String>()
        val platformParents = linkedSetOf<String>()
        var hasUnscannedExternalParent = false

        fun collectParents(className: String): Boolean {
            if (!visitedLocal.add(className)) return false
            val local = scannedClasses[className] ?: return false
            val declaredLocally = if (isMethod) {
                val methodAccess = local.declaredMethods[memberKey]
                val isStaticInterfaceMethod =
                    methodAccess != null && local.isInterface && (methodAccess and 0x0008) != 0
                methodAccess != null && (className == localOwner || !isStaticInterfaceMethod)
            } else {
                memberKey in local.declaredFields
            }
            if (declaredLocally) return true

            val directParents = buildList {
                local.superClass?.let(::add)
                addAll(local.interfaces)
            }
            for (parent in directParents) {
                if (parent in scannedClasses) {
                    if (collectParents(parent)) return true
                } else if (isCheckedJdkOrAndroidType(parent)) {
                    platformParents.add(parent)
                } else {
                    hasUnscannedExternalParent = true
                }
            }
            return false
        }

        if (collectParents(localOwner)) {
            return InheritedMemberResult.Allowed
        }

        var bestMatch: Pair<String, Int>? = null
        var checkedPlatformParent: String? = null
        var hasSkippedPlatformParent = false
        for (platformOwner in platformParents) {
            if (isMethod && isD8BackportedMethod(platformOwner, memberKey)) {
                return InheritedMemberResult.Allowed
            }
            val ownerInfo = apiIndex[platformOwner]
            if (ownerInfo == null || ownerInfo.since > targetMinSdk) {
                hasSkippedPlatformParent = true // already reported as class violation
                continue
            }
            if (checkedPlatformParent == null) {
                checkedPlatformParent = platformOwner
            }
            val since = resolveMemberSince(apiIndex, platformOwner, memberKey, isMethod) ?: continue
            if (bestMatch == null || since < bestMatch.second) {
                bestMatch = platformOwner to since
            }
        }

        if (bestMatch != null) {
            return if (bestMatch.second > targetMinSdk) {
                InheritedMemberResult.RequiresApi(bestMatch.first, bestMatch.second)
            } else {
                InheritedMemberResult.Allowed
            }
        }

        return if (!hasUnscannedExternalParent && !hasSkippedPlatformParent && checkedPlatformParent != null) {
            InheritedMemberResult.NotAvailable(checkedPlatformParent)
        } else {
            InheritedMemberResult.Allowed
        }
    }

    private fun unwrapArrayType(raw: String): String? {
        if (!raw.startsWith("[")) return raw
        val elem = raw.trimStart('[')
        return if (elem.startsWith("L") && elem.endsWith(";")) {
            elem.substring(1, elem.length - 1)
        } else {
            null // primitive array like [I
        }
    }

    /**
     * Methods automatically backported by D8/R8 down to API 1 without coreLibraryDesugaring
     * (commonly emitted by Kotlin data classes targeting JVM 8+).
     */
    private fun isD8BackportedMethod(owner: String, methodKey: String): Boolean =
        when (owner) {
            "java/lang/Boolean" -> methodKey == "hashCode(Z)I"
            "java/lang/Byte" -> methodKey == "hashCode(B)I"
            "java/lang/Short" -> methodKey == "hashCode(S)I"
            "java/lang/Character" -> methodKey == "hashCode(C)I"
            "java/lang/Integer" -> methodKey == "hashCode(I)I"
            "java/lang/Long" -> methodKey == "hashCode(J)I"
            "java/lang/Float" -> methodKey == "hashCode(F)I"
            "java/lang/Double" -> methodKey == "hashCode(D)I"
            else -> false
        }

    private fun isD8DesugaredBootstrapOwner(internalName: String): Boolean =
        internalName == "java/lang/invoke/LambdaMetafactory" ||
            internalName == "java/lang/invoke/StringConcatFactory"

    private fun isCheckedJdkOrAndroidType(internalName: String): Boolean {
        if (isD8DesugaredBootstrapOwner(internalName)) {
            return false // Desugared by D8
        }
        return internalName.startsWith("java/") ||
            internalName.startsWith("javax/") ||
            internalName.startsWith("android/")
    }

    private fun resolveMemberSince(
        apiIndex: Map<String, ApiClassInfo>,
        owner: String,
        memberKey: String,
        isMethod: Boolean,
    ): Int? {
        val isConstructor = isMethod && (memberKey.startsWith("<init>(") || memberKey.startsWith("<clinit>("))
        var bestSince: Int? = null
        val visited = mutableSetOf<String>()

        fun dfs(className: String, inheritedMinSince: Int) {
            if (!visited.add("$className@$inheritedMinSince")) return
            val info = apiIndex[className] ?: return
            val effectiveClassSince = maxOf(inheritedMinSince, info.since)

            val memberSince = if (isMethod) info.methods[memberKey] else info.fields[memberKey]
            if (memberSince != null) {
                val effectiveSince = maxOf(effectiveClassSince, memberSince)
                if (bestSince == null || effectiveSince < bestSince!!) {
                    bestSince = effectiveSince
                }
            }

            if (isConstructor) return
            for ((parentName, edgeSince) in info.parents) {
                dfs(parentName, maxOf(inheritedMinSince, edgeSince))
            }
        }

        dfs(owner, 1)
        return bestSince
    }

    private fun parseApiVersions(file: File): Map<String, ApiClassInfo> {
        val result = HashMap<String, ApiClassInfo>(8192)
        val parser = SAXParserFactory.newInstance().newSAXParser()
        parser.parse(
            file,
            object : DefaultHandler() {
                private var current: ApiClassInfo? = null

                private fun parseSince(raw: String?, default: Int): Int =
                    raw?.substringBefore('.')?.toIntOrNull() ?: default

                override fun startElement(
                    uri: String?,
                    localName: String?,
                    qName: String,
                    attributes: Attributes,
                ) {
                    when (qName) {
                        "class" -> {
                            val name = attributes.getValue("name") ?: return
                            val since = parseSince(attributes.getValue("since"), 1)
                            val info = ApiClassInfo(since = since)
                            result[name] = info
                            current = info
                        }
                        "extends", "implements" -> {
                            val name = attributes.getValue("name") ?: return
                            val since = parseSince(attributes.getValue("since"), 1)
                            current?.parents?.add(name to since)
                        }
                        "method" -> {
                            val name = attributes.getValue("name") ?: return
                            val cur = current ?: return
                            val since = parseSince(attributes.getValue("since"), cur.since)
                            cur.methods[name] = since
                        }
                        "field" -> {
                            val name = attributes.getValue("name") ?: return
                            val cur = current ?: return
                            val since = parseSince(attributes.getValue("since"), cur.since)
                            cur.fields[name] = since
                        }
                    }
                }

                override fun endElement(uri: String?, localName: String?, qName: String) {
                    if (qName == "class") current = null
                }
            },
        )
        return result
    }

    private fun findApiVersionsXml(): File {
        val sdkDir = resolveAndroidSdkDir()
            ?: throw GradleException(
                "Android SDK directory not found. Set ANDROID_HOME, ANDROID_SDK_ROOT, or sdk.dir in local.properties."
            )
        val platformsDir = File(sdkDir, "platforms")
        val candidates = platformsDir.listFiles()
            ?.filter { it.isDirectory && File(it, "data/api-versions.xml").isFile }
            ?.sortedByDescending { it.name.removePrefix("android-").substringBefore('.').toIntOrNull() ?: 0 }
            .orEmpty()

        return candidates.firstOrNull()?.let { File(it, "data/api-versions.xml") }
            ?: throw GradleException("Could not find data/api-versions.xml under ${platformsDir.absolutePath}")
    }

    private fun resolveAndroidSdkDir(): File? {
        val localProps = project.rootProject.file("local.properties")
        if (localProps.isFile) {
            val props = Properties().apply { localProps.inputStream().use(::load) }
            props.getProperty("sdk.dir")?.let { File(it) }?.takeIf { it.isDirectory }?.let { return it }
        }
        listOf("ANDROID_HOME", "ANDROID_SDK_ROOT")
            .mapNotNull { System.getenv(it) }
            .map { File(it) }
            .firstOrNull { it.isDirectory }
            ?.let { return it }
        return null
    }
}

val checkAndroidApiCompatibility = tasks.register<CheckAndroidApiCompatibilityTask>("checkAndroidApiCompatibility") {
    group = "verification"
    description = "Checks :core and :android bytecode against Android SDK api-versions.xml for minSdk compatibility."
    dependsOn(":core:classes", ":android:classes")

    minSdk.set(21)
    classDirs.from(
        project(":core").layout.buildDirectory.dir("classes/kotlin/main"),
        project(":core").layout.buildDirectory.dir("classes/java/main"),
        project(":android").layout.buildDirectory.dir("classes/kotlin/main"),
        project(":android").layout.buildDirectory.dir("classes/java/main"),
    )
}
