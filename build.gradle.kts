plugins {
    java
    id("org.springframework.boot") version "4.2.0"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.airtribe.prism"
version = "0.0.1-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")
    implementation("com.microsoft.onnxruntime:onnxruntime:1.20.0")
    implementation("ai.djl.huggingface:tokenizers:0.31.1")
    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")

    testImplementation("org.springframework.boot:spring-boot-starter-actuator-test")
    testImplementation("org.springframework.boot:spring-boot-starter-validation-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-jdbc-test")
    testImplementation("io.zonky.test:embedded-postgres:2.1.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test> {
    useJUnitPlatform()
}

tasks.register("run") {
    group = "application"
    description = "Run the Prism gateway"
    dependsOn(tasks.named("bootRun"))
}

tasks.register<JavaExec>("localPostgres") {
    group = "application"
    description = "Start a local Postgres on port 5432 when Docker is unavailable"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.airtribe.prism.gateway.support.EmbeddedPostgresInitializer")
}

tasks.register<JavaExec>("routingEval") {
    group = "verification"
    description = "Score the auto router against the length-only baseline"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.airtribe.prism.gateway.routing.RoutingEval")
}

tasks.register<JavaExec>("cacheScores") {
    group = "verification"
    description = "Print semantic similarity for the smoke paraphrase pairs"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.airtribe.prism.gateway.cache.SimilarityReport")
}

tasks.register("mocks") {
    group = "application"
    description = "Start mock providers alpha:9001 and beta:9002"
    doLast {
        val script = layout.projectDirectory.file("src/main/resources/scripts/mock_provider.py").asFile
        val python = System.getenv("PYTHON") ?: "python"
        val alpha = ProcessBuilder(python, script.absolutePath, "--port", "9001", "--name", "alpha")
            .inheritIO()
            .start()
        val beta = ProcessBuilder(python, script.absolutePath, "--port", "9002", "--name", "beta")
            .inheritIO()
            .start()
        Runtime.getRuntime().addShutdownHook(Thread {
            alpha.destroy()
            beta.destroy()
        })
        while (alpha.isAlive || beta.isAlive) {
            Thread.sleep(500)
        }
    }
}
