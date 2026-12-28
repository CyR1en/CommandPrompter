import com.diffplug.gradle.spotless.SpotlessExtension
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.testing.jacoco.plugins.JacocoPluginExtension
import org.gradle.testing.jacoco.plugins.JacocoTaskExtension
import org.gradle.testing.jacoco.tasks.JacocoReport

plugins {
    id("com.diffplug.spotless") version "7.0.2" apply false
}

allprojects {
    group = "dev.cyr1en"
    version = "3.4.0"
}

tasks.register("printVersion") {
    description = "Print the Gradle project version for release checks."
    doLast { println(project.version) }
}

subprojects {
    apply(plugin = "maven-publish")

    plugins.withId("java") {
        apply(plugin = "jacoco")
        configurations.configureEach {
            resolutionStrategy {
                force(
                    "net.bytebuddy:byte-buddy:1.18.8",
                    "net.bytebuddy:byte-buddy-agent:1.18.8",
                )
            }
        }
        configure<JavaPluginExtension> {
            toolchain.languageVersion.set(JavaLanguageVersion.of(25))
        }
        configure<JacocoPluginExtension> {
            toolVersion = "0.8.14"
        }
        tasks.withType<Test>().configureEach {
            useJUnitPlatform()
            extensions.configure<JacocoTaskExtension> {
                includes = listOf("dev.cyr1en.*")
            }
            testLogging {
                exceptionFormat = TestExceptionFormat.FULL
                showExceptions = true
                showCauses = true
                showStackTraces = true
            }
        }
        tasks.withType<JacocoReport>().configureEach {
            classDirectories.setFrom(
                project.extensions.getByType<SourceSetContainer>().named("main").map { it.output.classesDirs }
            )
            reports {
                xml.required.set(true)
                html.required.set(true)
            }
        }

        apply(plugin = "com.diffplug.spotless")
        configure<SpotlessExtension> {
            java {
                googleJavaFormat("1.27.0")
                removeUnusedImports()
                target("src/**/*.java")
            }
        }
        // Every module's clean closes the class loader of the formatter, which all modules share.
        tasks.named("spotlessJava") {
            mustRunAfter(rootProject.subprojects.map { "${it.path}:clean" })
        }
    }

    configure<PublishingExtension> {
        repositories {
            maven {
                name = "Kakuno"
                url = uri("https://repo.cyr1en.dev/snapshots")
                credentials {
                    username = System.getenv("KAKUNO_USER")
                    password = System.getenv("KAKUNO_TOKEN")
                }
            }
        }

        publications {
            create<MavenPublication>("mavenJava") {
                afterEvaluate {
                    if (project.name != "prompt-paper") {
                        if (components.findByName("java") != null) {
                            from(components["java"])
                        }
                    }
                }
            }
        }
    }
}
