// Turns your compiled code into the two files Desk Dashboard downloads from a GitHub release.
// You normally never edit this file. It works the same on Windows, Mac and Linux.
//
//   ./gradlew newSigningKey     makes your signing key, once
//   ./gradlew packagePlugin     build/plugin/plugin.zip + build/plugin/plugin.zip.sig
//   ./gradlew dexPlugin         compiles your code only (needs no key)
//   ./gradlew checkReleaseTag   used by the release workflow
//
// The checks here copy the app's own rules, so a mistake shows up now and not on the tablet.
// The signing key comes from the environment variable PLUGIN_SIGNING_KEY or from
// signing-key/plugin-signing-key.pem. The private key is never printed.

import groovy.json.JsonOutput
import java.io.ByteArrayOutputStream
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

val keyEnv = "PLUGIN_SIGNING_KEY"
val keyFile: File = rootProject.file("signing-key/plugin-signing-key.pem")
val infoFile: File = rootProject.file("plugin.properties")
val apiJar: File = rootProject.file("libs/plugin-api.jar")
val workDir: File = rootProject.file("build/plugin-work")
val outDir: File = rootProject.file("build/plugin")
val aarFile: File = layout.buildDirectory.file("outputs/aar/${project.name}-release.aar").get().asFile
val mainDir: File = file("src/main")

@Suppress("UNCHECKED_CAST")
val sdkDirectory = extra["sdkDirectory"] as Provider<Directory>
@Suppress("UNCHECKED_CAST")
val bootClasspath = extra["bootClasspath"] as Provider<List<RegularFile>>
val buildTools = extra["buildToolsVersion"] as String

// The app's limits.
val minAppApi = 2
val maxZipBytes = 5 * 1024 * 1024
val maxUnpackedBytes = 10 * 1024 * 1024
val maxManifestBytes = 64 * 1024

// The fingerprint of GridWork's own key. The app accepts "gridwork." ids only when that key signed them.
val officialFingerprint = "D79D E57A A7E9 3CCE 5E12 6BC4 305B 97CE 2F10 F9F8 3AE4 74BE F06B 1B99 1959 C8DE"

// ---- plugin.properties ---------------------------------------------------------------------

/** Reads plugin.properties and stops with a list of everything that is wrong in it. */
fun readPluginInfo(): Map<String, String> {
    if (!infoFile.isFile) throw GradleException("plugin.properties is missing")
    val props = Properties()
    infoFile.reader(Charsets.UTF_8).use { props.load(it) }
    val info = listOf("name", "id", "version", "author", "description", "entry")
        .associateWith { (props.getProperty(it) ?: "").removePrefix("\uFEFF").trim() }
    val problems = mutableListOf<String>()

    fun hidden(text: String) = text.codePoints().anyMatch {
        val type = Character.getType(it)
        type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt() ||
            type == Character.LINE_SEPARATOR.toInt() || type == Character.PARAGRAPH_SEPARATOR.toInt()
    }
    fun words(key: String, max: Int) {
        val value = info.getValue(key)
        if (value.isEmpty()) problems += "$key is missing"
        else if (value.length > max) problems += "$key is longer than $max characters"
        else if (hidden(value)) problems += "$key has hidden characters or line breaks"
    }
    words("name", 60)
    words("author", 60)
    words("description", 300)

    val id = info.getValue("id")
    if (!Regex("^[a-z0-9]+(\\.[a-z0-9-]+)+$").matches(id) || id.length !in 3..64) {
        problems += "id \"$id\" isn't valid: use 3 to 64 lowercase letters, digits and dots, " +
            "with at least one dot, like com.yourname.clock (a dash is allowed after the first dot)"
    } else if (id.startsWith("gridwork.") && props.getProperty("official")?.trim() != "true") {
        problems += "id \"$id\" isn't allowed: \"gridwork.\" is reserved for official plugins"
    }

    val version = info.getValue("version")
    if (!Regex("^[0-9]{1,6}(\\.[0-9]{1,6}){0,3}$").matches(version) || version.length > 20) {
        problems += "version \"$version\" isn't valid: use 1 to 4 numbers with dots, like 1.0.0"
    }

    val entry = info.getValue("entry")
    val pkg = entry.substringBeforeLast('.', "")
    // Packages of the app and of Android itself (the app refuses these).
    val blocked = listOf(
        "com.deskdash", "androidx", "android", "kotlin", "kotlinx", "java", "javax", "dalvik",
        "com.google", "com.spotify", "org.json", "org.jetbrains", "com.gridwork.plugin.",
    )
    if (!Regex("^[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*$").matches(entry) || entry.length > 200) {
        problems += "entry \"$entry\" isn't a class name like com.yourname.clock.ClockPlugin"
    } else if (pkg.isEmpty()) {
        problems += "entry \"$entry\" needs a package, like com.yourname.clock.ClockPlugin"
    } else if (blocked.any { "$pkg.".startsWith(it) }) {
        problems += "entry \"$entry\" uses a reserved package. Use your own, like com.yourname.clock"
    }

    if (problems.isNotEmpty()) {
        throw GradleException("Please fix plugin.properties:\n" + problems.joinToString("\n") { "  - $it" })
    }
    return info
}

// ---- Keys ----------------------------------------------------------------------------------

class SigningKeys(val private: PrivateKey, val public: PublicKey)

fun pemBlock(type: String, der: ByteArray): String =
    "-----BEGIN $type-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der) +
        "\n-----END $type-----\n"

fun pemBytes(text: String, type: String): ByteArray? {
    val body = text.substringAfter("-----BEGIN $type-----", "").substringBefore("-----END $type-----", "")
    if (body.isBlank()) return null
    return try { Base64.getMimeDecoder().decode(body.trim()) } catch (e: IllegalArgumentException) { null }
}

/** The app accepts P-256 keys only. */
fun isP256(key: PublicKey): Boolean {
    if (key !is ECPublicKey) return false
    val p256 = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }
        .getParameterSpec(ECParameterSpec::class.java)
    return key.params.curve == p256.curve && key.params.order == p256.order && key.params.generator == p256.generator
}

fun readSigningKeys(): SigningKeys {
    val fromEnv = System.getenv(keyEnv)?.takeIf { it.isNotBlank() }
    val text = fromEnv ?: keyFile.takeIf { it.isFile }?.readText()
        ?: throw GradleException(
            "No signing key. Run \"./gradlew newSigningKey\" once on your computer. In GitHub Actions, " +
                "add the whole key file as the secret $keyEnv of the \"release\" environment (see README.md).",
        )
    val where = if (fromEnv != null) "the variable $keyEnv" else "the key file"
    // Errors say what is wrong, never what the key holds.
    val bad = GradleException(
        "The signing key in $where can't be read. It needs both blocks (PRIVATE KEY and PUBLIC KEY), " +
            "exactly as newSigningKey wrote them.",
    )
    val privateDer = pemBytes(text, "PRIVATE KEY") ?: throw bad
    val publicDer = pemBytes(text, "PUBLIC KEY") ?: throw bad
    val keys = try {
        val factory = KeyFactory.getInstance("EC")
        SigningKeys(
            factory.generatePrivate(PKCS8EncodedKeySpec(privateDer)),
            factory.generatePublic(X509EncodedKeySpec(publicDer)),
        )
    } catch (e: Exception) {
        throw bad
    }
    if (!isP256(keys.public)) throw GradleException("The signing key in $where isn't a P-256 key")
    return keys
}

/** What the tablet shows before someone approves your plugin. It is public. */
fun fingerprint(key: PublicKey): String =
    MessageDigest.getInstance("SHA-256").digest(key.encoded)
        .joinToString("") { "%02X".format(it) }.chunked(4).joinToString(" ")

tasks.register("newSigningKey") {
    group = "plugin"
    description = "Makes your signing key (once). Never replaces an existing one."
    doLast {
        if (keyFile.exists()) {
            throw GradleException(
                "A signing key already exists in signing-key/ and will not be replaced. A new key means " +
                    "people who installed your plugin can't get updates.",
            )
        }
        val generator = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val pair = generator.generateKeyPair()
        keyFile.parentFile.mkdirs()
        if (!keyFile.createNewFile()) throw GradleException("Couldn't create the key file")
        // Readable by you only (Mac and Linux; Windows keeps your user folder's own permissions).
        keyFile.setReadable(false, false)
        keyFile.setReadable(true, true)
        keyFile.setWritable(false, false)
        keyFile.setWritable(true, true)
        keyFile.writeText(pemBlock("PRIVATE KEY", pair.private.encoded) + pemBlock("PUBLIC KEY", pair.public.encoded))
        logger.lifecycle(
            """
            |Made your signing key: signing-key/plugin-signing-key.pem
            |Its fingerprint (public, shown on the tablet): ${fingerprint(pair.public)}
            |
            |BACK IT UP NOW, somewhere private and safe.
            |  - If you lose it, people who installed your plugin can't get updates.
            |  - If it leaks, someone else can sign updates as you.
            |Never commit it, email it or paste it into a chat.
            """.trimMargin(),
        )
    }
}

// ---- Compile to classes.dex ----------------------------------------------------------------

tasks.register("dexPlugin") {
    group = "plugin"
    description = "Compiles your plugin to classes.dex (needs no signing key)."
    dependsOn("bundleReleaseAar")
    mustRunAfter("newSigningKey")
    doLast {
        outDir.deleteRecursively() // a failed build must not leave an old zip behind
        val info = readPluginInfo()
        workDir.deleteRecursively()
        workDir.mkdirs()
        // Pictures, resources and native libraries are not part of a plugin.
        for (name in listOf("res", "assets", "jniLibs", "resources")) {
            if (File(mainDir, name).walkTopDown().any { it.isFile }) {
                throw GradleException("A plugin can only hold code. Remove the files in plugin/src/main/$name")
            }
        }
        val classes = File(workDir, "classes.jar")
        ZipFile(aarFile).use { aar ->
            aar.getInputStream(aar.getEntry("classes.jar")).use { input -> classes.outputStream().use { input.copyTo(it) } }
        }
        val entry = info.getValue("entry")
        ZipFile(classes).use { jar ->
            if (jar.getEntry(entry.replace('.', '/') + ".class") == null) {
                throw GradleException("entry in plugin.properties is \"$entry\", but your code has no such class")
            }
        }

        // d8 is Android's tool that turns Java classes into dex code.
        val sdk = sdkDirectory.get().asFile
        val d8 = File(sdk, "build-tools/$buildTools/lib/d8.jar")
        if (!d8.isFile) throw GradleException("Install Android SDK Build-Tools $buildTools (Android Studio > SDK Manager)")
        val command = mutableListOf(
            File(System.getProperty("java.home"), "bin/java").path,
            "-cp", d8.path, "com.android.tools.r8.D8",
            "--release", "--min-api", "29",
            "--classpath", apiJar.path,
            "--output", workDir.path,
        )
        bootClasspath.get().forEach { command += listOf("--lib", it.asFile.path) }
        command += classes.path
        val builder = ProcessBuilder(command).redirectErrorStream(true)
        builder.environment().remove(keyEnv) // d8 has no business with the key
        val process = builder.start()
        val output = process.inputStream.bufferedReader().readText()
        if (process.waitFor() != 0) throw GradleException("d8 failed:\n$output")
        if (!File(workDir, "classes.dex").isFile) throw GradleException("d8 made no classes.dex")
        if (File(workDir, "classes2.dex").exists()) throw GradleException("The plugin is too big for one dex file")
    }
}

// ---- plugin.zip and its signature ----------------------------------------------------------

tasks.register("packagePlugin") {
    group = "plugin"
    description = "Builds and signs build/plugin/plugin.zip."
    dependsOn("dexPlugin")
    doLast {
        val info = readPluginInfo()
        val keys = readSigningKeys()

        val manifest = linkedMapOf(
            "format" to 1,
            "id" to info.getValue("id"),
            "name" to info.getValue("name"),
            "version" to info.getValue("version"),
            "author" to info.getValue("author"),
            "description" to info.getValue("description"),
            "entry" to info.getValue("entry"),
            "publicKey" to Base64.getEncoder().encodeToString(keys.public.encoded),
            "minAppApi" to minAppApi,
            "dependsOn" to emptyList<String>(),
            "sections" to emptyList<String>(),
        )
        val manifestBytes = JsonOutput.prettyPrint(JsonOutput.toJson(manifest)).toByteArray(Charsets.UTF_8)
        val code = File(workDir, "classes.dex").readBytes()
        if (manifestBytes.size > maxManifestBytes) throw GradleException("The manifest is too big")
        if (manifestBytes.size + code.size > maxUnpackedBytes) throw GradleException("The plugin is over 10 MB unpacked")

        // Exactly these two files, no folders.
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, data) in listOf("deskdash-plugin.json" to manifestBytes, "classes.dex" to code)) {
                zip.putNextEntry(ZipEntry(name).apply { time = 315_532_800_000L })
                zip.write(data)
                zip.closeEntry()
            }
        }
        val zipBytes = bytes.toByteArray()
        if (zipBytes.size > maxZipBytes) throw GradleException("plugin.zip is over 5 MB")

        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(keys.private)
            update(zipBytes)
            sign()
        }
        // Check it the way the tablet will, with the public key that is in the manifest.
        val good = Signature.getInstance("SHA256withECDSA").run {
            initVerify(keys.public)
            update(zipBytes)
            verify(signature)
        }
        if (!good) throw GradleException("The signature doesn't verify: the two keys in your key file don't belong together")

        val official = fingerprint(keys.public) == officialFingerprint
        if (info.getValue("id").startsWith("gridwork.") && !official) {
            logger.warn("Not signed with GridWork's own key: tablets will refuse this \"gridwork.\" plugin.")
        }

        outDir.mkdirs()
        File(outDir, "plugin.zip").writeBytes(zipBytes)
        File(outDir, "plugin.zip.sig").writeBytes(signature)
        logger.lifecycle(
            "Made build/plugin/plugin.zip and plugin.zip.sig: ${info.getValue("id")} ${info.getValue("version")}, " +
                "key fingerprint ${fingerprint(keys.public)}",
        )
    }
}

// ---- Release tag ---------------------------------------------------------------------------

tasks.register("checkReleaseTag") {
    group = "plugin"
    description = "Checks that the tag in RELEASE_TAG is \"v\" + your version."
    doLast {
        val info = readPluginInfo()
        val tag = System.getenv("RELEASE_TAG") ?: ""
        val wanted = "v" + info.getValue("version")
        if (tag != wanted) {
            throw GradleException("The tag is \"$tag\" but plugin.properties says version ${info.getValue("version")}: tag it $wanted")
        }
        // Ids are permanent, so the example one must never be released.
        if (info.getValue("id") == "com.example.myplugin" || info.getValue("author") == "Your name") {
            throw GradleException("Set your own id and author in plugin.properties before your first release")
        }
    }
}
