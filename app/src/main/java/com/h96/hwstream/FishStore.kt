package com.h96.hwstream

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** L'archivio dei pesci: per ogni vasca elenco, nomi, unioni e foto. Resta sul box tra un riavvio e l'altro. */
internal object FishStore {
    const val SMALL = 99   // la voce del branco di piccoli
    private const val SURE = 0.88   // un pesce indicato col dito e' uno gia' noto solo se gli somiglia molto: un doppione si unisce, uno mancante no
    const val TWIN = 0.03   // vantaggio minimo sugli altri per dire che e' lui
    private const val UNLIKE = 0.3  // sotto, non e' lui nemmeno di taglio o con un'altra luce (discus diversi tra loro: 0,31-0,88)
    private var prefs: SharedPreferences? = null
    private var dir: File? = null
    private var book = JSONObject()   // id posizione -> {tank, at, tried, still, cut, fish: {voce: {n, seen, last: quando, looks: uno per luce, blind: la rete non lo vede}}, names: {voce: nome}}

    @Synchronized
    fun attach(ctx: Context) {
        if (prefs != null) return
        val p = ctx.getSharedPreferences("fish", Context.MODE_PRIVATE); prefs = p
        dir = File(ctx.filesDir, "fish").apply { mkdirs() }
        book = try { JSONObject(p.getString("book", "{}")!!) } catch (_: Exception) { JSONObject() }
        if (!p.getBoolean("faces", false)) { forgetLooks(); save(); p.edit().putBoolean("faces", true).apply() }
        if (!p.getBoolean("tanks", false)) { adopt(); save(); p.edit().putBoolean("tanks", true).apply() }
    }

    /** Archivi fino alla 0.5.8: gli aspetti di pesci diversi si sono mescolati. Chi ha una foto riparte da quella ([known]). */
    @Synchronized
    internal fun forgetLooks() { for (k in book.keyList()) part(k.toInt(), "fish")?.let { f -> for (i in f.keyList()) if (thumb(k.toInt(), i.toInt()) != null) f.getJSONObject(i).run { remove("looks"); remove("look") } } }

    /** Archivi fino alla 0.5.7: era acquario ogni posizione tentata o fotografata. */
    @Synchronized
    internal fun adopt() = (book.keyList() + files("").mapNotNull { f -> f.name.removeSuffix("_vasca.jpg").takeIf { it != f.name } }).forEach { book.child(it).put("tank", true) }

    /** Solo per i test: archivio vuoto, foto in [folder]. */
    @Synchronized
    fun reset(folder: File?) { book = JSONObject(); dir = folder }

    /** Per la pagina: senza i dati che servono solo al riconoscimento. */
    @Synchronized fun json() = JSONObject(book.toString()).also { b -> for (k in b.keyList()) b.getJSONObject(k).let { t ->
        t.remove("still"); t.remove("cut"); t.optJSONObject("pics")?.let { p -> for (i in p.keyList()) p.getJSONObject(i).remove("side") }
        t.optJSONObject("fish")?.let { f -> for (i in f.keyList()) f.getJSONObject(i).run { remove("look"); remove("looks"); remove("counts") } } } }
    /** La posizione e' un acquario: trovata cercando le vasche, aggiunta dall'utente, o con dei pesci visti. */
    @Synchronized fun isTank(pid: Int) = book.optJSONObject("$pid")?.let { it.optBoolean("tank") || it.has("at") || (it.optJSONObject("fish")?.length() ?: 0) > 0 } == true
    @Synchronized fun setTank(pid: Int) { book.child("$pid").put("tank", true); save() }
    /** Il confine tra un pesce e uno del branco ([Tracks]): resta quello del primo appello, o a ogni appello l'elenco cambierebbe. */
    @Synchronized fun cut(pid: Int) = book.optJSONObject("$pid")?.optDouble("cut")?.takeIf { !it.isNaN() }?.toFloat()
    @Synchronized fun cut(pid: Int, px: Float?) { book.optJSONObject("$pid")?.run { if (px == null) remove("cut") else put("cut", px.toDouble()) }; save() }
    /** Quando si e' riusciti a contarne i pesci, 0 = mai. */
    @Synchronized fun counted(pid: Int) = book.optJSONObject("$pid")?.optLong("at") ?: 0L
    private fun save() { prefs?.edit()?.putString("book", book.toString())?.apply() }
    private fun part(pid: Int, key: String) = book.optJSONObject("$pid")?.optJSONObject(key)
    private fun JSONObject.child(key: String) = optJSONObject(key) ?: JSONObject().also { put(key, it) }
    private fun JSONObject.keyList() = keys().asSequence().toList()

    /** Una voce dell'elenco: un pesce solo, o il branco [SMALL] che ne conta [n]. [blind]: la rete non lo vede, si cerca dal movimento. */
    class Entry(val id: Int, val n: Int, val looks: List<DoubleArray>, val blind: Boolean = false)

    @Synchronized
    fun fish(pid: Int): List<Entry> = part(pid, "fish")?.let { o -> o.keyList().sortedBy { it.toInt() }.map { k ->
        val f = o.getJSONObject(k); Entry(k.toInt(), f.optInt("n"), (f.optJSONArray("looks") ?: f.optJSONArray("look")?.let { JSONArray(listOf(it)) })?.let { l -> (0 until l.length()).map { i -> l.getJSONArray(i).let { a -> DoubleArray(a.length()) { a.getDouble(it) } } } } ?: emptyList(), f.optBoolean("blind")) } } ?: emptyList()

    /**
     * L'utente ha indicato col dito un pesce della vasca [pid] che ha aspetto [look]: la sua voce, e com'era prima (null = nuova).
     * [blind]: la rete non lo vede.
     */
    @Synchronized
    fun point(pid: Int, look: DoubleArray, blind: Boolean, lookOf: (File) -> DoubleArray?): Pair<Int, String?> {
        val fish = book.child("$pid").child("fish")
        val old = known(pid, lookOf).mapNotNull { e -> Look.nearest(e.looks, look)?.let { Triple(e, Look.match(it, look), if (Look.sameLight(it, look)) SURE else Look.KIN) } }
            .filter { it.second >= it.third }.maxByOrNull { it.second }?.first
        val id = old?.id ?: free(fish); val was = old?.let { fish.getJSONObject("$id").toString() }
        fish.put("$id", entry(1, Look.learn(old?.looks ?: emptyList(), look), blind && old?.blind != false))
        save()
        return id to was
    }

    /** Il pesce [look] non era la voce [id]: quella torna com'era ([was]) e lui ne prende una nuova, null se la vasca non c'e' piu'. */
    @Synchronized
    fun split(pid: Int, id: Int, was: String, look: DoubleArray, blind: Boolean): Int? {
        val fish = part(pid, "fish") ?: return null
        if (fish.has("$id")) fish.put("$id", JSONObject(was))
        return free(fish).also { fish.put("$it", entry(1, listOf(look), blind)); save() }
    }

    /** Questi pesci, che la rete non vede, all'appello c'erano. */
    @Synchronized
    fun saw(pid: Int, ids: Set<Int>) {
        if (ids.isEmpty()) return
        ids.forEach { part(pid, "fish")?.optJSONObject("$it")?.put("seen", 1)?.put("last", System.currentTimeMillis()) }
        book.optJSONObject("$pid")?.put("at", System.currentTimeMillis()); save()
    }

    private fun entry(seen: Int, looks: List<DoubleArray>, blind: Boolean, last: Long = System.currentTimeMillis()) =
        JSONObject().put("n", 1).put("seen", seen).put("looks", json(looks)).apply { if (last > 0) put("last", last); if (blind) put("blind", true) }
    private fun free(fish: JSONObject) = generateSequence(0) { it + 1 }.first { !fish.has("$it") && it != SMALL }
    /** I pesci singoli in elenco, con l'aspetto letto dalla foto se manca. */
    private fun known(pid: Int, lookOf: (File) -> DoubleArray?) =
        fish(pid).filter { it.id != SMALL }.map { e -> Entry(e.id, 1, e.looks.ifEmpty { listOfNotNull(thumb(pid, e.id)?.let(lookOf)) }, e.blind) }

    /**
     * Esito di un appello: [net] = aspetto dei pesci visti dalla rete, [moving] = di quelli visti solo dal movimento, [small] = quanti piccoli, [resting] = aspetto di cio' che non si e'
     * mai mosso, [apart] = quanti in fondo a [net] non si sono mai visti insieme agli altri. Chi c'era resta (se manca lo si vede), chi avanza
     * prende una voce rimasta libera; e' nuovo se non ce n'e' o se non somiglia a nessuna voce; chi sta fermo non e' mai nuovo, ma se e' identico a un pesce noto
     * e' lui che dorme. Ritorna la voce di ognuno, prima [net] poi [moving], -1 = forse un pesce gia' contato. [lookOf] legge l'aspetto dalla foto
     * per le voci che non ce l'hanno; [kin] dice quanto il pesce visto e la voce si somigliano in foto, se le hanno tutti e due.
     */
    @Synchronized
    fun record(pid: Int, net: List<DoubleArray?>, small: Int, resting: List<DoubleArray> = emptyList(), moving: List<DoubleArray?> = emptyList(), apart: Int = 0, kin: (Int, Int) -> Double? = { _, _ -> null }, lookOf: (File) -> DoubleArray?): List<Int> {
        val t = book.child("$pid"); val now = System.currentTimeMillis(); t.put("tried", now); val seen = net + moving
        val old = known(pid, lookOf); val light = (seen + resting).firstOrNull { it != null }
        val looks = old.map { Look.nearest(it.looks, light) }
        val pics = Array(seen.size) { i -> Array(old.size) { j -> kin(i, old[j].id) } }
        // un aspetto vecchio, senza luce, non dice con quale era; una foto riconosciuta dice che e' la stessa
        val dark = light != null && looks.none { it != null && it.size == light.size && Look.sameLight(it, light) } && pics.none { p -> p.any { it != null && it >= Look.KIN } }
        fun like(i: Int, j: Int, floor: Double = Look.KIN): Double { val a = seen[i]; val b = looks[j]
            return pics[i][j]?.takeIf { !dark } ?: if (a == null || b == null) maxOf(Look.KIN, floor) else Look.match(a, b) }
        val who = Look.assign(seen.size, old.size, Look.KIN) { i, j -> like(i, j) }
        // con una luce mai vista i colori ingannano: prima di dire che un pesce e' nuovo, si va per esclusione tra le voci rimaste
        // e la sagoma vista dal movimento e' ritagliata in un altro modo: lo stesso vale tra lei e una voce della rete
        val guess = BooleanArray(seen.size) { i -> who[i] >= 0 && old.indices.any { it != who[i] && like(i, it) > like(i, who[i]) - TWIN } }   // tra due che si somigliano non si impara: finirebbero uguali
        fun exclude(from: (Int) -> Boolean, to: (FishStore.Entry) -> Boolean, floor: Double = 0.5) {
            val fish = seen.indices.filter { who[it] < 0 && from(it) }; val left = old.indices.filter { it !in who && to(old[it]) }
            Look.assign(fish.size, left.size, floor) { i, j -> like(fish[i], left[j], floor) }.forEachIndexed { i, j -> if (j >= 0) { who[fish[i]] = left[j]; guess[fish[i]] = true } }
        }
        if (dark) exclude({ true }, { true }) else { exclude({ it >= net.size }, { true }); exclude({ true }, { it.blind }) }
        val free = old.indices.filter { it !in who && looks[it] != null }
        val asleep = Look.assign(resting, free.map { looks[it] }, SURE).filter { it >= 0 }.map { old[free[it]].id }.toSet()
        if (seen.isEmpty() && small == 0 && asleep.isEmpty()) { save(); return emptyList() }   // luce spenta: l'appello non vale
        // chi manca spiega chi avanza, anche se oggi gli somiglia poco; l'aspetto non si impara ([guess])
        val extra = if (old.isEmpty()) IntRange.EMPTY else net.size - apart until net.size
        // diverso da tutte le voci: e' nuovo, anche se gli altri oggi stanno dietro le rocce
        fun odd(i: Int) = !dark && seen[i] != null && old.indices.all { looks[it] != null && like(i, it) < 0.5 }
        exclude({ it !in extra && !odd(it) }, { it.id !in asleep }, UNLIKE)
        val rest = seen.indices.filter { who[it] < 0 }
        val new = rest.filter { odd(it) }.let { o -> o + (rest - o.toSet() - extra.toSet()).take(maxOf(0, seen.size - extra.count() - who.count { it >= 0 } - o.size)) }
        val fish = t.child("fish")
        val ids = who.mapIndexed { i, j -> if (j >= 0) old[j].id else if (i !in new) -1 else free(fish).also { id -> fish.put("$id", JSONObject()) } }
        for (e in old) if (e.id !in ids) fish.put("${e.id}", if (e.id in asleep) entry(1, e.looks, e.blind) else entry(0, e.looks, e.blind, fish.optJSONObject("${e.id}")?.optLong("last") ?: 0))
        ids.forEachIndexed { i, id ->
            if (id < 0) return@forEachIndexed
            val was = who[i].takeIf { it >= 0 }?.let { old[it].looks } ?: emptyList()
            fish.put("$id", entry(1, if (guess[i]) was else Look.learn(was, seen[i]), i >= net.size && (who[i] < 0 || old[who[i]].blind)))
        }
        val school = fish.optJSONObject("$SMALL")
        if (school != null || small > 0) {   // quanti sono: il massimo degli ultimi appelli, cosi' un conto sbagliato non resta per sempre
            val c = ((school?.optJSONArray("counts")?.let { a -> List(a.length()) { a.getInt(it) } } ?: listOfNotNull(school?.optInt("n"))) + listOf(small).filter { it > 0 }).takeLast(3)
            fish.put("$SMALL", JSONObject().put("n", c.maxOrNull() ?: 0).put("seen", small).put("counts", JSONArray(c))
                .put("last", if (small > 0) now else school!!.optLong("last")))
        }
        t.put("at", now); save()
        return ids
    }

    private fun json(looks: List<DoubleArray>) = JSONArray(looks.map { l -> JSONArray(l.map { Math.round(it * 1000) / 1000.0 }) })

    /** Posti dove un oggetto fermo passa per pesce, gradi. */
    @Synchronized
    fun still(pid: Int): List<Census.Pt> = book.optJSONObject("$pid")?.optJSONArray("still")?.let { a -> (0 until a.length()).map { i -> a.getJSONArray(i).let { Census.Pt(it.getDouble(0), it.getDouble(1)) } } } ?: emptyList()
    @Synchronized
    fun still(pid: Int, at: List<Census.Pt>) { book.optJSONObject("$pid")?.put("still", JSONArray(at.map { JSONArray(listOf(it.pan, it.tilt)) })); save() }

    /** Nome di un pesce in questa vasca. Lo stesso nome di un'altra voce = e' lo stesso pesce: diventano una. */
    @Synchronized
    fun rename(pid: Int, cls: Int, name: String?) {
        val t = book.optJSONObject("$pid") ?: return
        val names = t.child("names"); val nm = name?.trim()?.take(40).orEmpty()
        if (nm.isEmpty()) names.remove("$cls")
        else {
            val twin = names.keyList().any { it != "$cls" && names.optString(it).equals(nm, true) && part(pid, "fish")?.has(it) == true }
            if (twin) remove(pid, t, "$cls") else names.put("$cls", nm)
        }
        save()
    }

    private fun remove(pid: Int, t: JSONObject, cls: String) {
        t.child("fish").remove(cls); t.child("names").remove(cls); t.child("pics").remove(cls)
        file("${pid}_$cls")?.delete(); files("${pid}_${cls}_").forEach { it.delete() }
    }

    /** Toglie dall'elenco una voce che non e' un pesce o e' un doppione. Senza la voce dei piccoli, da qui ogni pesciolino ha la sua. */
    @Synchronized
    fun drop(pid: Int, cls: Int) { book.optJSONObject("$pid")?.let { remove(pid, it, "$cls"); if (cls == SMALL) it.put("cut", 0.0); save() } }

    /** Via l'elenco e le foto della vasca. */
    @Synchronized
    fun clear(pid: Int) { book.remove("$pid"); save(); files("${pid}_").forEach { it.delete() } }

    // --- foto: <vasca>_<voce>.jpg la copertina, <vasca>_<voce>_<posa>.jpg, <vasca>_vasca.jpg, e durante un appello new_<percorso>_<posa>.jpg ---

    private fun file(name: String) = dir?.let { File(it, "$name.jpg") }
    private fun files(prefix: String): List<File> = dir?.listFiles { f -> f.name.startsWith(prefix) }?.toList() ?: emptyList()

    private fun photo(pid: Int, cls: Int, pose: String) = file("${pid}_$cls" + if (pose == Portrait.COVER) "" else "_$pose")
    fun thumb(pid: Int, cls: Int, pose: String = Portrait.COVER): File? = photo(pid, cls, pose)?.takeIf { it.isFile }
    fun view(pid: Int): File? = file("${pid}_vasca")?.takeIf { it.isFile }

    private fun shoot(name: String, take: (File) -> Unit) {
        val f = file(name) ?: return
        f.delete()   // meglio nessuna foto che una vecchia
        try { take(f) } catch (e: Exception) { Log.w("FishStore", "foto $name: ${e.message}") }
    }
    fun shootTank(pid: Int, take: (File) -> Unit) = shoot("${pid}_vasca", take)
    fun shootTrack(id: Int, pose: String, take: (File) -> Unit) = shoot("new_${id}_$pose", take)
    fun clearTracks() = files("new_").forEach { it.delete() }

    /** Una foto di prima dei voti ne prende uno, o la batterebbe qualunque altra. */
    @Synchronized
    fun rate(pid: Int, id: Int, score: (File) -> Float) {
        val f = thumb(pid, id) ?: return; val pics = book.child("$pid").child("pics").child("$id")
        if (!pics.has(Portrait.COVER)) { pics.put(Portrait.COVER, score(f).toDouble()); save() }
    }
    /** Tutte le foto del pesce [id]. */
    fun photos(pid: Int, id: Int) = (listOf(Portrait.COVER) + Portrait.POSES).mapNotNull { thumb(pid, id, it) }
    /** La foto appena fatta al percorso [track]. */
    fun trackPhoto(track: Int, pose: String) = file("new_${track}_$pose")?.takeIf { it.isFile }

    /** Il fianco [Portrait.SIDE] del pesce [id] e' quello di [layout]; vero se per lui quello e' l'altro. */
    @Synchronized
    fun side(pid: Int, id: Int, layout: FloatArray): Boolean {
        if (part(pid, "fish")?.has("$id") != true) return false
        val pics = book.child("$pid").child("pics").child("$id"); val was = pics.optJSONArray("side")
        if (was == null || was.length() != layout.size) { pics.put("side", JSONArray(layout.map { Math.round(it).toInt() })); save(); return false }
        return Portrait.turned(FloatArray(was.length()) { was.getInt(it).toFloat() }, layout) < 0
    }

    /** Ogni pesce tiene la foto piu' bella di ogni posa: quella appena fatta al percorso [track] prende il posto della sua se il voto [score] la batte. Vero se e' cambiata. */
    @Synchronized
    fun keepPhoto(pid: Int, id: Int, track: Int, shot: String, score: Float, pose: String = shot): Boolean {
        if (part(pid, "fish")?.has("$id") != true) return false   // tolto mentre lo si guardava: il numero puo' passare a un altro
        val to = photo(pid, id, pose) ?: return false; val from = file("new_${track}_$shot")!!
        val pics = book.child("$pid").child("pics").child("$id")
        if (!from.exists() || to.exists() && score <= pics.optDouble(pose, 0.0) * Portraits.BETTER) return false
        val tmp = file("new_tmp")!!   // a disco pieno resta quella di prima
        try { from.copyTo(tmp, overwrite = true) } catch (e: Exception) { Log.w("FishStore", "foto $pid/$id: ${e.message}"); return false }
        if (!tmp.renameTo(to)) return false
        pics.put(pose, Math.round(score * 10) / 10.0); save(); return true
    }
}
