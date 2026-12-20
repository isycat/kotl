package app

import sensor.countAbove

fun main() {
    val samples = IntArray(64)
    while (true) {
        for (i in 0 until samples.size) samples[i] = readAdc()
        writeLed(countAbove(samples, 2048) >= 4)
    }
}
