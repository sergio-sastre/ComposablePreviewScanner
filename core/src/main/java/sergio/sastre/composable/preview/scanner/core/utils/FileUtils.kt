package sergio.sastre.composable.preview.scanner.core.utils

import java.io.File
import java.util.Locale

/**
 * Returns a file with the give fileName located in src/test
 */
fun testFilePath(fileName: String): File {
    val path = System.getProperty("user.dir")
    return File("$path/src/test", fileName)
}

/**
 * Returns the assets directory located in src/androidTest$flavourName/assets
 */
internal fun assetsDirPath(variantName: String = ""): File {
    val path = System.getProperty("user.dir")
    val capitalizedVariantName = variantName.replaceFirstChar {
        if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
    }
    return File("$path/src/androidTest${capitalizedVariantName}/assets")
}

/**
 * Returns a file with the give fileName from assets located in src/androidTest$flavourName
 */
fun assetsFilePath(fileName: String, variantName: String = ""): File =
    File(assetsDirPath(variantName), fileName)