plugins {
    java
    `java-library`
}

repositories { mavenCentral() }

dependencies {
    // Paper and both proxies ship it.
    compileOnly("com.google.code.gson:gson:2.13.2")
    testImplementation("com.google.code.gson:gson:2.13.2")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// BungeeCord still runs on Java 17, so everything the proxy loads targets it.
tasks.withType<JavaCompile>().configureEach { options.release.set(17) }
