import org.gradle.api.file.DuplicatesStrategy
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Properties
import java.util.jar.JarFile

plugins {
    java
    id("com.gradleup.shadow") version "9.6.1"
    `maven-publish`
}

configurations.all {
    resolutionStrategy {
        force(
            "net.bytebuddy:byte-buddy:1.18.8",
            "net.bytebuddy:byte-buddy-agent:1.18.8",
            "com.google.guava:guava:33.5.0-jre",
            "com.google.code.gson:gson:2.13.2",
            "it.unimi.dsi:fastutil:8.5.18",
        )
    }
}

/** Asks [url] for [groups] and their subgroups only, and asks no other repository for them. */
fun RepositoryHandler.mavenFor(url: String, vararg groups: String) {
    exclusiveContent {
        forRepository { maven(url) }
        filter { groups.forEach { includeGroupAndSubgroups(it) } }
    }
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    // Each hook API comes from one host. Scoped, a host that is down fails only its own artifacts,
    // and Gradle does not ask every host for the metadata of a snapshot.
    mavenFor("https://repo.extendedclip.com/content/repositories/placeholderapi/", "me.clip")
    mavenFor("https://jitpack.io", "com.github.LeonMangler", "com.github.mbax")
    mavenFor("https://repo.glaremasters.me/repository/towny/", "com.palmergames")
    mavenFor("https://repo.william278.net/releases", "net.william278")
    mavenFor("https://maven.enginehub.org/repo/", "com.sk89q", "org.enginehub")
    mavenFor("https://repo.opencollab.dev/main/", "org.geysermc", "org.cloudburstmc")
}

dependencies {
    implementation(project(":prompt-core"))
    implementation(project(":prompt-ui-api"))
    implementation(project(":prompt-network"))
    compileOnly("io.papermc.paper:paper-api:26.1.2.build.74-stable")
    compileOnly("net.kyori:adventure-text-minimessage:4.26.1")
    compileOnly("net.kyori:adventure-text-serializer-legacy:4.26.1")
    implementation("org.bstats:bstats-bukkit:3.0.2")
    // Not in the plugin jar. CommandPrompterLoader names the version the server fetches, and
    // CommandPrompterLoaderTest fails when it is not the one the tests run on.
    compileOnly("org.openjdk.nashorn:nashorn-core:15.4")
    testImplementation("org.openjdk.nashorn:nashorn-core:15.4")

    // Hook dependencies (all compileOnly — user must have them on the server)
    compileOnly("com.github.LeonMangler:PremiumVanishAPI:2.9.0-4")
    compileOnly("com.github.LeonMangler:SuperVanish:6.2.18-3")
    compileOnly("com.github.mbax:VanishNoPacket:3.22")
    compileOnly("me.clip:placeholderapi:2.11.6")
    compileOnly("net.luckperms:api:5.4")
    compileOnly("com.palmergames.bukkit.towny:towny:0.100.3.0")
    compileOnly("net.william278.husktowns:husktowns-common:3.0.5")
    compileOnly("com.sk89q.worldguard:worldguard-bukkit:7.1.0-SNAPSHOT")
    compileOnly("de.hexaoxi:carbonchat-api:3.0.0-beta.26")
    compileOnly("org.geysermc.geyser:api:2.8.3-SNAPSHOT")
    compileOnly("org.geysermc.floodgate:api:2.2.4-SNAPSHOT")
    testImplementation("net.luckperms:api:5.4")
    testRuntimeOnly("com.github.LeonMangler:SuperVanish:6.2.18-3") { isTransitive = false }
    testImplementation("de.hexaoxi:carbonchat-api:3.0.0-beta.26")
    testImplementation("com.palmergames.bukkit.towny:towny:0.100.3.0")
    testImplementation("net.william278.husktowns:husktowns-common:3.0.5")
    testImplementation("com.sk89q.worldguard:worldguard-bukkit:7.1.0-SNAPSHOT") {
        exclude("org.bstats") // A newer one, which would replace the one in the plugin jar.
    }
    testImplementation("org.geysermc.geyser:api:2.8.3-SNAPSHOT")
    testImplementation("org.geysermc.floodgate:api:2.2.4-SNAPSHOT")

    testImplementation("io.papermc.paper:paper-api:26.1.2.build.74-stable")
    testImplementation("org.mockbukkit.mockbukkit:mockbukkit-v26.1.2:4.115.0")
    testImplementation("org.mockito:mockito-core:5.14.0")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    // The provider that ships in the plugin jar, without the server classes its screens need.
    testRuntimeOnly(project(":prompt-ui-26.1"))
    // The real proxy logic, so tests can link the plugin to it without a proxy.
    testImplementation(project(":prompt-proxy"))
}

tasks.withType<JavaCompile> {
    options.compilerArgs.add("-Xlint:deprecation")
}

tasks.processResources {
    inputs.property("projectVersion", project.version.toString())
    filesMatching("paper-plugin.yml") {
        expand(project.properties)
    }
}

tasks.named<Test>("test") {
    maxHeapSize = "1g"
    jvmArgs("-Dnet.bytebuddy.experimental=true")
    // Tests run the examples of these pages, so a change to a page has to run the tests again.
    inputs.files("../docs/custom-screens.md", "../docs/network.md")
        .withPropertyName("documentedExamples")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

tasks.shadowJar {
    archiveBaseName.set("CommandPrompter")
    archiveClassifier.set("")
    archiveVersion.set(project.version.toString())
    duplicatesStrategy = DuplicatesStrategy.INCLUDE

    dependsOn(":prompt-ui-26.1:jar")
    val screenProviderService = "META-INF/services/dev.cyr1en.promptui.ScreenProvider"
    // Include version-specific bytecode without adding NMS implementations to the compile classpath.
    val nms26_1 = project(":prompt-ui-26.1").tasks.named("jar", Jar::class)
    from(nms26_1.map { zipTree(it.archiveFile) }) {
        exclude(screenProviderService)
    }

    // The same file goes on the proxy: Velocity reads velocity-plugin.json, BungeeCord bungee.yml.
    from(project(":prompt-proxy").tasks.named("jar", Jar::class).map { zipTree(it.archiveFile) })

    // Paper supplies Adventure. Keep those API/serializer classes out of the plugin jar and
    // isolate bStats from other plugins that may ship a different bStats version.
    relocate("org.bstats", "dev.cyr1en.promptpaper.libs.bstats")
    mergeServiceFiles()
}

// The shadow jar is the only distributable prompt-paper artifact. Keeping the ordinary Java jar
// disabled prevents it from being mistaken for a release plugin by local tooling or CI uploads.
tasks.named<Jar>("jar") {
    enabled = false
}

// A mistake in the packaged jar builds without an error, and neither a development build nor a release
// runs a smoke test before it is published.
val checkPluginJar by tasks.registering {
    group = "verification"
    description = "Check that the plugin jar has everything once and the right descriptors."
    val archive = tasks.shadowJar.flatMap { it.archiveFile }
    val version = project.version.toString()
    inputs.file(archive)
    inputs.property("version", version)
    doLast {
        val problems = mutableListOf<String>()
        JarFile(archive.get().asFile).use { jar ->
            val files = jar.entries().asSequence().filter { !it.isDirectory }.toList()
            val names = files.map { it.name }.toSet()
            files.groupBy { it.name }.filterValues { it.size > 1 }.keys.forEach { problems += "$it is there twice" }

            for (descriptor in listOf("paper-plugin.yml", "velocity-plugin.json", "bungee.yml")) {
                val entry = jar.getEntry(descriptor)
                if (entry == null) {
                    problems += "$descriptor is missing"
                    continue
                }
                val text = jar.getInputStream(entry).reader().readText()
                fun value(key: String) =
                    Regex("""(?m)^\s*"?$key"?\s*:\s*['"]?([^'",\s]+)""").find(text)?.groupValues?.get(1)
                if (value("version") != version) problems += "$descriptor has the version ${value("version")}"
                if (value("main") == null) problems += "$descriptor names no main class"
                listOf("main", "bootstrapper", "loader").mapNotNull { value(it) }
                    .filter { "${it.replace('.', '/')}.class" !in names }
                    .forEach { problems += "$descriptor names $it, which is missing" }
            }
            // Without its provider an anvil prompt opens in chat, and only a debug line says so.
            val service = "META-INF/services/dev.cyr1en.promptui.ScreenProvider"
            val providers = jar.getEntry(service)?.let { jar.getInputStream(it).reader().readLines() }.orEmpty()
                .map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }
            if (providers.isEmpty()) problems += "$service is missing or names no class"
            providers.filter { "${it.replace('.', '/')}.class" !in names }
                .forEach { problems += "$service names $it, which is missing" }
            // The proxy part copies its settings file from here on the first start.
            val proxyConfig = "dev/cyr1en/promptproxy/config.yml"
            if (proxyConfig !in names) problems += "$proxyConfig is missing"

            // Spigot would load a plugin.yml, and Java a class from META-INF/versions or a signature.
            names.filter { it == "plugin.yml" || it.startsWith("META-INF/versions/") || it.endsWith(".SF") }
                .forEach { problems += "$it does not belong in the jar" }
            // A library under its own name can clash with the server's copy or another plugin's.
            names.filter { it.endsWith(".class") && !it.startsWith("dev/cyr1en/") }
                .forEach { problems += "$it is not relocated" }
            // Bytes 6 and 7 of a class file are its version. BungeeCord still runs on Java 17, which is 61.
            files.filter { it.name.matches(Regex("dev/cyr1en/prompt(proxy|network)/.*\\.class")) }
                .filter { entry -> jar.getInputStream(entry).use { it.readNBytes(8) }[7] > 61 }
                .forEach { problems += "${it.name} needs a newer Java than 17" }
        }
        check(problems.isEmpty()) { "${archive.get().asFile.name}:\n  ${problems.joinToString("\n  ")}" }
    }
}

tasks.check {
    dependsOn(checkPluginJar)
}

// A plugin that tells scripts/network_smoke.py what happens inside a server. It is not a part of
// CommandPrompter and uses only what every other plugin can: the Paper API and prompt-ui-api.
val probe: SourceSet by sourceSets.creating
dependencies {
    "probeCompileOnly"("io.papermc.paper:paper-api:26.1.2.build.74-stable")
    "probeCompileOnly"(project(":prompt-ui-api"))
}
val probeJar by tasks.registering(Jar::class) {
    description = "Build the plugin that networkSmoke puts next to CommandPrompter."
    from(probe.output)
    archiveFileName.set("SmokeProbe.jar")
    // Not in build/libs, where everything is for a release.
    destinationDirectory.set(layout.buildDirectory.dir("network-smoke"))
}

// So that a change of the API that breaks it is noticed without a server.
tasks.check {
    dependsOn("probeClasses")
}

tasks.build {
    dependsOn(tasks.shadowJar)
}

// =============================================================================
// Test server management
// =============================================================================
//
// Tasks:
//   - paperSmoke    : verify the packaged plugin on pinned, disposable servers (docs/paper-smoke.md).
//   - prepareServer : ensure <rootDir>/testserver/<version>/ exists with a
//                     current Paper jar and accepted EULA.
//   - stopServer    : stop only the process recorded in the selected server root.
//
// Properties (all optional):
//   -PpaperVersion=<v>   Paper version (e.g. 26.1.2, 26.2-rc-2). Default: latest stable.
//   -PpaperBuild=<n>     Pin a specific build number. Default: latest matching -PpaperChannel.
//   -PpaperChannel=<c>   stable | beta | alpha | default. Default: stable.
//   -PtestServer=<path>  Override server root. Default: <rootDir>/testserver/<paperVersion>/.
//
// API: PaperMC v3 at https://fill.papermc.io/v3/projects/paper
//   (v2 /download endpoint is being sunset 2026-07-01 — already returns 404)

val paperApiBase = "https://fill.papermc.io/v3/projects/paper"
val paperUserAgent = "CommandPrompter-test-server/3.1 (https://github.com/CyR1en/CommandPrompter)"
val paperJarPattern = Regex("""paper-(.+)-(\d+)\.jar""")
val serverPidFileName = ".commandprompter-server.properties"

data class PaperBuild(
    val id: Int,
    val channel: String,
    val downloadUrl: String,
    val jarName: String,
    val sha256: String?,
)

data class ExistingPaperJar(
    val file: File,
    val version: String,
    val build: Int,
)

data class ServerProcessRecord(
    val pid: Long,
    val serverRoot: String,
    val jar: String,
    val startMillis: Long,
)

fun httpGet(url: String): String {

    val conn =
        (URI.create(url).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", paperUserAgent)
        }
    return conn.inputStream.bufferedReader().use { it.readText() }
}

fun listAllPaperVersions(): List<String> {
    val body = httpGet(paperApiBase)
    // v3 response: {"versions":{"26.2":["26.2-rc-2"],"26.1":["26.1.2","26.1.1"],...}}
    // The keys are version *groups* (e.g. "26.2"); the values are arrays of
    // actual version strings, newest first within each group. The list is
    // also newest-first across groups, so the first element is the latest.
    val versionsObj =
        Regex(""""versions"\s*:\s*(\{(?:[^{}]|\{[^{}]*\})*\})""")
            .find(body)
            ?.groupValues
            ?.get(1)
            ?: error("Could not parse versions object from Paper API response")
    // Split top-level to isolate each group object, then read its values.
    val groupPattern = Regex(""""([0-9][^"]*)"\s*:\s*\[([^\]]*)\]""")
    return groupPattern
        .findAll(versionsObj)
        .flatMap { g ->
            Regex(""""([^"]+)"""").findAll(g.groupValues[2]).map { it.groupValues[1] }
        }.toList()
}

/**
 * Split a JSON array (or object) into its top-level element strings. The
 * PaperMC v3 builds response is an array whose elements are deeply nested
 * objects (`commits`, `downloads.server:default`); a flat regex can't match
 * across those braces, so we walk the characters and split on depth-0 `{}`.
 * `[` and `]` are deliberately ignored — they bracket the outer wrapper or
 * inner arrays, neither of which we want to split on.
 */
fun splitTopLevel(json: String): List<String> {
    val out = mutableListOf<String>()
    var depth = 0
    var start = -1
    var inString = false
    var escape = false
    for ((i, c) in json.withIndex()) {
        when {
            escape -> {
                escape = false
            }

            c == '\\' && inString -> {
                escape = true
            }

            c == '"' -> {
                inString = !inString
            }

            !inString -> {
                when (c) {
                    '{' -> {
                        if (depth == 0) start = i
                        depth++
                    }

                    '}' -> {
                        depth--
                        if (depth == 0 && start >= 0) {
                            out.add(json.substring(start, i + 1))
                            start = -1
                        }
                    }
                }
            }
        }
    }
    return out
}

fun resolveLatestVersion(channel: String): String {
    // Walk versions from latest to earliest. For each, take the first build
    // whose channel matches the requested filter (stable / beta / alpha / default).
    val channelOrder = channelOrderFor(channel)
    for (version in listAllPaperVersions()) {
        val build = resolveBuild(version, channelOrder) ?: continue
        println("Resolved latest: $version build ${build.id} (${build.channel})")
        return version
    }
    error("No Paper builds found matching channel=$channel")
}

fun channelOrderFor(channel: String): List<String> =
    when (channel.lowercase()) {
        "stable" -> listOf("STABLE")
        "beta" -> listOf("BETA", "STABLE")
        "alpha" -> listOf("ALPHA", "BETA", "STABLE")
        else -> listOf("STABLE", "BETA", "ALPHA") // "default" — anything available
    }

fun resolveBuild(
    version: String,
    channelOrder: List<String>,
    pinned: Int? = null,
): PaperBuild? {
    val body = httpGet("$paperApiBase/versions/$version/builds")
    val idRe = Regex(""""id"\s*:\s*(\d+)""")
    val chRe = Regex(""""channel"\s*:\s*"([^"]+)"""")
    val urlRe = Regex(""""url"\s*:\s*"(https?://[^"]+)"""")
    val nameRe = Regex(""""name"\s*:\s*"(paper-[^"]+\.jar)""")

    val builds =
        splitTopLevel(body).mapNotNull { obj ->
            val id =
                idRe
                    .find(obj)
                    ?.groupValues
                    ?.get(1)
                    ?.toIntOrNull() ?: return@mapNotNull null
            val ch = chRe.find(obj)?.groupValues?.get(1) ?: return@mapNotNull null
            val url = urlRe.find(obj)?.groupValues?.get(1) ?: return@mapNotNull null
            val name = nameRe.find(obj)?.groupValues?.get(1) ?: return@mapNotNull null
            val sha256 =
                Regex(""""sha256"\s*:\s*"([0-9a-fA-F]{64})"""")
                    .find(obj)
                    ?.groupValues
                    ?.get(1)
                    ?.lowercase()
            PaperBuild(id, ch, url, name, sha256)
        }

    if (pinned != null) {
        return builds.firstOrNull { it.id == pinned }
            ?: error("Build $pinned not found for Paper $version")
    }
    for (ch in channelOrder) {
        builds.firstOrNull { it.channel == ch }?.let { return it }
    }
    return null
}

fun findExistingPaperJar(dir: File): ExistingPaperJar? {
    if (!dir.exists()) return null
    val candidates = dir.listFiles { f -> f.isFile && paperJarPattern.matches(f.name) } ?: return null
    val latest =
        candidates.maxWithOrNull(compareBy<File> { it.lastModified() }.thenBy { it.name })
            ?: return null
    val match = paperJarPattern.matchEntire(latest.name) ?: return null
    return ExistingPaperJar(latest, match.groupValues[1], match.groupValues[2].toInt())
}

fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    Files.newInputStream(file.toPath()).use { input ->
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

fun isReadableJar(file: File): Boolean =
    try {
        JarFile(file).use { true }
    } catch (e: Exception) {
        false
    }

fun downloadFile(
    url: String,
    target: File,
    expectedSha256: String?,
) {
    println("Downloading $url")
    println("         → $target")
    target.parentFile.mkdirs()
    val temporary = Files.createTempFile(target.parentFile.toPath(), ".${target.name}.", ".part")

    val conn =
        (URI.create(url).toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 120_000
            setRequestProperty("User-Agent", paperUserAgent)
        }
    try {
        if (conn.responseCode !in 200..299) {
            error("Paper download failed with HTTP ${conn.responseCode}: $url")
        }
        conn.inputStream.use { input ->
            Files.newOutputStream(temporary).use { output ->
                input.copyTo(output)
            }
        }
        if (Files.size(temporary) <= 0L) error("Paper download produced an empty file: $url")
        if (!isReadableJar(temporary.toFile())) error("Paper download is not a readable jar: $url")
        if (expectedSha256 != null) {
            val actual = sha256(temporary.toFile())
            if (!actual.equals(expectedSha256, ignoreCase = true)) {
                error("Paper checksum mismatch for $url: expected $expectedSha256, got $actual")
            }
        } else {
            println("Paper API did not provide a SHA-256 checksum; accepting non-empty download.")
        }
        // Keep the temporary file beside the target and require an atomic replacement. A failed
        // download therefore cannot leave a partial jar at the final path.
        Files.move(
            temporary,
            target.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    } finally {
        conn.disconnect()
        Files.deleteIfExists(temporary)
    }
}

// One build for each version V26_1ScreenProvider lists. The first is also the prompt-ui-26.1 dev
// bundle. Pin the server:default hashes from Paper's v3 build metadata so cached runs need no API
// lookup and a newer build cannot silently replace a pin.
data class SmokeBuild(val version: String, val build: Int, val checksum: String)

val smokeBuilds =
    listOf(
        SmokeBuild("26.1.2", 74, "1d70b1dab9cf4a6de615209a536f3a45a2186240253c428213ce2188ab95e5f7"),
        SmokeBuild("26.2", 92, "059d00bbce0fa1707739618b3276f5c80b9655dc0f964306fa799a9c7cb01cc2"),
        SmokeBuild("26.3", 134, "16c5494aed1015de4e7c6e5aefece74e0b398f733bd3fcd8975c820598c19bca"),
        SmokeBuild("26.4.1", 81, "4fb4350f1b0f19aab3b0f0467b7f0c2607b2d14f4b2920b8605eef35b2c28e20"),
    )

tasks.register<Exec>("paperSmoke") {
    group = "verification"
    description = "Run the packaged plugin on loopback Paper servers. Requires PAPER_SMOKE_EULA=true."
    val pluginOverride = providers.gradleProperty("paperSmokePlugin").orNull?.let { rootProject.file(it) }
    val packagedPlugin = tasks.shadowJar.flatMap { it.archiveFile }
    if (pluginOverride == null) dependsOn(tasks.shadowJar)

    val launcher = javaToolchains.launcherFor(java.toolchain)
    val harness = rootProject.file("scripts/paper_smoke.py")
    val logs = layout.buildDirectory.dir("reports/paper-smoke")
    val cache = gradle.gradleUserHomeDir.resolve("caches/commandprompter/paper-smoke")
    val offline = gradle.startParameter.isOffline
    val version = providers.gradleProperty("paperVersion").orNull
    val optIn = providers.environmentVariable("PAPER_SMOKE_EULA")
    val anvilModule = project(":prompt-ui-26.1")
    val anvilSources = anvilModule.fileTree("src/main/java")
    val anvilClasses = anvilModule.tasks.named<JavaCompile>("compileJava").flatMap { it.destinationDirectory }
    val anvilLibraries = anvilModule.configurations.named("compileClasspath").map { classpath ->
        // The other modules are class directories here, and the server has no JetBrains annotations.
        classpath.filter { it.isDirectory || it.name.startsWith("annotations-") }
    }
    val compiler = javaToolchains.compilerFor(java.toolchain)
    dependsOn(anvilModule.tasks.named("compileJava"))
    doFirst {
        check(optIn.orNull == "true") { "Live Paper runs require PAPER_SMOKE_EULA=true. See docs/paper-smoke.md." }
        val selected = smokeBuilds.filter { version == null || it.version == version }
        require(selected.isNotEmpty()) { "No pinned smoke build for $version. Choose ${smokeBuilds.map { it.version }}." }
        val servers = selected.map { pin ->
            val file = cache.resolve("paper-${pin.version}-${pin.build}.jar")
            if (!isReadableJar(file) || sha256(file) != pin.checksum) {
                check(!offline) { "Missing or invalid Paper jar $file. Retry without --offline." }
                downloadFile("https://fill-data.papermc.io/v1/objects/${pin.checksum}/${file.name}", file, pin.checksum)
            }
            file
        }
        commandLine(
            "python3", harness,
            "--java", launcher.get().executablePath.asFile,
            "--plugin", pluginOverride ?: packagedPlugin.get().asFile,
            "--logs", logs.get().asFile,
        )
        args(servers)
    }
    // An anvil prompt whose server code does not fit only logs a debug line and opens in chat, so a
    // boot does not show it. The code fits if a compile against that server gives the same classes.
    doLast {
        for (pin in smokeBuilds.filter { version == null || it.version == version }) {
            val server = fileTree(cache.resolve("paper-${pin.version}-${pin.build}")) {
                include("versions/**/*.jar", "libraries/**/*.jar")
            }
            val output = temporaryDir.resolve(pin.version).apply { deleteRecursively(); mkdirs() }
            val classpath = (anvilLibraries.get() + server).joinToString(File.pathSeparator)
            val command = listOf(compiler.get().executablePath.asFile.path, "-proc:none", "-g", "-nowarn") +
                listOf("-d", output.path, "-cp", classpath) + anvilSources.map { it.path }
            val javac = ProcessBuilder(command).redirectErrorStream(true).start()
            val messages = javac.inputStream.bufferedReader().readText()
            check(javac.waitFor() == 0) {
                "prompt-ui-26.1 does not compile against Paper ${pin.version}. It needs a module of its own.\n$messages"
            }
            for (built in anvilClasses.get().asFileTree) {
                val same = output.resolve(built.relativeTo(anvilClasses.get().asFile))
                check(same.isFile && same.readBytes().contentEquals(built.readBytes())) {
                    "${built.name} would differ if built against Paper ${pin.version}. It needs a module of its own."
                }
            }
            println("Anvil code fits Paper ${pin.version}")
        }
    }
}

tasks.register<Exec>("networkSmoke") {
    group = "verification"
    description = "Run the packaged plugin on loopback networks of a proxy and two servers. " +
        "Requires PAPER_SMOKE_EULA=true."
    val pluginOverride = providers.gradleProperty("networkSmokePlugin").orNull?.let { rootProject.file(it) }
    val packagedPlugin = tasks.shadowJar.flatMap { it.archiveFile }
    if (pluginOverride == null) dependsOn(tasks.shadowJar)
    val probeJar = tasks.named<Jar>("probeJar").flatMap { it.archiveFile }
    dependsOn("probeJar")

    val launcher = javaToolchains.launcherFor(java.toolchain)
    val harness = rootProject.file("scripts/network_smoke.py")
    val logs = layout.buildDirectory.dir("reports/network-smoke")
    val cache = gradle.gradleUserHomeDir.resolve("caches/commandprompter")
    val offline = gradle.startParameter.isOffline
    val only = providers.gradleProperty("networkSmokeOnly").orNull
    val optIn = providers.environmentVariable("PAPER_SMOKE_EULA")
    doFirst {
        check(optIn.orNull == "true") { "Live Paper runs require PAPER_SMOKE_EULA=true. See docs/network-smoke.md." }
        commandLine(
            "python3", harness,
            "--java", launcher.get().executablePath.asFile,
            "--plugin", pluginOverride ?: packagedPlugin.get().asFile,
            "--probe", probeJar.get().asFile,
            "--logs", logs.get().asFile,
            // The same folders as paperSmoke and proxySmoke.
            "--servers", cache.resolve("paper-smoke"),
            "--proxies", cache.resolve("proxy-smoke"),
        )
        if (offline) args("--offline")
        args(only?.split(" ")?.filter(String::isNotBlank).orEmpty())
    }
}

fun resolveVersionProperty(): String =
    (project.findProperty("paperVersion") as? String) ?: resolveLatestVersion(
        (project.findProperty("paperChannel") as? String) ?: "stable",
    )

fun resolveServerRoot(version: String): File {
    val override = project.findProperty("testServer") as? String
    return if (override != null) file(override) else file("$rootDir/testserver/$version")
}

fun resolveStopServerRoot(): File {
    val override = project.findProperty("testServer") as? String
    if (override != null) return file(override)

    val configuredVersion = project.findProperty("paperVersion") as? String
    if (configuredVersion != null) return file("$rootDir/testserver/$configuredVersion")

    val base = file("$rootDir/testserver")
    val tracked =
        base
            .listFiles { f ->
                f.isDirectory && File(f, serverPidFileName).isFile
            }?.toList() ?: emptyList()
    if (tracked.size == 1) return tracked.single()
    if (tracked.size > 1) {
        error("Multiple tracked test servers exist; select one with -PtestServer=<directory>.")
    }

    // A server created before PID tracking cannot be stopped safely. Select a sole existing
    // directory only to report that no tracked process is available; never scan or kill by name.
    val existing =
        base
            .listFiles { f ->
                f.isDirectory && (f.listFiles { jar -> jar.isFile && paperJarPattern.matches(jar.name) }?.isNotEmpty() == true)
            }?.toList() ?: emptyList()
    if (existing.size == 1) return existing.single()
    if (existing.size > 1) {
        error("Multiple test server directories exist; select one with -PtestServer=<directory>.")
    }
    return base
}

fun canonicalPath(file: File): String = file.canonicalFile.path

fun readServerProcessRecord(serverRoot: File): ServerProcessRecord? {
    val pidFile = File(serverRoot, serverPidFileName)
    if (!pidFile.isFile) return null
    return try {
        val properties = Properties()
        Files.newInputStream(pidFile.toPath()).use { properties.load(it) }
        ServerProcessRecord(
            properties.getProperty("pid").toLong(),
            properties.getProperty("serverRoot"),
            properties.getProperty("jar"),
            properties.getProperty("startMillis").toLong(),
        )
    } catch (e: Exception) {
        println("Ignoring malformed server PID file $pidFile: ${e.message}")
        null
    }
}

fun writeServerProcessRecord(
    serverRoot: File,
    process: Process,
    jar: File,
) {
    val handle = process.toHandle()
    val properties = Properties()
    properties["pid"] = handle.pid().toString()
    properties["serverRoot"] = canonicalPath(serverRoot)
    properties["jar"] = canonicalPath(jar)
    properties["startMillis"] =
        handle
            .info()
            .startInstant()
            .map { it.toEpochMilli() }
            .orElse(0L)
            .toString()

    val temporary = Files.createTempFile(serverRoot.toPath(), ".commandprompter-server.", ".tmp")
    try {
        Files.newOutputStream(temporary).use { properties.store(it, "CommandPrompter test server process") }
        Files.move(
            temporary,
            File(serverRoot, serverPidFileName).toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    } finally {
        Files.deleteIfExists(temporary)
    }
}

fun processMatches(
    handle: ProcessHandle,
    record: ServerProcessRecord,
    serverRoot: File,
): Boolean {
    if (!handle.isAlive) return false
    if (record.serverRoot != canonicalPath(serverRoot)) return false

    val expectedJar = File(record.jar).canonicalFile
    if (canonicalPath(expectedJar.parentFile) != canonicalPath(serverRoot)) return false

    val info = handle.info()
    val arguments = info.arguments().orElse(emptyArray<String>()).toList()
    val jarArgument =
        arguments
            .indexOf("-jar")
            .takeIf { it >= 0 }
            ?.let { arguments.getOrNull(it + 1) }
    val commandLine = info.commandLine().orElse("")
    val commandAvailable = arguments.isNotEmpty() || commandLine.isNotEmpty()
    if (commandAvailable) {
        val jarMatches = jarArgument == expectedJar.path || commandLine.contains(expectedJar.path)
        if (!jarMatches) return false
    }

    val actualStart = info.startInstant().map { it.toEpochMilli() }.orElse(0L)
    // Windows may omit process arguments. Require a verifiable start time in that case;
    // a stale PID file alone is never enough authority to stop a process.
    if (!commandAvailable && (record.startMillis <= 0L || actualStart <= 0L)) return false
    if (record.startMillis > 0L) {
        if (actualStart > 0L && Math.abs(actualStart - record.startMillis) > 2000L) return false
    }
    return true
}

fun waitForExit(
    handle: ProcessHandle,
    timeoutMillis: Long,
): Boolean {
    val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
    while (handle.isAlive && System.nanoTime() < deadline) {
        try {
            Thread.sleep(100L)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return false
        }
    }
    return !handle.isAlive
}

fun deleteServerProcessRecord(
    serverRoot: File,
    expected: ServerProcessRecord,
) {
    if (readServerProcessRecord(serverRoot) == expected) {
        Files.deleteIfExists(File(serverRoot, serverPidFileName).toPath())
    }
}

fun stopServerIn(serverRoot: File) {
    if (!serverRoot.exists()) {
        println("Server root $serverRoot does not exist; nothing to stop.")
        return
    }
    val record = readServerProcessRecord(serverRoot)
    if (record == null) {
        println("No tracked server process in $serverRoot; refusing to search for other processes.")
        return
    }

    val handle = ProcessHandle.of(record.pid).orElse(null)
    if (handle == null || !handle.isAlive) {
        deleteServerProcessRecord(serverRoot, record)
        println("Tracked server process ${record.pid} is no longer running.")
        return
    }
    if (!processMatches(handle, record, serverRoot)) {
        println("Refusing to stop PID ${record.pid}: it no longer matches $serverRoot/${File(record.jar).name}.")
        return
    }

    println("Requesting graceful stop for Paper PID ${record.pid} in $serverRoot …")
    handle.destroy()
    if (!waitForExit(handle, 15_000L)) {
        // Revalidate immediately before the forceful operation. Only the PID recorded for this
        // exact root/jar may receive the forceful request; unrelated servers are never searched.
        if (processMatches(handle, record, serverRoot)) {
            println("Paper PID ${record.pid} did not stop gracefully; forcing that PID only.")
            handle.destroyForcibly()
            waitForExit(handle, 5_000L)
        } else {
            println("PID ${record.pid} changed before forceful stop; refusing to terminate it.")
        }
    }
    if (!handle.isAlive) {
        deleteServerProcessRecord(serverRoot, record)
        println("Paper PID ${record.pid} stopped.")
    } else {
        println("Paper PID ${record.pid} is still running; PID file retained for a later stop.")
    }
}

tasks.register("prepareServer") {
    description = "Ensure a Paper test server directory exists with an up-to-date jar and accepted EULA."
    group = "commandprompter"

    doLast {
        val version = resolveVersionProperty()
        val pinnedBuild = (project.findProperty("paperBuild") as? String)?.toIntOrNull()
        val channel = (project.findProperty("paperChannel") as? String) ?: "stable"
        val channelOrder = channelOrderFor(channel)

        val build =
            resolveBuild(version, channelOrder, pinnedBuild)
                ?: error("No build found for Paper $version (channel=$channel)")
        println("Targeting Paper $version build ${build.id} (${build.channel})")

        val serverRoot = resolveServerRoot(version)
        serverRoot.mkdirs()
        println("Server root: $serverRoot")

        val existing = findExistingPaperJar(serverRoot)
        val existingIsValid =
            existing != null &&
                existing.version == version &&
                existing.build >= build.id &&
                existing.file.length() > 0L &&
                isReadableJar(existing.file) &&
                existing.file.name == build.jarName &&
                (build.sha256 == null || runCatching { sha256(existing.file) == build.sha256 }.getOrDefault(false))
        val needsDownload = !existingIsValid
        if (needsDownload) {
            existing?.let { current ->
                if (current.version != version) {
                    println("Existing jar is for a different version (${current.version}); replacing.")
                } else {
                    println("Existing jar is build ${current.build}; upgrading to ${build.id}.")
                }
            } ?: println("No existing paper jar; downloading fresh.")
            val target = File(serverRoot, build.jarName)
            downloadFile(build.downloadUrl, target, build.sha256)
            // Remove superseded jars only after the new jar has been downloaded, checked, and
            // atomically installed.
            serverRoot
                .listFiles { f ->
                    f.isFile && paperJarPattern.matches(f.name) && canonicalPath(f) != canonicalPath(target)
                }?.forEach { it.delete() }
        } else {
            println("Existing jar ${existing!!.file.name} build ${existing.build} is up to date.")
        }

        val eula = File(serverRoot, "eula.txt")
        if (!eula.exists() || !eula.readText().contains("eula=true")) {
            eula.writeText("eula=true\n")
            println("EULA accepted at $eula")
        } else {
            println("EULA already accepted.")
        }
    }
}

tasks.register("stopServer") {
    description = "Stop the running Paper test server. " +
        "Uses -PtestServer, -PpaperVersion, or the sole existing tracked server directory."
    group = "commandprompter"

    doLast {
        stopServerIn(resolveStopServerRoot())
        println("Server stopped.")
    }
}

publishing {
    publications {
        named<MavenPublication>("mavenJava") {
            afterEvaluate {
                artifact(tasks.shadowJar)
                artifactId = "CommandPrompterPaper"
            }
        }
    }
}

tasks.register("copyPlugin") {
    description = "Copy the built paper shadow jar to the testserver plugins directory."
    group = "commandprompter"

    dependsOn(tasks.shadowJar, "prepareServer")

    doLast {
        val version = resolveVersionProperty()
        val serverRoot = resolveServerRoot(version)
        val pluginsDir = File(serverRoot, "plugins").apply { mkdirs() }

        val shadowJarFile =
            tasks.shadowJar
                .get()
                .archiveFile
                .get()
                .asFile
        // The server could run an old jar that stays there. Up to 3.4.0 the file was named
        // CommandPrompterPaper-<version>.jar. Version 2 is another plugin, which can run next to this one.
        val pluginJar = Regex("""CommandPrompter(Paper)?-([3-9]|[1-9]\d+)\..*\.jar""")
        pluginsDir
            .listFiles { f -> f.isFile && pluginJar.matches(f.name) && f.name != shadowJarFile.name }
            ?.forEach { if (it.delete()) println("Deleted $it") else error("Could not delete $it") }
        val dest = File(pluginsDir, shadowJarFile.name)
        if (dest.exists()) dest.delete()
        shadowJarFile.copyTo(dest, overwrite = true)
        println("Deployed ${shadowJarFile.name} → $dest")
    }
}

tasks.register("startServer") {
    description = "Start the Paper test server in the foreground. " +
        "Properties: -PpaperVersion=<v> -PpaperBuild=<n> -PpaperChannel=<c> -PtestServer=<path>."
    group = "commandprompter"

    dependsOn("copyPlugin")

    doLast {
        val version = resolveVersionProperty()
        val serverRoot = resolveServerRoot(version)

        val jar =
            (serverRoot.listFiles { f -> paperJarPattern.matches(f.name) } ?: emptyArray())
                .maxByOrNull { it.lastModified() }
                ?: error("No paper-*.jar in $serverRoot — did prepareServer run?")
        val existingRecord = readServerProcessRecord(serverRoot)
        if (existingRecord != null) {
            val existingHandle = ProcessHandle.of(existingRecord.pid).orElse(null)
            if (existingHandle != null && existingHandle.isAlive) {
                if (processMatches(existingHandle, existingRecord, serverRoot)) {
                    error("Paper test server is already running with PID ${existingRecord.pid}.")
                }
                error("PID file ${File(serverRoot, serverPidFileName)} points to an unrelated process; refusing to overwrite it.")
            }
            deleteServerProcessRecord(serverRoot, existingRecord)
        }

        val javaLauncher =
            javaToolchains
                .launcherFor {
                    languageVersion = JavaLanguageVersion.of(25)
                }.get()
                .executablePath.asFile

        // inheritIO() must not be used here: under the Gradle daemon the inherited stdout is a
        // pipe nobody drains, so Paper's TerminalConsoleAppender blocks on write and stalls the
        // whole log4j async appender — latest.log freezes and the main thread can wedge once the
        // queue fills. Append console output to a file in the server root instead.
        val consoleLog = File(serverRoot, "console.out.log")
        println("Starting $jar in $serverRoot with Java 25 launcher $javaLauncher …")
        println("Server console output → $consoleLog")

        val process =
            ProcessBuilder(javaLauncher.absolutePath, "-jar", jar.absolutePath, "-nogui")
                .directory(serverRoot)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(consoleLog))
                .start()
        try {
            writeServerProcessRecord(serverRoot, process, jar)
        } catch (e: Exception) {
            process.destroyForcibly()
            throw e
        }

        try {
            process.waitFor()
        } finally {
            if (!process.isAlive) {
                val record = readServerProcessRecord(serverRoot)
                if (record != null && record.pid == process.pid()) {
                    deleteServerProcessRecord(serverRoot, record)
                }
            } else {
                println("Paper PID ${process.pid()} is still running; retaining $serverPidFileName.")
            }
        }
    }
}
