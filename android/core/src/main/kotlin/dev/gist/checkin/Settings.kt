package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject

/**
 * Settings on the database (table setting, [DbPrefs]) through the Kotlin core, the Go core or
 * both (GoCore piece SETTINGS; shared/core package settings: "settings.load",
 * "settings.commit"). [DbPrefs] keeps the cache; this reads and writes the rows.
 */
class Settings(private val db: GistDb, private val profile: String, private val ns: String) {
    private fun usesGo() = GoCore.go != null && GoCore.useFor(GoCore.SETTINGS) != GoCore.Use.KOTLIN

    private fun request(call: String, args: JSONObject): String =
        JSONObject().put("call", call).put("args", args.put("profile", profile).put("ns", ns)).toString()

    /** The namespace's values: Int, Long, Boolean, Float, String or Set<String>. */
    fun load(): MutableMap<String, Any> {
        if (!usesGo()) return DbPrefs.load(db.sql, profile, ns)
        return db.tx { w ->
            val req = request("settings.load", JSONObject())
            GoCore.pick(GoCore.SETTINGS, { "settings.load $ns" }, { DbPrefs.load(db.sql, profile, ns) }) { g -> decode(g.run(w, req)) }
        }
    }

    /** Applies [puts] in order (null: remove), after clearing the namespace with [clear]. */
    fun commit(clear: Boolean, puts: Map<String, Any?>) = db.tx { w ->
        val kotlin = {
            if (clear) w.delete("setting", "profile_id = ? AND ns = ?", profile, ns)
            puts.forEach { (k, v) ->
                if (v == null) w.delete("setting", "profile_id = ? AND ns = ? AND key = ?", profile, ns, k)
                else DbPrefs.write(w, profile, ns, k, v)
            }
        }
        if (!usesGo()) return@tx kotlin()
        val req = request("settings.commit", JSONObject().put("clear", clear).put("puts", JSONArray(puts.map { (k, v) -> put(k, v) })))
        GoCore.pickWrite(GoCore.SETTINGS, w, { "settings.commit $ns ${puts.keys}" }, { snapshot(it, profile, ns) }, kotlin) { g -> g.run(w, req); Unit }
    }

    companion object {
        /** One change as the Go core takes it: {key, type, value}, or {key} to remove it. */
        fun put(key: String, v: Any?): JSONObject {
            val o = JSONObject().put("key", key)
            when (v) {
                null -> {}
                is Int -> o.put("type", "i").put("value", v)
                is Long -> o.put("type", "l").put("value", v)
                is Boolean -> o.put("type", "b").put("value", v)
                is Float -> o.put("type", "f").put("value", v.toString())
                is String -> o.put("type", "s").put("value", v)
                is Set<*> -> o.put("type", "set").put("value", JSONArray(v.map { it.toString() }))
                else -> throw IllegalArgumentException("Can't keep a ${v::class.java.simpleName} in settings")
            }
            return o
        }

        /** The Go core's answer to "settings.load". */
        fun decode(answer: String): MutableMap<String, Any> {
            val o = JSONObject(answer)
            val out = HashMap<String, Any>()
            o.keys().forEach { k ->
                val e = o.getJSONObject(k)
                val v: Any? = when (e.getString("type")) {
                    "i" -> e.getInt("value")
                    "l" -> e.getLong("value")
                    "b" -> e.getBoolean("value")
                    "f" -> e.getString("value").toFloatOrNull()
                    "s" -> e.getString("value")
                    "set" -> e.getJSONArray("value").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
                    else -> null
                }
                if (v != null) out[k] = v
            }
            return out
        }

        /** The namespace's rows, sets as data (the two cores write the same list differently). */
        fun snapshot(w: SqlTx, profile: String, ns: String? = null): String {
            val rows = if (ns == null) w.queryTyped("SELECT * FROM setting WHERE profile_id = ? ORDER BY ns, key", profile)
            else w.queryTyped("SELECT * FROM setting WHERE profile_id = ? AND ns = ? ORDER BY key", profile, ns)
            return rows.joinToString("\n") { r ->
                "setting " + r.entries().mapValues { (k, v) ->
                    if (k == "value" && r.entries()["type"] == "set" && v is String) runCatching { JSONArray(v).toString() }.getOrDefault(v) else v
                }
            }
        }
    }
}
