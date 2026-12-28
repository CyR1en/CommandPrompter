plugins {
    java
    `java-library`
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    api(project(":prompt-network"))
    // Both proxies ship these two and expose them through their own API.
    compileOnly("com.google.code.gson:gson:2.13.2")
    compileOnly("org.yaml:snakeyaml:2.7")
    compileOnly("com.velocitypowered:velocity-api:4.4.1")
    compileOnly("net.md-5:bungeecord-api:1.21-R0.4")
    testImplementation("com.google.code.gson:gson:2.13.2")
    testImplementation("org.yaml:snakeyaml:2.7")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// The Velocity API is published for Java 25. Only the compile classpath needs to accept it.
configurations.compileClasspath {
    attributes.attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25)
}

tasks.withType<JavaCompile>().configureEach { options.release.set(17) }

tasks.processResources {
    val v = project.version.toString()
    inputs.property("version", v)
    filesMatching(listOf("velocity-plugin.json", "bungee.yml")) { expand("version" to v) }
}
