package br.com.babaeletronica.monitor

import java.nio.file.Files
import java.nio.file.Path

/**
 * Implementação de [SqlDatabase] para os testes JVM: cada operação executa o
 * CLI oficial do SQLite contra um arquivo real. Assim os testes exercitam o
 * mesmo SQL que o Android executa via SQLiteDatabase.
 */
class CliSqliteDatabase(path: Path) : SqlDatabase {
  val path: Path = path

  init {
    Files.createDirectories(path.toAbsolutePath().parent)
  }

  override fun exec(sql: String, args: List<Any?>) {
    run(".bail on\n" + interpolate(sql, args) + ";\n")
  }

  override fun query(sql: String, args: List<Any?>): List<Map<String, String?>> {
    val prefix = ".bail on\n.mode list\n.headers on\n.nullvalue $NULL_TOKEN\n.separator $COL_SEP $ROW_SEP\n"
    val out = run(prefix + interpolate(sql, args) + ";\n")
    if (out.isEmpty()) return emptyList()
    val rows = out.split(ROW_SEP).filter { it.isNotEmpty() }.map { it.split(COL_SEP, limit = 256) }
    if (rows.isEmpty()) return emptyList()
    val headers = rows.first()
    return rows.drop(1).filter { it.size == headers.size }.map { cols ->
      headers.mapIndexed { i, name -> name to cols[i].takeUnless { it == NULL_TOKEN || it.isEmpty() } }.toMap()
    }
  }

  override fun insert(sql: String, args: List<Any?>): Long {
    val prefix = ".bail on\n.mode list\n.headers off\n"
    val out = run(prefix + interpolate(sql, args) + ";\nSELECT last_insert_rowid();\n")
    return out.trim().toLong()
  }

  override fun <T> transaction(block: () -> T): T = block()

  private fun run(script: String): String {
    val process = ProcessBuilder("sqlite3", "-batch", path.toString())
      .redirectErrorStream(false)
      .start()
    process.outputStream.use { it.write(script.toByteArray(Charsets.UTF_8)) }
    val stdout = process.inputStream.readBytes().toString(Charsets.UTF_8)
    val stderr = process.errorStream.readBytes().toString(Charsets.UTF_8)
    val code = process.waitFor()
    if (code != 0) throw IllegalStateException("sqlite3 falhou ($code): $stderr\nScript: $script")
    return stdout
  }

  private fun interpolate(sql: String, args: List<Any?>): String {
    val out = StringBuilder()
    var argIndex = 0
    var inString = false
    for (c in sql) {
      if (c == '\'') {
        inString = !inString
        out.append(c)
      } else if (c == '?' && !inString) {
        require(argIndex < args.size) { "faltou argumento para o placeholder nº $argIndex em: $sql" }
        out.append(literal(args[argIndex++]))
      } else {
        out.append(c)
      }
    }
    require(argIndex == args.size) { "sobraram argumentos (${args.size - argIndex}) para: $sql" }
    return out.toString()
  }

  private fun literal(value: Any?): String = when (value) {
    null -> "NULL"
    is Boolean -> if (value) "1" else "0"
    is Number -> value.toString()
    else -> "'" + value.toString().replace("'", "''") + "'"
  }

  companion object {
    private const val COL_SEP = '\u001f'
    private const val ROW_SEP = '\u001e'
    private const val NULL_TOKEN = "__NULL__"
  }
}
