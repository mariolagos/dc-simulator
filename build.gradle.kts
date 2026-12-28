plugins {
    java
    application
}

group = "org.supply"
version = "1.0-SNAPSHOT"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

repositories {
    mavenCentral()
}

dependencies {
    // ===== Core =====
    implementation("com.typesafe:config:1.4.3")
    implementation("org.apache.commons:commons-math3:3.6.1")

    // ===== Excel (POI) =====
    implementation("org.apache.poi:poi-ooxml:5.2.5")
    runtimeOnly("org.apache.logging.log4j:log4j-core:2.23.1")

    // ===== Akka Typed =====
    implementation("com.typesafe.akka:akka-actor-typed_2.13:2.8.5")

    // ===== CSV / CLI =====
    implementation("com.opencsv:opencsv:5.9")
    implementation("info.picocli:picocli:4.7.6")
    implementation("org.apache.commons:commons-csv:1.10.0")

    // ===== Test (JUnit 4) =====
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.hamcrest:hamcrest:2.2")

    testImplementation("org.mockito:mockito-core:5.12.0")
}

application {
    // Default program (used by `gradlew run`)
    mainClass.set("org.supply.app.DcExporter")
}

tasks.test {
    useJUnit() // JUnit 4
}

//
// ===== Existing run tasks =====
//

tasks.register<JavaExec>("runPivot") {
    group = "application"
    description = "Run PivotToCsvExporter"
    mainClass.set("org.supply.app.PivotToCsvExporter")
    classpath = sourceSets.main.get().runtimeClasspath
    jvmArgs("-Dfile.encoding=UTF-8")
}

tasks.register<JavaExec>("runDcSim") {
    group = "application"
    description = "Run DcSimApp"
    mainClass.set("org.dcsim.DcSimApp")
    classpath = sourceSets.main.get().runtimeClasspath
    jvmArgs("-Dfile.encoding=UTF-8")
}

val studyWorkingDir =
    providers.gradleProperty("workingDir")
        .orElse(project.projectDir.absolutePath)

tasks.register<JavaExec>("dcExporter") {
    group = "application"
    description = "Run DcExporter"
    mainClass.set("org.supply.app.DcExporter")
    classpath = sourceSets.main.get().runtimeClasspath

    workingDir(studyWorkingDir.get())

    providers.gradleProperty("args").orNull
        ?.takeIf { it.isNotBlank() }
        ?.let { raw -> args(raw.split(Regex("\\s+"))) }
}

tasks.register<JavaExec>("dcCheck") {
    group = "verification"
    description = "Check study input and print electrical route topology without solving"
    mainClass.set("org.supply.app.DcCheck")
    classpath = sourceSets.main.get().runtimeClasspath
    workingDir(studyWorkingDir.get())

    val confFile = providers.gradleProperty("confFile").orNull
    if (!confFile.isNullOrBlank()) {
        args(confFile)
    } else {
        providers.gradleProperty("args").orNull
            ?.takeIf { it.isNotBlank() }
            ?.let { raw -> args(raw.split(Regex("\\s+"))) }
    }
    providers.gradleProperty("routeId").orNull
        ?.takeIf { it.isNotBlank() }
        ?.let { args("--route", it) }

    jvmArgs(
        "-Dfile.encoding=UTF-8"
    )
}

tasks.register<JavaExec>("dcSolver") {
    group = "application"
    description = "Run DcSolver"
    mainClass.set("org.supply.app.DcSolver")
    classpath = sourceSets.main.get().runtimeClasspath

    workingDir(studyWorkingDir.get())

    providers.gradleProperty("args").orNull
        ?.takeIf { it.isNotBlank() }
        ?.let { raw -> args(raw.split(Regex("\\s+"))) }

    jvmArgs("-Dfile.encoding=UTF-8")
}

tasks.register<JavaExec>("dcReporter") {
    group = "application"
    description = "Run DcReporter"
    mainClass.set("org.supply.app.DcReporter")
    classpath = sourceSets.main.get().runtimeClasspath

    workingDir(studyWorkingDir.get())

    providers.gradleProperty("args").orNull
        ?.takeIf { it.isNotBlank() }
        ?.let { raw -> args(raw.split(Regex("\\s+"))) }

    jvmArgs("-Dfile.encoding=UTF-8")
}

tasks.named("dcSolver") {
    mustRunAfter("dcExporter")
}

tasks.named("dcReporter") {
    mustRunAfter("dcSolver")
}

tasks.register("dcStudy") {
    group = "application"
    description = "Run DcExporter -> DcSolver -> DcReporter"

    dependsOn(
        "dcExporter",
        "dcSolver",
        "dcReporter"
    )
}

tasks.register("dcStudyGt") {
    group = "application"
    description = "Run dcStudy and generate the graphical timetable SVG"
    dependsOn("dcStudy")

    val configFile = providers.gradleProperty("args")
    val configuredStudyId = providers.gradleProperty("studyId")
    val splotProjectDir = providers.gradleProperty("splotProjectDir")
        .orElse(providers.environmentVariable("SPLOT_PROJECT_DIR"))

    doLast {
        if (!configFile.isPresent) {
            throw GradleException("dcStudyGt requires -Pargs=<study.conf>")
        }
        if (!splotProjectDir.isPresent) {
            throw GradleException(
                "dcStudyGt requires -PsplotProjectDir=<allProjects> " +
                        "or environment variable SPLOT_PROJECT_DIR"
            )
        }

        val configuration = file(configFile.get())
        val studyId = configuredStudyId.orNull
            ?: Regex(
                """(?s)\bstudy\s*\{.*?\bid\s*=\s*\"([^\"]+)\""""
            ).find(configuration.readText())?.groupValues?.get(1)
            ?: throw GradleException(
                "Cannot read study.id from $configuration; " +
                        "use -PstudyId=<id> when study is defined in an include"
            )
        val resultsDirectory = file(studyWorkingDir.get())
            .resolve("dc")
            .resolve(studyId)
            .resolve("results")
        val outputDirectory = resultsDirectory
        val studyInfo = outputDirectory.resolve("${studyId}_study_info.txt")
        val studyProperties = if (studyInfo.isFile)
            studyInfo.readLines(Charsets.UTF_8)
                .mapNotNull { line ->
                    val separator = line.indexOf(':')
                    if (separator < 0) null
                    else line.substring(0, separator).trim() to
                            line.substring(separator + 1).trim()
                }.toMap()
        else emptyMap()

        val studyName = studyProperties["Name"] ?: studyId
        val studyDescription = studyProperties["Description"] ?: ""
        val manifest = outputDirectory.resolve("${studyId}_graphical_timetables.txt")
        val stems = if (manifest.isFile)
            manifest.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
        else
            listOf("${studyId}_graphical_timetable")
        if (stems.isEmpty()) throw GradleException("No graphical timetables listed in $manifest")
        val splotDirectory = file(splotProjectDir.get())
        val windows = System.getProperty("os.name").lowercase().contains("windows")
        val wrapper = splotDirectory.resolve(if (windows) "gradlew.bat" else "gradlew")
        if (!wrapper.isFile) throw GradleException("SPlot Gradle wrapper not found: $wrapper")
        for (stem in stems) {
            if (!stem.matches(Regex("[\\p{L}\\p{N}_-]+"))) {
                throw GradleException("Invalid graphical timetable filename: $stem")
            }

            val timetableInput = outputDirectory.resolve("$stem.csv")
            val markerInput = outputDirectory.resolve("${stem}_markers.csv")
            val svgOutput = outputDirectory.resolve("$stem.svg")
            if (!timetableInput.isFile || !markerInput.isFile) {
                throw GradleException("Graphical timetable input or markers missing for $stem")
            }
            val routeId = stem.removeSuffix("_graphical_timetable")
                .removePrefix("${studyId}_")

            val title = if (routeId == studyId) studyName
            else "$studyName — $routeId"
            val splotArguments = listOf(
                wrapper.absolutePath, ":tools:splot:splotCsv",
                "-Pinput=${timetableInput.absolutePath}",
                "-Pmarkers=${markerInput.absolutePath}",
                "-Poutput=${svgOutput.absolutePath}",
                "-Ptitle=$title",
                "-Psubtitle=$studyDescription"
            )
            project.exec {
                workingDir(splotDirectory)
                if (windows) commandLine(listOf("cmd", "/c") + splotArguments)
                else commandLine(splotArguments)
            }
        }
    }
}

tasks.register("dcCheckGt") {
    group = "verification"
    description = "Check study input and generate the planned graphical timetable SVG"
    dependsOn("dcCheck")

    val configFile = providers.gradleProperty("confFile")
        .orElse(providers.gradleProperty("args"))
    val configuredStudyId = providers.gradleProperty("studyId")
    val splotProjectDir = providers.gradleProperty("splotProjectDir")
        .orElse(providers.environmentVariable("SPLOT_PROJECT_DIR"))

    doLast {
        if (!configFile.isPresent) {
            throw GradleException("dcCheckGt requires -PconfFile=<study.conf>")
        }
        if (!splotProjectDir.isPresent) {
            throw GradleException(
                "dcCheckGt requires -PsplotProjectDir=<allProjects> " +
                        "or environment variable SPLOT_PROJECT_DIR"
            )
        }

        val configuration = file(configFile.get())
        val studyId = configuredStudyId.orNull
            ?: Regex(
                """(?s)\bstudy\s*\{.*?\bid\s*=\s*\"([^\"]+)\""""
            ).find(configuration.readText())?.groupValues?.get(1)
            ?: throw GradleException(
                "Cannot read study.id from $configuration; " +
                        "use -PstudyId=<id> when study is defined in an include"
            )
        val checkDirectory = file(studyWorkingDir.get())
            .resolve("dc")
            .resolve(studyId)
            .resolve("checks")
        val outputDirectory = checkDirectory
        val manifest = outputDirectory.resolve("${studyId}_graphical_timetables.txt")
        val stems = if (manifest.isFile)
            manifest.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
        else
            listOf("${studyId}_graphical_timetable")
        if (stems.isEmpty()) throw GradleException("No graphical timetables listed in $manifest")
        val splotDirectory = file(splotProjectDir.get())
        val windows = System.getProperty("os.name").lowercase().contains("windows")
        val wrapper = splotDirectory.resolve(if (windows) "gradlew.bat" else "gradlew")
        if (!wrapper.isFile) throw GradleException("SPlot Gradle wrapper not found: $wrapper")
        for (stem in stems) {
            if (!stem.matches(Regex("[\\p{L}\\p{N}_-]+"))) {
                throw GradleException("Invalid graphical timetable filename: $stem")
            }
            val timetableInput = outputDirectory.resolve("$stem.csv")
            val markerInput = outputDirectory.resolve("${stem}_markers.csv")
            val svgOutput = outputDirectory.resolve("$stem.svg")
            if (!timetableInput.isFile || !markerInput.isFile) {
                throw GradleException("Graphical timetable input or markers missing for $stem")
            }
            val splotArguments = listOf(
                wrapper.absolutePath, ":tools:splot:splotCsv",
                "-Pinput=${timetableInput.absolutePath}",
                "-Pmarkers=${markerInput.absolutePath}",
                "-Poutput=${svgOutput.absolutePath}",
                "-Ptitle=" + stem.removeSuffix("_graphical_timetable") + " - input check",
                "-Psubtitle="
            )
            project.exec {
                workingDir(splotDirectory)
                environment("SPLOT_TIMETABLE_ROTATION_COLORS", "true")
                if (manifest.isFile) environment("SPLOT_TIMETABLE_MANIFEST", manifest.absolutePath)
                if (windows) commandLine(listOf("cmd", "/c") + splotArguments)
                else commandLine(splotArguments)
            }
        }
    }
}

//
// ===== NEW: Track Debug =====
//

tasks.register<JavaExec>("trackDebug") {
    group = "application"
    description = "Run TrackDebugMain for simplified track debugging"

    mainClass.set("org.supply.app.TrackDebugMain")
    classpath = sourceSets.main.get().runtimeClasspath

    val confFile = providers.gradleProperty("confFile").orNull
    val coordinate = providers.gradleProperty("coordinate").orNull

    if (!confFile.isNullOrBlank()) {
        args(confFile)
    }

    if (!coordinate.isNullOrBlank()) {
        args(coordinate)
    }

    jvmArgs("-Dfile.encoding=UTF-8")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

sourceSets {
    create("trackTest") {
        java {
            srcDir("src/test/java")
            include("org/supply/track/**")
        }

        compileClasspath += sourceSets["main"].output + configurations["testCompileClasspath"]
        runtimeClasspath += output + compileClasspath + configurations["testRuntimeClasspath"]
    }
}

configurations.named("trackTestImplementation") {
    extendsFrom(configurations["testImplementation"])
}

configurations.named("trackTestRuntimeOnly") {
    extendsFrom(configurations["testRuntimeOnly"])
}

tasks.register<Test>("trackTest") {
    description = "Run only track-related tests"
    group = "verification"

    testClassesDirs = sourceSets["trackTest"].output.classesDirs
    classpath = sourceSets["trackTest"].runtimeClasspath

    useJUnit()
}

tasks.register<JavaExec>("trackExport") {
    group = "application"
    description = "Export track CSVs without loading grid model"

    mainClass.set("org.supply.app.TrackExporterMain")
    classpath = sourceSets.main.get().runtimeClasspath

    val confFile = providers.gradleProperty("confFile").orNull
    val outputDir = providers.gradleProperty("outputDir").orNull

    if (!confFile.isNullOrBlank()) {
        args(confFile)
    }

    if (!outputDir.isNullOrBlank()) {
        args(outputDir)
    }

    jvmArgs("-Dfile.encoding=UTF-8")
}

// Separate branch-description preparation; existing study tasks are unchanged.
tasks.register<JavaExec>("gridPreprocess") {
    group = "application"
    description = "Generate an editable grid_objects.conf from branch definitions"
    mainClass.set("org.supply.app.GridPreprocessor")
    classpath = sourceSets.main.get().runtimeClasspath
    workingDir(studyWorkingDir.get())
    doFirst {
        val input = providers.gradleProperty("input").orNull
            ?: throw GradleException("gridPreprocess requires -Pinput=<branches.conf>")
        val output = providers.gradleProperty("output").orNull
            ?: throw GradleException("gridPreprocess requires -Poutput=<grid_objects.conf>")
        args(input, output)
        if (providers.gradleProperty("overwrite").orNull == "true") args("--overwrite")
    }
    jvmArgs("-Dfile.encoding=UTF-8")
}


tasks.register<JavaExec>("trafficPreprocess") {

    group = "application"

    description = "Generate traffic templates from Excel and BA files"

    mainClass.set("org.supply.app.TrafficPreprocessor")

    classpath = sourceSets.main.get().runtimeClasspath

    workingDir(studyWorkingDir.get())

    doFirst {

        val input = providers.gradleProperty("input").orNull
            ?: throw GradleException(
                "trafficPreprocess requires -Pinput=<traffic_input.xlsx>"
            )

        val trafficConf = providers.gradleProperty("trafficConf").orNull
            ?: throw GradleException(
                "trafficPreprocess requires -PtrafficConf=<traffic.conf>"
            )

        val output = providers.gradleProperty("output").orNull
            ?: throw GradleException(
                "trafficPreprocess requires -Poutput=<traffic_generated.conf>"
            )

        args(input, trafficConf, output)

        when (providers.gradleProperty("mode").orNull ?: "CHAINED") {

            "CHAINED" -> Unit

            "SPLIT" -> args("--split")

            else -> throw GradleException(
                "trafficPreprocess mode must be CHAINED or SPLIT"
            )
        }

        if (providers.gradleProperty("overwrite").orNull == "true") {
            args("--overwrite")
        }
    }

    jvmArgs("-Dfile.encoding=UTF-8")
}


// Standalone trackdata validation; no study configuration or grid is loaded.
tasks.register<JavaExec>("trackdataCheck") {
    group = "verification"
    description = "Check an Excel trackdata workbook without an electrical grid"
    mainClass.set("org.supply.app.TrackdataCheck")
    classpath = sourceSets.main.get().runtimeClasspath
    doFirst {
        val input = providers.gradleProperty("input").orNull
            ?: throw GradleException("trackdataCheck requires -Pinput=<trackdata.xlsx>")
        args(input)
        providers.gradleProperty("output").orNull?.let { args("--output", it) }
        providers.gradleProperty("review").orNull?.let { args("--review", it) }
        providers.gradleProperty("sheets").orNull?.split(',')?.map { it.trim() }
            ?.filter { it.isNotEmpty() }?.forEach { args("--sheet", it) }
    }
    jvmArgs("-Dfile.encoding=UTF-8")
}

tasks.register<JavaExec>("dcPeriodicity") {
    group = "dc"
    description = "Analyze periodicity in DC substation power"

    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("org.supply.report.PeriodicityAnalysis")
}

tasks.register<JavaExec>("dcGlobalInstallation") {
    group = "dc"
    description = "Generate global installation statistics"

    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("org.supply.report.SubstationGlobal")

    val studyId = providers.gradleProperty("studyId")
    val calcType = providers.gradleProperty("calcType")
    val input = providers.gradleProperty("input")
    val output = providers.gradleProperty("output")

    doFirst {
        args(
            input.get(),
            output.get(),
            studyId.get(),
            calcType.get()
        )
    }
}

tasks.register<JavaExec>("dcGlobalTrain") {
    group = "dc"
    description = "Generate Global Train report"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("org.supply.report.TrainGlobal")

    doFirst {
        args(
            providers.gradleProperty("conf").get(),
            providers.gradleProperty("results").get(),
            providers.gradleProperty("output").get(),
            providers.gradleProperty("studyId").get(),
            providers.gradleProperty("calcType").get(),
            providers.gradleProperty("trains").get()
        )
    }
}

tasks.register<JavaExec>("systemGlobal") {
    group = "application"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("org.supply.report.SystemGlobal")
}

tasks.register<JavaExec>("lineGlobal") {
    group = "application"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("org.supply.report.LineGlobal")
}

tasks.register<JavaExec>("dcTrainLegGlobal") {
    group = "application"
    mainClass.set("org.supply.report.TrainLegGlobal")
    classpath = sourceSets.main.get().runtimeClasspath
}