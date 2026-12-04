package dev.gist.checkin

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The shared test file for maths problems, stats and scores, grouping and run detection (repo
 * root shared/core/vectors/numbers.json, written by make_numbers.py), the one the Go core
 * checks too.
 */
class NumbersVectorsTest {
    private val v = JSONObject(File("../../shared/core/vectors/numbers.json").readText())

    private fun list(a: JSONArray): List<JSONObject> = (0 until a.length()).map { a.getJSONObject(it) }
    private fun strings(a: JSONArray): List<String> = (0 until a.length()).map { a.getString(it) }

    @Test fun generatorAndProblems() {
        val rng = list(v.getJSONArray("rng"))
        assertTrue(rng.isNotEmpty())
        rng.forEach {
            val r = MathGen.Rng(it.getLong("seed"))
            val want = it.getJSONArray("next")
            for (i in 0 until want.length()) assertEquals("seed ${it.getLong("seed")} #$i", want.getLong(i), r.next())
        }
        list(v.getJSONArray("problems")).forEach {
            val p = it.getJSONObject("problem")
            assertEquals(it.toString(), MathGen.Problem(p.getString("text"), p.getLong("answer")), MathGen.make(it.getInt("level"), it.getLong("seed")))
        }
    }

    companion object {
        fun question(o: JSONObject) = Question(o.getString("id"), "", o.getBoolean("yesIsGood"), o.getString("type"))

        fun slot(o: JSONObject): SlotResult {
            val answers = o.getJSONObject("answers").let { a -> a.keys().asSequence().toList().associateWith { a.getBoolean(it) } }
            val values = o.getJSONObject("values").let { a -> a.keys().asSequence().toList().associateWith { a.getString(it) } }
            val took = o.optJSONObject("took")?.let { Took(if (it.isNull("start")) null else it.getInt("start"), it.getInt("steps")) }
            return SlotResult(o.getString("status"), answers, values = values, took = took)
        }

        fun results(o: JSONObject): Map<String, Map<String, SlotResult>> =
            o.keys().asSequence().toList().associateWith { d -> o.getJSONObject(d).let { day -> day.keys().asSequence().toList().associateWith { slot(day.getJSONObject(it)) } } }
    }

    @Test fun stats() {
        val s = v.getJSONObject("stats")
        val questions = list(s.getJSONArray("questions")).map { question(it) }
        val results = results(s.getJSONObject("results"))
        val days = strings(s.getJSONArray("days"))
        val c = Checkin("c1", "Test", steps = listOf(StepConfig("s1", Steps.QUESTIONS, questions = questions)))
        assertEquals(questions, c.questions)
        list(s.getJSONArray("marks")).forEach {
            val q = questions.first { q -> q.id == it.getString("question") }
            assertEquals(it.toString(), Mark.valueOf(it.getString("mark")), Stats.dayMark(q, results.getValue(it.getString("day"))))
        }
        list(s.getJSONArray("onTrack")).forEach {
            assertEquals(it.toString(), it.getBoolean("onTrack"), Stats.onTrack(c, results.getValue(it.getString("day"))))
        }
        assertEquals(strings(s.getJSONArray("logged")).map { results.getValue(it) }, Stats.logged(c, results, days))
        list(s.getJSONArray("scores")).forEach {
            val who = if (it.has("questions")) Checkin("c2", "None") else c
            val want = if (it.isNull("score")) null else it.getDouble("score")
            assertEquals(it.toString(), want, Score.of(who, results, strings(it.getJSONArray("days"))))
        }
        val timing = list(s.getJSONArray("timing")).map { Timing.Day(it.getString("day"), if (it.isNull("start")) null else it.getInt("start"), it.getInt("steps")) }
        assertEquals(timing, Timing.days(results, days))
        list(s.getJSONArray("medians")).forEach {
            val values = it.getJSONArray("values").let { a -> (0 until a.length()).map { i -> a.getInt(i) } }
            assertEquals(it.toString(), if (it.isNull("median")) null else it.getInt("median"), Timing.median(values))
        }
        list(s.getJSONArray("averages")).forEach {
            val scores = it.getJSONArray("scores").let { a -> (0 until a.length()).map { i -> if (a.isNull(i)) null else a.getDouble(i) } }
            assertEquals(it.toString(), if (it.isNull("average")) null else it.getDouble("average"), Score.average(scores))
        }
    }

    @Test fun grouping() {
        val g = v.getJSONObject("grouping")
        val items = list(g.getJSONArray("items"))
        val checkins = items.map { Checkin(it.getString("id"), it.getString("name"), category = it.getString("category")) }
        val next = items.associate { it.getString("id") to (if (it.isNull("next")) null else it.getLong("next")) }
        val score = items.associate { it.getString("id") to (if (it.isNull("score")) null else it.getDouble("score")) }
        list(g.getJSONArray("sorts")).forEach {
            val got = Grouping.sort(checkins, it.getString("how"), { c -> next[c.id] }, { c -> score[c.id] }).map { c -> c.id }
            assertEquals(it.toString(), strings(it.getJSONArray("ids")), got)
        }
        list(g.getJSONArray("byCategory")).forEach {
            val want = list(it.getJSONArray("groups")).map { gr -> gr.getString("name") to strings(gr.getJSONArray("items")) }
            val got = Grouping.byCategory(checkins, strings(it.getJSONArray("order"))).map { (n, cs) -> n to cs.map { c -> c.id } }
            assertEquals(it.toString(), want, got)
        }
        assertEquals(strings(g.getJSONArray("categories")), Grouping.categories(checkins))
        list(g.getJSONArray("keys")).forEach { assertEquals(it.toString(), it.getString("key"), Grouping.key(it.getString("category"))) }
        list(g.getJSONArray("moveGroup")).forEach {
            assertEquals(it.toString(), strings(it.getJSONArray("keys")), Grouping.moveGroup(strings(it.getJSONArray("shown")), it.getInt("from"), it.getInt("to")))
        }
        list(g.getJSONArray("reorderWithin")).forEach {
            assertEquals(it.toString(), strings(it.getJSONArray("order")),
                Grouping.reorderWithin(strings(it.getJSONArray("all")), strings(it.getJSONArray("group")), it.getInt("from"), it.getInt("to")))
        }
        list(g.getJSONArray("allFolded")).forEach {
            assertEquals(it.toString(), it.getBoolean("all"), Grouping.allFolded(strings(it.getJSONArray("groups")).toSet(), strings(it.getJSONArray("folded")).toSet()))
        }
        list(g.getJSONArray("compare")).forEach {
            assertEquals(it.toString(), it.getInt("sign"), Integer.signum(String.CASE_INSENSITIVE_ORDER.compare(it.getString("a"), it.getString("b"))))
        }
    }

    @Test fun runs() {
        val cfg = v.getJSONObject("config")
        val d0 = RunDetector()
        assertEquals(RunDetector.Config(cfg.getInt("runCadence"), cfg.getLong("windowMs"), cfg.getLong("startAfterMs"), cfg.getLong("endAfterMs")), d0.config)
        list(v.getJSONArray("runs")).forEach { run ->
            val d = RunDetector()
            val events = mutableListOf<Pair<Int, RunDetector.Event>>()
            var last = 0L
            list(run.getJSONArray("inputs")).forEachIndexed { i, input ->
                val e = if (input.has("steps")) input.getJSONArray("steps").let { s -> last = s.getLong(0); d.steps(s.getLong(0), s.getLong(1)) }
                else input.getLong("tick").let { t -> last = t; d.tick(t) }
                if (e != null) events += i to e
            }
            val want = list(run.getJSONArray("events")).map {
                val e = it.getJSONObject("event")
                it.getInt("after") to (if (e.getString("kind") == "started") RunDetector.Event.Started(e.getLong("at"))
                else RunDetector.Event.Finished(e.getLong("startedAt"), e.getLong("endedAt")))
            }
            assertEquals(run.getString("about"), want, events)
            assertEquals(run.getString("about"), RunDetector.State.fromJson(run.getJSONObject("final")), d.state)
            assertEquals(run.getString("about"), run.getDouble("cadence"), d.cadence(last), 0.0)
        }
    }

    @Test fun runStateRoundTrips() {
        val s = RunDetector.State(listOf(1L to 2L, 3L to 4L), true, 5L, 6L, 7L)
        assertEquals(s, RunDetector.State.fromJson(JSONObject(s.toJson().toString())))
        assertEquals(RunDetector.State(), RunDetector.State.fromJson(RunDetector.State().toJson()))
    }
}
