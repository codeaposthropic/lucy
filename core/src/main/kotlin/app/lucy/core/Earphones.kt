package app.lucy.core

/** A measured headphone or earphone from AutoEq, with the ten gains that bring it to a neutral sound. */
class Earphone(val name: String, val source: String, val eq: EqSettings) {
    val key = fold(name)
    private val joined = key.replace(" ", "")
    fun fits(words: List<String>) = words.all { it in key || it in joined }
}

/** One line per measurement: name, who measured it, and ten gains in tenths of a decibel. */
fun parseEarphones(text: String): List<Earphone> = text.lineSequence().mapNotNull { l ->
    val p = l.split('\t')
    if (p.size != 3) return@mapNotNull null
    val g = p[2].split(' ').mapNotNull { it.toIntOrNull()?.div(10f)?.coerceIn(-12f, 12f) }
    if (g.size == 10) Earphone(p[0], p[1], EqSettings(g)) else null
}.toList()

private val VAGUE = setOf("earbuds", "earphones", "earphone", "headphones", "headphone", "wireless", "bluetooth", "tws", "the")

/** Best matches first: names that start with what was typed, then short names. */
fun searchEarphones(all: List<Earphone>, query: String, limit: Int = 40): List<Earphone> {
    val typed = fold(query)
    val words = typed.split(' ').filter { it.isNotEmpty() }.let { w -> w.filter { it !in VAGUE }.ifEmpty { w } }
    if (words.isEmpty()) return emptyList()
    return all.filter { it.fits(words) }.sortedWith(compareBy({ !it.key.startsWith(words[0]) }, { it.key.length }, { it.key })).take(limit)
}

/** Tuning by ear, for earphones that nobody has measured. Each step is heard live and picks one of three. */
class TuneStep(val question: String, val listen: String, val options: List<Pair<String, EqSettings>>)

private fun eq(vararg b: Float, bass: Float = 0f, air: Float = 0f) = EqSettings(b.toList(), bass, air)

val TUNE_STEPS = listOf(
    TuneStep("How is the bass?", "Listen to the drums and the bass line.", listOf(
        "Too much" to eq(-3f, -3.5f, -3f, -1.5f, 0f, 0f, 0f, 0f, 0f, 0f), "Just right" to EqSettings.FLAT, "Too little" to eq(4f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f, 0f))),
    TuneStep("Do voices sound boxed in?", "As if the singer stood in a small room.", listOf(
        "Yes, muffled" to eq(0f, 0f, -1.5f, -3f, -2f, 0f, 1f, 0f, 0f, 0f), "No" to EqSettings.FLAT, "Too thin" to eq(0f, 0f, 1f, 2f, 1.5f, 0f, 0f, 0f, 0f, 0f))),
    TuneStep("Where is the singer?", "The voice should stand a little in front of the music.", listOf(
        "Too far back" to eq(0f, 0f, 0f, 0f, 0f, 1.5f, 2.5f, 1.5f, 0f, 0f), "Just right" to EqSettings.FLAT, "Too loud" to eq(0f, 0f, 0f, 0f, 0f, -1.5f, -2.5f, -1f, 0f, 0f))),
    TuneStep("Do S sounds and cymbals sting?", "Turn it up a little for this one.", listOf(
        "Yes, sharp" to eq(0f, 0f, 0f, 0f, 0f, 0f, 0f, -2f, -3.5f, -1f), "No" to EqSettings.FLAT, "Too dull" to eq(0f, 0f, 0f, 0f, 0f, 0f, 0f, 1.5f, 2.5f, 1f))),
    TuneStep("Is there enough sparkle?", "Listen for breath, strings and the air around them.", listOf(
        "Too much" to eq(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, -1f, -3f), "Just right" to EqSettings.FLAT, "More, please" to eq(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 1f, 3f, air = 1f))),
)

/** Adds up the answers so far. [picks] holds the option taken at each step. */
fun tuned(picks: List<Int>): EqSettings = picks.withIndex().fold(EqSettings.FLAT) { sum, (step, pick) ->
    val o = TUNE_STEPS[step].options[pick].second
    EqSettings(sum.bands.zip(o.bands) { a, b -> (a + b).coerceIn(-12f, 12f) }, sum.bass + o.bass, sum.air + o.air)
}
