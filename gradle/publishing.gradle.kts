// Shared publishing setup: repo.isycat.com (public) and repo.isycat.com/private, both authenticated with
// ISYCAT_REPO_MASTER_TOKEN as a bearer header.
apply(plugin = "maven-publish")

group = "com.isycat.kotl"
version = providers.gradleProperty("publishVersion").orElse("0.1.0-SNAPSHOT").get()

// Enable -sources.jar and default MavenPublication for pure JVM modules (KMP and java-gradle-plugin register their own).
plugins.withId("org.jetbrains.kotlin.jvm") {
    configure<JavaPluginExtension> {
        withSourcesJar()
    }
    if (!plugins.hasPlugin("java-gradle-plugin")) {
        configure<PublishingExtension> {
            publications {
                if (findByName("mavenJava") == null) {
                    create<MavenPublication>("mavenJava") {
                        from(components["java"])
                    }
                }
            }
        }
    }
}

val isPublishingBuild = gradle.startParameter.taskNames.any { it.contains("publish", ignoreCase = true) }
val pomNameProvider = providers.gradleProperty("artifact-name").orElse("Kotl (${project.name})")
val pomDescriptionProvider = providers.gradleProperty("artifact-description")
    .orElse(provider { project.description?.takeIf { it.isNotBlank() } ?: "Kotl ${project.name} module" })

configure<PublishingExtension> {
    repositories {
        val publishToken = if (isPublishingBuild) {
            providers.environmentVariable("ISYCAT_REPO_MASTER_TOKEN").orElse("").get()
        } else {
            null
        }
        fun isycat(id: String, address: String) = maven {
            name = id
            url = uri(address)
            if (publishToken != null) {
                credentials(HttpHeaderCredentials::class) {
                    name = "Authorization"
                    value = "Bearer $publishToken"
                }
                authentication { create<HttpHeaderAuthentication>("header") }
            }
        }
        isycat("Isycat", "https://repo.isycat.com")
        isycat("IsycatPrivate", "https://repo.isycat.com/private")
    }
    publications.withType<MavenPublication>().configureEach {
        val isPluginMarker = name == "kotlPluginMarkerMaven"
        pom {
            if (!isPluginMarker) {
                name.set(pomNameProvider)
                description.set(pomDescriptionProvider)
            }
            url.set("https://github.com/isycat/kotl")
            licenses {
                license {
                    name.set("MIT License")
                    url.set("https://opensource.org/licenses/MIT")
                }
            }
            developers {
                developer {
                    id.set("isycat")
                    name.set("isycat")
                }
            }
            scm {
                url.set("https://github.com/isycat/kotl")
                connection.set("scm:git:https://github.com/isycat/kotl.git")
                developerConnection.set("scm:git:ssh://git@github.com/isycat/kotl.git")
            }
        }
    }
}
