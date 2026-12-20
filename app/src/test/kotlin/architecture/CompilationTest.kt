package architecture

import org.jdbi.v3.core.Jdbi
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import persistence.query.dsl.WhereClause
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Runs the Kotlin compiler, because "does not compile" and "compiles anywhere" cannot be tested otherwise. */
class CompilationTest {
    @TempDir
    lateinit var temp: Path

    private val dsl = Path.of("src/main/kotlin/persistence/query/dsl")
    private val library = listOf(KotlinVersion::class.java, Jdbi::class.java).map(::locationOf)

    private fun locationOf(type: Class<*>) = Path.of(type.protectionDomain.codeSource.location.toURI()).toString()

    private fun source(name: String, text: String): Path = temp.resolve(name).also { it.writeText(text) }

    private fun compile(sources: List<Path>, classpath: List<String>): Pair<ExitCode, String> {
        val output = ByteArrayOutputStream()
        val options = listOf(
            "-Werror", "-no-stdlib", "-no-reflect",
            "-classpath", classpath.joinToString(File.pathSeparator),
            "-d", temp.resolve("classes").toString(),
        )
        val arguments = options + sources.map { it.toString() }
        val exit = PrintStream(output).use { K2JVMCompiler().exec(it, *arguments.toTypedArray()) }
        return exit to output.toString()
    }

    @Test
    fun `the folder and the examples in its README compile with nothing but JDBI`() {
        val readme = dsl.resolve("README.md").readText().replace("\r\n", "\n")
        val (example, raw) = Regex("```kotlin\n(.*?)```", RegexOption.DOT_MATCHES_ALL)
            .findAll(readme).map { it.groupValues[1] }.toList()
        val usage = source(
            "Usage.kt",
            "import persistence.query.dsl.WhereClause\n$example\n" +
                "fun lock(handle: org.jdbi.v3.core.Handle, title: String?, owner: Long) {\n$raw}",
        )
        val (exit, messages) = compile(listOf(dsl, usage), library)
        assertEquals("", messages)
        assertEquals(ExitCode.OK, exit)
    }

    @Test
    fun `wrong columns, types and sort orders do not compile`() {
        val tables = source(
            "Tables.kt",
            """
            import persistence.query.dsl.*
            class A private constructor(alias: String) : TableAlias("a", alias) {
                val id = column<Long>("id")
                val name = column<String>("name")
                companion object { fun asAlias(alias: String) = A(alias) }
            }
            class B private constructor(alias: String) : TableAlias("b", alias) {
                val region = column<String>("region")
                companion object { fun asAlias(alias: String) = B(alias) }
            }
            enum class Good(override val orderBySql: String) : OrderSort { ID("a.id") }
            class Sneaky(override val orderBySql: String) : OrderSort
            val a = A.asAlias("a")
            val b = B.asAlias("b")
            """,
        )
        val rejected = listOf(
            "where { eq(a.region, \"EU\") }",
            "where { eq(a.nmae, \"x\") }",
            "where { eq(a.id, \"x\") }",
            "where { inList(a.id, listOf(\"x\")) }",
            "where { likePrefix(a.id, \"x\") }",
            "orderBy(\"a.id\")",
            "orderBy(Sneaky(\"a.id\"))",
            "where { limit(1) }",
        )
        val accepted =
            "where { eq(a.id, 1); eq(b.region, \"EU\"); likePrefix(a.name, \"x\") }; orderBy(Good.ID); limit(1)"
        val cases = (rejected + accepted).mapIndexed { index, body ->
            val query = "SelectQuery.from(a, \"a.id\") { $body }"
            source("Case$index.kt", "import persistence.query.dsl.*\nval q$index = $query")
        }
        val (exit, messages) = compile(cases + listOf(tables), library + locationOf(WhereClause::class.java))
        assertEquals(ExitCode.COMPILATION_ERROR, exit, messages)
        val failing = Regex("""(\w+)\.kt:\d+:\d+: error""").findAll(messages).map { it.groupValues[1] }.toSet()
        assertEquals(rejected.indices.map { "Case$it" }.toSet(), failing, messages)
    }
}
