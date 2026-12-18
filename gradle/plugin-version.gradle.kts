import java.io.ByteArrayOutputStream
import java.util.Properties
import org.gradle.language.jvm.tasks.ProcessResources

// Standalone repositories carry the same script. Multi-wrapper builds share it at the repository root.
val repo = if (file("gradle/plugin-version.gradle.kts").isFile) rootDir else rootDir.parentFile
val releases = Properties().apply {
    repo.resolve("gradle/version.properties").inputStream().use { load(it) }
}
val pluginVersion = releases.getProperty("version") ?: error("Missing version in gradle/version.properties")
val number = "(?:0|[1-9][0-9]*)"
val release = Regex("""$number\.$number\.$number(?:-(alpha|beta|rc)\.[1-9][0-9]*)?""")
    .matchEntire(pluginVersion) ?: error("Expected MAJOR.MINOR.PATCH with optional -alpha.N, -beta.N or -rc.N")
val channel = when (release.groupValues[1]) {
    "alpha" -> "Alpha"
    "beta" -> "Beta"
    "rc" -> "RC"
    else -> "Release"
}
version = pluginVersion

// Only the requested build owns a CI tag. Included API builds have their own version.
if (gradle.parent == null && providers.environmentVariable("GITHUB_REF_TYPE").orNull == "tag") {
    val ref = providers.environmentVariable("GITHUB_REF_NAME").get()
    check(ref == pluginVersion || ref == "v$pluginVersion") { "Tag $ref does not match version $pluginVersion" }
}

val buildNumber = providers.gradleProperty("buildNumber")
    .orElse(providers.environmentVariable("GITHUB_RUN_NUMBER"))
    .orElse(providers.environmentVariable("CI_PIPELINE_IID"))
    .orElse(providers.environmentVariable("BUILD_NUMBER"))
    .getOrElse("local")
require(buildNumber.matches(Regex("local|[0-9]{1,20}"))) { "Expected a numeric buildNumber or local" }

// Catch failures inside the value source so a missing executable is a cacheable result.
abstract class GitCommit : ValueSource<String, GitCommit.Parameters> {
    interface Parameters : ValueSourceParameters {
        val checkout: DirectoryProperty
    }

    @get:Inject abstract val executor: ExecOperations

    override fun obtain(): String {
        val output = ByteArrayOutputStream()
        return try {
            val result = executor.exec {
                workingDir(parameters.checkout.get())
                commandLine("git", "rev-parse", "--verify", "HEAD")
                standardOutput = output
                errorOutput = ByteArrayOutputStream()
                isIgnoreExitValue = true
            }
            val sha = output.toString(Charsets.US_ASCII).trim()
            if (result.exitValue == 0 && sha.matches(Regex("[0-9a-f]{40}|[0-9a-f]{64}"))) sha.take(8) else "unknown"
        } catch (_: GradleException) {
            "unknown"
        }
    }
}

// A source archive must not inherit the SHA of an unrelated enclosing checkout.
val commit = if (!repo.resolve(".git").exists()) "unknown" else providers.of(GitCommit::class) {
    parameters.checkout.set(repo)
}.get()

val descriptor = repo.resolve("src/main/resources/paper-plugin.yml").takeIf { it.isFile }
    ?: repo.resolve("core/src/main/resources/paper-plugin.yml")
val pluginName = descriptor.readLines().first { it.startsWith("name:") }.substringAfter(':').trim()

tasks.named<ProcessResources>("processResources") {
    val info = mapOf("version" to pluginVersion, "channel" to channel, "build" to buildNumber, "commit" to commit)
    filteringCharset = "UTF-8"
    inputs.properties(info)
    filesMatching(listOf("paper-plugin.yml", "META-INF/${pluginName.lowercase()}/build.properties")) {
        expand(info)
    }
}

tasks.withType<Jar>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    manifest.attributes(mapOf(
        "Implementation-Title" to pluginName,
        "Implementation-Version" to pluginVersion,
        "Build-Channel" to channel,
        "Build-Number" to buildNumber,
        "Git-Commit" to commit,
    ))
}
