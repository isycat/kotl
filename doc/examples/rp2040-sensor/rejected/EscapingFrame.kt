package app

class FrameHolder(var lastReport: String)

fun recordReading(holder: FrameHolder, sample: Int) {
    // Rejected by KOTL-XMM-004: formatted String lives in recordReading's temporary
    // frame buffer and cannot escape into caller-owned persistent holder.lastReport.
    holder.lastReport = "adc=$sample"
}

fun main() {
    val holder = FrameHolder("init")
    while (true) {
        val sample = readAdc()
        recordReading(holder, sample)
        writeLed(holder.lastReport.length > 0)
    }
}
