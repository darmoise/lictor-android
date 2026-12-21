package com.github.darmoise.lictor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Checks over the sources: the core stays free of Android, nothing is logged, only allowed imports. */
class ArchitectureTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }
    private val main = File(root, "src/main/kotlin")

    private fun sources(dir: File): List<File> = dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private fun importsOf(f: File): List<String> =
        f.readLines().map { it.trim() }.filter { it.startsWith("import ") }.map { it.removePrefix("import ").substringBefore(" as ").trim() }

    @Test
    fun sourcesExist() {
        assertTrue(sources(main).size >= 20)
        assertTrue(File(main, "com/github/darmoise/lictor/core").isDirectory)
    }

    @Test
    fun coreDoesNotUseAndroid() {
        val core = sources(File(main, "com/github/darmoise/lictor/core"))
        assertTrue(core.isNotEmpty())
        val fqn = Regex("""(?<![\w.])android\.""")
        for (f in core) {
            for (imp in importsOf(f)) {
                assertTrue("${f.name}: $imp", !imp.startsWith("android.") && !imp.startsWith("androidx.") && !imp.startsWith("com.github.darmoise.lictor.android"))
            }
            assertTrue("${f.name} mentions android.", !fqn.containsMatchIn(f.readText()))
        }
    }

    @Test
    fun noLoggingOrConsoleOutput() {
        val banned = listOf(Regex("""\bLog\."""), Regex("""\bprintln\("""), Regex("""\bprint\("""), Regex("""printStackTrace"""), Regex("""System\.(out|err)"""), Regex("""Timber"""))
        for (f in sources(main)) {
            val text = f.readText()
            for (b in banned) assertTrue("${f.name} matches ${b.pattern}", !b.containsMatchIn(text))
        }
    }

    @Test
    fun onlyAllowedImports() {
        val allowed = listOf("kotlin.", "java.", "javax.", "android.", "org.json.", "com.github.darmoise.lictor.")
        for (f in sources(main)) {
            for (imp in importsOf(f)) {
                assertTrue("${f.name}: $imp", allowed.any { imp.startsWith(it) })
                assertTrue("${f.name}: $imp", !imp.startsWith("kotlinx.") && !imp.startsWith("androidx."))
            }
        }
    }

    @Test
    fun buildFileHasOnlyTheStdlibRuntimeDependency() {
        val lines = File(root, "build.gradle.kts").readLines().map { it.trim() }
        val deps = lines.filter { Regex("""^(implementation|api|compileOnly|runtimeOnly)\(""").containsMatchIn(it) }
        assertEquals(emptyList<String>(), deps)
    }

    @Test
    fun noRuleFilesAndOnlyTheInternetPermission() {
        assertTrue(!File(root, "consumer-rules.pro").exists())
        assertTrue(!File(root, "proguard-rules.pro").exists())
        val manifest = File(root, "src/main/AndroidManifest.xml").readText()
        assertEquals(listOf("android.permission.INTERNET"), Regex("""uses-permission android:name="([^"]+)"""").findAll(manifest).map { it.groupValues[1] }.toList())
        assertTrue(!manifest.contains("<application") && !manifest.contains("<service") && !manifest.contains("<receiver"))
    }

    @Test
    fun repositoryTextIsEnglishOnly() {
        val skip = setOf(".git", "build", ".gradle", ".kotlin", ".idea")
        val cyrillic = Regex("[\\u0400-\\u04FF]")
        var checked = 0
        for (f in root.walkTopDown().onEnter { it.name !in skip }.filter { it.isFile }) {
            if (f.extension in setOf("jar", "png", "aar", "class")) continue
            checked++
            assertTrue("${f.relativeTo(root)} has non-English text", !cyrillic.containsMatchIn(f.readText()))
        }
        assertTrue(checked > 20)
    }
}
