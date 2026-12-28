plugins {
    java
    `java-library`
}

java {
    // The rules of the API are in its Javadoc, which an IDE shows only if it has the sources.
    withSourcesJar()
}

repositories {
    mavenCentral()
}

dependencies {
    compileOnly("org.yaml:snakeyaml:2.0")
    testImplementation("org.yaml:snakeyaml:2.0")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
