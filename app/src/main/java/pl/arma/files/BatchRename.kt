package pl.arma.files

/**
 * Zbiorcza zmiana nazw: zamiana tekstu (albo wyrażenia regularnego) w nazwie
 * bez rozszerzenia, potem wzór z numerem. Rozszerzenie zostaje nietknięte,
 * żeby plik dalej otwierał się tym samym programem.
 *
 * Wzór: `{name}` to nazwa po zamianie, `{n}` numer, `{n:3}` numer z zerami
 * do trzech cyfr (001, 002…).
 */
object BatchRename {

    enum class Problem { EMPTY, INVALID, DUPLICATE, EXISTS }

    data class Entry(val old: String, val new: String, val problem: Problem? = null) {
        val changed: Boolean get() = old != new
    }

    data class Options(
        val find: String = "",
        val replace: String = "",
        val regex: Boolean = false,
        val ignoreCase: Boolean = false,
        val template: String = NAME,
        val start: Int = 1
    )

    const val NAME = "{name}"

    private val number = Regex("""\{n(?::(\d{1,2}))?\}""")

    /** Rzuca [IllegalArgumentException] przy błędnym wyrażeniu regularnym. */
    fun preview(names: List<String>, options: Options, others: Set<String> = emptySet()): List<Entry> {
        val pattern = if (options.find.isEmpty()) null
        else if (options.regex) Regex(options.find, if (options.ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet())
        else Regex(Regex.escape(options.find), if (options.ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet())
        val proposed = names.mapIndexed { index, old ->
            val dot = old.lastIndexOf('.')
            val hasExt = dot > 0
            val base = if (hasExt) old.substring(0, dot) else old
            val ext = if (hasExt) old.substring(dot) else ""
            val replaced = when {
                pattern == null -> base
                // W zwykłym tekście „$” i „\” w zamianie to zwykłe znaki.
                options.regex -> pattern.replace(base, options.replace)
                else -> pattern.replace(base, Regex.escapeReplacement(options.replace))
            }
            val numbered = number.replace(options.template.ifEmpty { NAME }) { m ->
                val n = options.start + index
                val digits = m.groupValues[1].toIntOrNull() ?: 0
                n.toString().padStart(digits, '0')
            }
            (numbered.replace(NAME, replaced) + ext).trim()
        }
        // Nazwy porównujemy bez wielkości liter — tak traktuje je FAT, SMB i SAF.
        val counts = proposed.groupingBy { it.lowercase() }.eachCount()
        val stay = others.map { it.lowercase() }.toSet()
        val leaving = names.map { it.lowercase() }.toSet()
        return names.zip(proposed).map { (old, new) ->
            val problem = when {
                new.isEmpty() -> Problem.EMPTY
                new == "." || new == ".." || new.any { it == '/' || it == '\\' || it == '\u0000' } -> Problem.INVALID
                (counts[new.lowercase()] ?: 0) > 1 -> Problem.DUPLICATE
                new.lowercase() in stay && new.lowercase() !in leaving -> Problem.EXISTS
                else -> null
            }
            Entry(old, new, problem)
        }
    }

    /**
     * Czy zmiana wymaga przejścia przez nazwy tymczasowe: któraś nowa nazwa
     * jest starą nazwą innego pliku z tej samej partii (np. zamiana a↔b).
     */
    fun needsTemporaryNames(entries: List<Entry>): Boolean {
        val olds = entries.filter { it.changed }.map { it.old.lowercase() }.toSet()
        return entries.any { it.changed && it.new.lowercase() in olds && it.new.lowercase() != it.old.lowercase() }
    }
}
