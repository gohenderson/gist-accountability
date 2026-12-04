package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject

/**
 * Comparing JSON as data, not text: the same keys and values, numbers by value (40 and 40.0 are
 * the same), key order and spacing ignored. Ids the reader made up (for steps and questions
 * saved without one) can't match between two readers, so any "id" whose value isn't in
 * [input] matches any other made-up id.
 */
object JsonTrees {
    fun same(a: Any?, b: Any?, input: String = ""): Boolean = same(a, b, input, null)

    private fun same(a: Any?, b: Any?, input: String, key: String?): Boolean = when {
        a is JSONObject && b is JSONObject ->
            a.keys().asSequence().toSet() == b.keys().asSequence().toSet() &&
                a.keys().asSequence().all { k -> same(a.opt(k), b.opt(k), input, k) }
        a is JSONArray && b is JSONArray ->
            a.length() == b.length() && (0 until a.length()).all { same(a.opt(it), b.opt(it), input, null) }
        a is Number && b is Number -> a.toDouble() == b.toDouble()
        a is String && b is String && key == "id" && a != b -> madeUp(a, input) && madeUp(b, input)
        else -> a == b || (isNull(a) && isNull(b))
    }

    private fun madeUp(id: String, input: String) = !input.contains("\"$id\"")

    private fun isNull(x: Any?) = x == null || x == JSONObject.NULL
}
