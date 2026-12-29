package br.com.babaeletronica.monitor

/**
 * Pequena fronteira de acesso ao SQLite. No Android é implementada com
 * SQLiteDatabase; nos testes JVM, com o CLI oficial do SQLite.
 */
interface SqlDatabase {
  fun exec(sql: String, args: List<Any?> = emptyList())

  /** Retorna colunas como texto (ou null). A ordem das linhas é preservada. */
  fun query(sql: String, args: List<Any?> = emptyList()): List<Map<String, String?>>

  /** Executa um INSERT e devolve o rowid gerado. */
  fun insert(sql: String, args: List<Any?> = emptyList()): Long

  fun <T> transaction(block: () -> T): T = block()
}
