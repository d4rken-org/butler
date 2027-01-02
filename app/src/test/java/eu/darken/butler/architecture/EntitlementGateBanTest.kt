package eu.darken.butler.architecture

import org.junit.jupiter.api.Test
import testhelpers.BaseTest
import java.io.File

/**
 * Keeps entitlement checks on the library's split: actions ask `ProGate`, rendering reads `ProDisplay`.
 * - The pre-library gate API (`UpgradeRepo`, `hasProAccess()`, `CurrentUpgradeInfo`) stays gone. Only the FOSS source
 *   set keeps its own `UpgradeRepoFoss`.
 * - Background and data-owning code (workers, services, receivers, repositories, connection pools) never reads the
 *   display: a display read can say "free" for a paying user whose answer hasn't arrived, and a repository that
 *   destroys or refuses on it would act on a guess.
 * A textual guard: it catches the usual shapes (see `the matchers catch what they are meant to`), not every way to
 * reach a view.
 */
class EntitlementGateBanTest : BaseTest() {

    @Test
    fun `the pre-library gate API stays out of production code`() {
        val violations = productionFiles()
            .filterNot { it.relativePath().startsWith(FOSS_SOURCE_SET) }
            .flatMap { file -> legacyHits(file.readText()).map { "${file.relativePath()}: $it" } }
            .sorted()

        if (violations.isNotEmpty()) {
            throw AssertionError(
                "The pre-library gate API is back:\n" + violations.joinToString("\n") { "  $it" } +
                    "\n\nAsk `eu.darken.entitlement.ProGate` (allows()/decide()) for actions and read " +
                    "`eu.darken.entitlement.ProDisplay` for rendering.",
            )
        }
    }

    @Test
    fun `background and data-owning code never reads the entitlement display`() {
        val violations = productionFiles()
            .filter { it.isEnforced() }
            .flatMap { file -> displayHits(file.readText()).map { "${file.relativePath()}: $it" } }
            .sorted()

        if (violations.isNotEmpty()) {
            throw AssertionError(
                "Display reads in enforced code:\n" + violations.joinToString("\n") { "  $it" } +
                    "\n\nWorkers, services, receivers, repositories and connection pools decide through " +
                    "`ProGate.allows()` or `decide()`. A repository that needs a display-derived value (like the " +
                    "clipboard's visible size) gets it from a display-side class, see ClipboardVisibleLimit.",
            )
        }
    }

    @Test
    fun `the named enforcement sites still exist and are covered`() {
        val files = productionFiles().associateBy { it.relativePath() }
        val problems = REQUIRED_ENFORCED.mapNotNull { path ->
            val file = files[path]
            when {
                file == null -> "$path: no longer exists, update REQUIRED_ENFORCED"
                !file.isEnforced() -> "$path: not matched by the enforcement rule"
                else -> null
            }
        }
        if (problems.isNotEmpty()) throw AssertionError(problems.joinToString("\n"))
    }

    @Test
    fun `the matchers catch what they are meant to`() {
        val legacy = listOf(
            "repo.hasProAccess()",
            "fun SomeRepo.hasProAccess(): Boolean = true",
            "import eu.darken.butler.upgrade.hasProAccess",
            "private val repo: eu.darken.butler.upgrade.UpgradeRepo",
            "val info: CurrentUpgradeInfo",
        )
        val display = listOf(
            "import eu.darken.entitlement.ProDisplay",
            "import eu.darken.entitlement.ProDisplay as Display",
            "import eu.darken.entitlement.*",
            "private val display: eu.darken.entitlement.ProDisplay",
            "val pro = value is eu.darken.entitlement.Entitlement.Pro",
            "if (view.rendersAsPro()) trim()",
            "if (decision.view.entitlement.isPro) trim()",
        )
        val clean = listOf(
            "class UpgradeRepoFoss",
            "import eu.darken.entitlement.ProGate",
            "import eu.darken.entitlement.ProDecision",
            "is eu.darken.entitlement.ProDecision.Granted -> keep()",
            "// hasProAccess() and ProDisplay are only mentioned here",
            "/** See [UpgradeRepo] and eu.darken.entitlement.ProDisplay. */",
            "val text = \"hasProAccess ProDisplay\"",
        )

        val problems = legacy.filter { legacyHits(it).isEmpty() }.map { "legacy not caught: $it" } +
            display.filter { displayHits(it).isEmpty() }.map { "display read not caught: $it" } +
            clean.filter { legacyHits(it).isNotEmpty() || displayHits(it).isNotEmpty() }.map { "false hit: $it" }
        if (problems.isNotEmpty()) throw AssertionError(problems.joinToString("\n"))
    }

    @Test
    fun `the scan sees every module`() {
        val scanned = productionFiles().map { it.relativeTo(repoRoot).invariantSeparatorsPath.substringBefore('/') }
        val missing = declaredModules() - scanned.toSet()
        if (missing.isNotEmpty()) throw AssertionError("No production Kotlin files scanned for $missing")
    }

    private fun hits(code: String, patterns: List<Regex>): List<String> {
        val stripped = code.withoutCommentsAndStringLiterals()
        return patterns.filter { it.containsMatchIn(stripped) }.map { it.pattern }
    }

    private fun legacyHits(code: String) = hits(code, LEGACY_API)

    private fun displayHits(code: String) = hits(code, DISPLAY_ACCESS)

    private fun File.isEnforced(): Boolean {
        val name = nameWithoutExtension
        return ENFORCED_SUFFIXES.any { name.endsWith(it) } || name.contains("Repo")
    }

    private fun declaredModules(): Set<String> = INCLUDE_STATEMENT
        .findAll(File(repoRoot, "settings.gradle").readText())
        .flatMap { PROJECT_PATH.findAll(it.groupValues[1]) }
        .map { it.groupValues[1].replace(':', '/') }
        .toSet() - TEST_SUPPORT_MODULES

    // Every production source set (main plus flavor/build-type ones), never a test one.
    private fun productionFiles(): List<File> = declaredModules().flatMap { module ->
        File(repoRoot, "$module/src").listFiles().orEmpty()
            .filter { it.isDirectory && !it.name.contains("test", ignoreCase = true) }
            .flatMap { sourceSet -> sourceSet.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
    }

    /** Replaces comments and string literals with blanks, so a KDoc naming the API doesn't fail the build. */
    private fun String.withoutCommentsAndStringLiterals(): String {
        val out = StringBuilder(length)
        var i = 0
        while (i < length) {
            val char = this[i]
            val next = if (i + 1 < length) this[i + 1] else ' '
            when {
                char == '/' && next == '/' -> {
                    while (i < length && this[i] != '\n') i++
                    out.append(' ')
                }

                char == '/' && next == '*' -> {
                    i += 2
                    while (i + 1 < length && !(this[i] == '*' && this[i + 1] == '/')) i++
                    i = minOf(i + 2, length)
                    out.append(' ')
                }

                startsWith(RAW_STRING, i) -> {
                    i += RAW_STRING.length
                    while (i < length && !startsWith(RAW_STRING, i)) i++
                    i = minOf(i + RAW_STRING.length, length)
                    out.append(' ')
                }

                char == '"' || char == '\'' -> {
                    i++
                    while (i < length && this[i] != char) {
                        if (this[i] == '\\') i++
                        i++
                    }
                    i++
                    out.append(' ')
                }

                else -> {
                    out.append(char)
                    i++
                }
            }
        }
        return out.toString()
    }

    private fun File.relativePath(): String = relativeTo(repoRoot).invariantSeparatorsPath

    private val repoRoot: File by lazy {
        var candidate: File? = File("").absoluteFile
        while (candidate != null && !File(candidate, "settings.gradle").isFile) candidate = candidate.parentFile
        candidate ?: throw AssertionError("No settings.gradle found above ${File("").absolutePath}")
    }

    companion object {
        private const val FOSS_SOURCE_SET = "app/src/foss/"

        // Word boundaries: a preceding dot (qualified call, import) still matches, `UpgradeRepoFoss` doesn't.
        private val LEGACY_API = listOf(
            Regex("""\bhasProAccess\b"""),
            Regex("""\bUpgradeRepo\b"""),
            Regex("""\bCurrentUpgradeInfo\b"""),
        )

        // The display types by qualified name (import, alias import, fully qualified use, nested types), the
        // wildcard import, and the usual reads of a view.
        private val DISPLAY_ACCESS = listOf(
            Regex("""\beu\.darken\.entitlement\.(?:ProDisplay|EntitlementView|Entitlement)\b"""),
            Regex("""\beu\.darken\.entitlement\.\*"""),
            Regex("""\brendersAsPro\b"""),
            Regex("""\.entitlement\s*\.\s*isPro\b"""),
        )

        private val ENFORCED_SUFFIXES = listOf("Worker", "Service", "Receiver", "Pool")

        /** Enforced sites that must not silently drop out of the rule through a rename. */
        private val REQUIRED_ENFORCED = listOf(
            "app-common-io/src/main/java/eu/darken/butler/common/files/smb/SmbConnectionPool.kt",
            "app-common-io/src/main/java/eu/darken/butler/common/files/sftp/SftpConnectionPool.kt",
            "app-common-io/src/main/java/eu/darken/butler/common/files/webdav/WebDavClientPool.kt",
            "app-workspace/src/main/java/eu/darken/butler/workspace/core/clipboard/ClipboardRepo.kt",
            "app/src/main/java/eu/darken/butler/workspace/core/WorkspaceRepo.kt",
            "app/src/gplay/java/eu/darken/butler/upgrade/core/billing/work/PurchaseAckWorker.kt",
        )

        /** Test-only infrastructure, never shipped. A named list, so it can't become an opt-out. */
        private val TEST_SUPPORT_MODULES = setOf("app-common-test")

        private val INCLUDE_STATEMENT = Regex("""^\s*include\b(.*)$""", RegexOption.MULTILINE)
        private val PROJECT_PATH = Regex("""['"]:([\w\-.:]+)['"]""")
        private const val RAW_STRING = "\"\"\""
    }
}
