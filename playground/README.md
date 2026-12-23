# kotl playground

The page at https://dittocode.isy.cat: `hello.kotl` runs in the browser, and `Main.kt` is checked, completed and described
by the K2 compiler, in dittoCODE's embeddable editor.

It is a Gradle build of its own. kotl's build does not include it, it is published nowhere, and nothing of kotl depends on
it or on the editor. The editor, kotl and the toolkit come from https://repo.isycat.com, at the versions `build.gradle.kts` names.

    ../gradlew -p . jvmTest wasmJsBrowserDistribution k2Libraries
    python3 site.py build

`build/dist/wasmJs/productionExecutable` is the page alone, with the script and no compiler, as preview.isycat.com/kotl
holds it. `build/site` adds K2, and `site.py deploy` puts it on Firebase Hosting. CI's Playground workflow builds both.
