// Shared publishing setup: repo.isycat.com (public) and repo.isycat.com/private, both authenticated with
// ISYCAT_REPO_MASTER_TOKEN as a bearer header.
apply(plugin = "maven-publish")

group = "com.isycat.kotl"
version = providers.gradleProperty("publishVersion").orElse("0.1.0-SNAPSHOT").get()

configure<PublishingExtension> {
    repositories {
        fun isycat(id: String, address: String) = maven {
            name = id
            url = uri(address)
            credentials(HttpHeaderCredentials::class) {
                name = "Authorization"
                value = "Bearer " + (System.getenv("ISYCAT_REPO_MASTER_TOKEN") ?: "")
            }
            authentication { create<HttpHeaderAuthentication>("header") }
        }
        isycat("Isycat", "https://repo.isycat.com")
        isycat("IsycatPrivate", "https://repo.isycat.com/private")
    }
    publications.withType<MavenPublication>().configureEach {
        pom {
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
