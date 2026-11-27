package nl.vintik.examspector.eval.calibration

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SplitTest {
    private val set = CalibrationLoader.loadDefault()
    private val result = SplitLoader.loadDefault(set)
    private val split = assertNotNull(result.split, "${result.problems}")

    @Test
    fun `shipped split loads with no problems and is disjoint and complete`() {
        assertEquals(emptyList(), result.problems)
        val tune = split.tuning.examples.map { it.id }.toSet()
        val held = split.report.ids(SplitName.HELD_OUT).toSet()
        assertEquals(emptySet(), tune intersect held)
        assertEquals(set.examples.map { it.id }.toSet(), tune + held)
        assertEquals(held.size, split.heldOut.size)
    }

    @Test
    fun `each split contains all three labels`() {
        SplitName.entries.forEach {
            assertEquals(CalibrationLabel.entries.toSet(), split.report.labelCounts(it).keys, "$it")
        }
    }

    @Test
    fun `planner is deterministic and reproduces the stored file`() {
        val a = SplitPlanner.plan(set.examples, SplitPlanner.DEFAULT_SEED, SplitPlanner.DEFAULT_FRACTION)
        val b = SplitPlanner.plan(set.examples.reversed(), SplitPlanner.DEFAULT_SEED, SplitPlanner.DEFAULT_FRACTION)
        assertEquals(a, b, "input order must not matter")
        val rows = split.report.rows.associate { it.id to it.split }
        assertEquals(a, rows.toSortedMap())
    }

    @Test
    fun `changing the seed or the fraction without regenerating the file is rejected`() {
        val file = storedFile()
        val reseeded = file.copy(seed = "another-seed")
        assertTrue(SplitValidator.validate(set.examples, reseeded).any { it.message.contains("differ from the documented seed") })
        val refraction = file.copy(heldOutFraction = 0.5)
        assertTrue(SplitValidator.validate(set.examples, refraction).any { it.message.contains("differ from the documented seed") })
    }

    @Test
    fun `moving an example by hand is rejected`() {
        val file = storedFile()
        val id = file.assignments.entries.first { it.value == SplitName.HELD_OUT }.key
        val moved = file.copy(assignments = file.assignments + (id to SplitName.CALIBRATION))
        assertTrue(SplitValidator.validate(set.examples, moved).any { it.message.contains("moved: [$id]") })
    }

    @Test
    fun `adding or removing an example is rejected`() {
        val file = storedFile()
        val extra = set.examples.first().copy(id = "CAL-099")
        val grown = SplitValidator.validate(set.examples + extra, file)
        assertTrue(grown.any { it.message.contains("no split assignment") })
        assertTrue(grown.any { it.message.contains("fingerprint") })
        val shrunk = SplitValidator.validate(set.examples.drop(1), file)
        assertTrue(shrunk.any { it.message.contains("unknown example") })
    }

    @Test
    fun `a split missing a label is rejected`() {
        val all = set.examples.associate { it.id to SplitName.CALIBRATION }
        val file = storedFile().copy(assignments = all)
        assertTrue(SplitValidator.validate(set.examples, file).any { it.where == "HELD_OUT" && it.message.contains("lacks labels") })
    }

    @Test
    fun `splitting does not mutate the examples or their labels`() {
        val reloaded = CalibrationLoader.loadDefault()
        assertEquals(set.examples, reloaded.examples)
        assertEquals(set.examples.toSet(), (split.tuning.examples + split.report.ids(SplitName.HELD_OUT).map { id -> set.examples.first { it.id == id } }).toSet())
    }

    @Test
    fun `held-out examples are readable only through one final measurement`() {
        val fresh = SplitLoader.loadDefault(set).split!!
        assertTrue(!fresh.heldOut.toString().contains("CAL-"))
        val ids = fresh.heldOut.measureOnce { list -> list.map { it.id } }
        assertEquals(fresh.report.ids(SplitName.HELD_OUT).sorted(), ids.sorted())
        assertFailsWith<IllegalStateException> { fresh.heldOut.measureOnce { it.size } }
    }

    @Test
    fun `tuning set holds no held-out example`() {
        val held = split.report.ids(SplitName.HELD_OUT).toSet()
        assertTrue(split.tuning.examples.none { it.id in held })
    }

    @Test
    fun `report counts unreviewed labels and flags single-example categories`() {
        assertEquals(set.examples.size, split.report.unreviewedLabels)
        assertEquals(
            split.report.unreviewedLabels,
            SplitName.entries.sumOf { split.report.unreviewedLabels(it) },
        )
        val singles = set.categoryCounts.filterValues { it == 1 }.keys.sorted()
        assertEquals(singles, split.report.singleExampleCategories)
        assertTrue(split.report.render().contains("unreviewedLabels(total)=${set.examples.size} of ${set.examples.size}"))
    }

    private fun storedFile(): SplitFile = SplitFile(
        schemaVersion = 1,
        note = "",
        algorithm = SplitPlanner.ALGORITHM,
        seed = split.report.seed,
        heldOutFraction = split.report.heldOutFraction,
        idFingerprint = SplitPlanner.fingerprint(set.examples.map { it.id }),
        assignments = split.report.rows.associate { it.id to it.split },
    )
}
