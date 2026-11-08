// Reads the standard library's declarations with the interpreter's own parser and writes the delegations that
// implement them (run by :stdlib's generateStdlib).
plugins {
    kotlin("jvm")
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":interpreter"))
}
