package pl.arma.files

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Co synchronizacja zrobiła (albo zrobiłaby — w podglądzie) z jednym elementem. */
enum class SyncKind {
    DOWNLOAD,
    UPLOAD,
    /** Usunięte w telefonie, bo zniknęło z serwera — trafia do kosza kopii. */
    DELETE_LOCAL,
    /** Usunięcie wstrzymane przez bezpiecznik. */
    HELD,
    CREATE_REMOTE_DIR,
    CONFLICT,
    SKIPPED
}

data class SyncAction(
    val path: String,
    val kind: SyncKind,
    val bytes: Long = 0L,
    /** Liczba plików — dla folderu usuniętego w całości więcej niż 1. */
    val files: Int = 1,
    val detail: String? = null
)

enum class SyncResult { OK, PARTIAL, FAILED, BLOCKED }

/** Jeden przebieg synchronizacji wpisu, zapisany w historii. */
data class SyncRecord(
    val start: Long,
    val end: Long,
    val result: SyncResult,
    val counts: Map<SyncKind, Int>,
    val actions: List<SyncAction>,
    val message: String? = null
)

/**
 * Stan jednego przebiegu: co zaplanowano, co zrobiono i co wstrzymano.
 * W podglądzie ([dryRun]) nic nie zmienia się ani w telefonie, ani na serwerze.
 */
internal class SyncRun(val dryRun: Boolean, val allowMassDelete: Boolean = false) {
    val actions = ArrayList<SyncAction>()
    val counts = HashMap<SyncKind, Int>()
    /** Usunięcia w telefonie, wykonywane dopiero po przejściu całego drzewa. */
    val deletions = ArrayList<SyncAction>()
    /** Serwer zwrócił pusty folder, choć wcześniej były w nim pliki. */
    var serverLooksEmpty = false
    var held = 0

    fun record(action: SyncAction) {
        if (actions.size < MAX_ACTIONS) actions += action
        counts[action.kind] = (counts[action.kind] ?: 0) + action.files
    }

    fun defer(action: SyncAction) {
        deletions += action
    }

    companion object {
        /** Tyle pozycji historia pamięta z jednego przebiegu; liczniki obejmują wszystkie. */
        const val MAX_ACTIONS = 300
    }
}

/**
 * Bezpiecznik usuwania: przebieg, który skasowałby w telefonie więcej niż
 * połowę znanych plików (i więcej niż kilka), zatrzymuje się i pyta.
 * Pusty folder na serwerze, choć wcześniej były w nim pliki, to raczej
 * niezamontowany dysk niż prawdziwe usunięcie — też wstrzymuje.
 */
object DeletionGuard {
    const val ALWAYS_ALLOWED = 10

    fun holds(deleting: Int, known: Int, serverLooksEmpty: Boolean, allowed: Boolean): Boolean {
        if (allowed || deleting == 0) return false
        if (serverLooksEmpty) return true
        return deleting > ALWAYS_ALLOWED && deleting * 2 > known
    }
}

/** Historia przebiegów: najnowszy pierwszy, najwyżej [LIMIT] na wpis. */
class OfflineHistory(private val dir: File) {

    fun read(id: String): List<SyncRecord> = runCatching { decode(File(dir, "$id.json").readText()) }.getOrDefault(emptyList())

    @Synchronized
    fun append(id: String, record: SyncRecord) {
        dir.mkdirs()
        val list = (listOf(record) + read(id)).take(LIMIT)
        val file = File(dir, "$id.json")
        val temp = File(dir, "$id.json.tmp")
        temp.writeText(encode(list))
        temp.renameTo(file)
    }

    fun delete(id: String) {
        File(dir, "$id.json").delete()
    }

    companion object {
        const val LIMIT = 30

        fun encode(list: List<SyncRecord>): String = JSONArray().apply {
            list.forEach { r ->
                put(JSONObject().apply {
                    put("start", r.start); put("end", r.end); put("result", r.result.name)
                    r.message?.let { put("message", it) }
                    put("counts", JSONObject().apply { r.counts.forEach { (k, v) -> put(k.name, v) } })
                    put("actions", JSONArray().apply {
                        r.actions.forEach { a ->
                            put(JSONObject().apply {
                                put("p", a.path); put("k", a.kind.name)
                                if (a.bytes != 0L) put("b", a.bytes)
                                if (a.files != 1) put("f", a.files)
                                a.detail?.let { put("d", it) }
                            })
                        }
                    })
                })
            }
        }.toString()

        fun decode(text: String): List<SyncRecord> {
            val array = JSONArray(text)
            return List(array.length()) { i ->
                val o = array.getJSONObject(i)
                val counts = o.optJSONObject("counts")?.let { c ->
                    c.keys().asSequence().mapNotNull { k -> runCatching { SyncKind.valueOf(k) }.getOrNull()?.let { it to c.getInt(k) } }.toMap()
                }.orEmpty()
                val actions = o.optJSONArray("actions")?.let { list ->
                    (0 until list.length()).mapNotNull { j ->
                        val a = list.getJSONObject(j)
                        val kind = runCatching { SyncKind.valueOf(a.getString("k")) }.getOrNull() ?: return@mapNotNull null
                        SyncAction(a.getString("p"), kind, a.optLong("b"), a.optInt("f", 1), a.optString("d").ifEmpty { null })
                    }
                }.orEmpty()
                SyncRecord(
                    o.getLong("start"), o.getLong("end"),
                    runCatching { SyncResult.valueOf(o.getString("result")) }.getOrDefault(SyncResult.FAILED),
                    counts, actions, o.optString("message").ifEmpty { null }
                )
            }
        }
    }
}
