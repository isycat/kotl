package sensor

fun countAbove(samples: IntArray, threshold: Int): Int =
    samples.asSequence().filter { it > threshold }.take(8).count()

fun dumpToDisk(file: java.io.File) {
    file.writeText("x")
}
