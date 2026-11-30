package nl.vintik.examspector.eval.calibration

import java.io.File
import kotlin.system.exitProcess

/**
 * Writes `split-v2.json` from the `examples-v2.json` on the classpath. Local and free: no model, no AWS.
 * Run with `./gradlew :software:eval:generateCalibrationSplitV2`; the task passes the target path as the only argument.
 *
 * It never overwrites an existing split: once a split has been used, moving an example would contaminate the held-out
 * side. Delete the file deliberately to regenerate it, then review the diff. Prints the content-free split report.
 */
fun main(args: Array<String>) {
    require(args.size == 1) { "usage: CriterionSplitGeneratorMain <path to split-v2.json>" }
    val target = File(args[0])
    if (target.exists()) {
        System.err.println("$target already exists: not overwritten. Delete it deliberately to regenerate, then review the diff.")
        exitProcess(1)
    }
    val set = CriterionCalibrationLoader.loadDefault()
    val file = CriterionSplitGenerator.generate(set).getOrElse {
        System.err.println("No split written: ${it.message}")
        exitProcess(1)
    }
    val text = CriterionSplitGenerator.toJson(file)
    val check = CriterionSplitLoader.parse(text, set)
    if (check.split == null) {
        System.err.println("No split written: the generated split does not validate: ${check.problems.joinToString { "${it.where}: ${it.message}" }}")
        exitProcess(1)
    }
    target.writeText(text)
    println("Wrote $target")
    println(check.split.report.render())
}
