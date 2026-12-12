package com.sammykins.player.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.ExternalModuleDependency
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction

/**
 * Libraries that exactly one module may depend on, by Maven group. The owner must declare them
 * with `implementation`, so they never leak onto another module's compile classpath.
 */
private val ownedGroups =
    mapOf(
        "androidx.tv" to ":core:designsystem",
        "androidx.compose.material3" to ":core:designsystem",
        "com.materialkolor" to ":core:designsystem",
        "dev.chrisbanes.haze" to ":core:designsystem",
        "androidx.media3" to ":core:playback",
        "io.github.anilbeesetti" to ":core:playback",
    )

/** One declared dependency: the configuration it is on and either `:project:path` or `group:name`. */
private data class Declared(
    val configuration: String,
    val target: String,
)

private fun violations(
    module: String,
    declared: List<Declared>,
): List<String> =
    declared.mapNotNull { (configuration, target) ->
        val project = target.startsWith(":")
        val owner = if (project) null else ownedGroups[target.substringBefore(':')]
        when {
            // AGP adds dependencies from a module's test variants back to the module itself.
            project && target == module -> {
                null
            }

            project && module.startsWith(":feature:") && target.startsWith(":feature:") -> {
                "$target: a feature never depends on another feature; :app wires navigation between them"
            }

            project && module.startsWith(":core:") && !target.startsWith(":core:") -> {
                "$target: core modules depend only on other core modules"
            }

            project && module == ":core:model" -> {
                "$target: :core:model depends on no other module"
            }

            owner != null && owner != module -> {
                "$target: only $owner may depend on this library"
            }

            owner != null && configuration.contains("api", ignoreCase = true) -> {
                "$target: declare it with implementation so it stays inside $module"
            }

            else -> {
                null
            }
        }
    }

@CacheableTask
abstract class CheckModuleBoundaries : DefaultTask() {
    @get:Input abstract val modulePath: Property<String>

    /** Entries of the form `configuration -> target`. */
    @get:Input abstract val dependencies: ListProperty<String>

    @get:OutputFile abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val declared =
            dependencies.get().map {
                val (configuration, target) = it.split(" -> ")
                Declared(configuration, target)
            }
        val problems = violations(modulePath.get(), declared)
        if (problems.isNotEmpty()) {
            throw GradleException(
                "Module boundary violations in ${modulePath.get()}:\n" +
                    problems.joinToString("\n") { "  - $it" },
            )
        }
        report.get().asFile.writeText("ok\n")
    }
}

internal fun Project.registerModuleBoundaryCheck() {
    val module = path
    val task =
        tasks.register("checkModuleBoundaries", CheckModuleBoundaries::class.java) {
            group = "verification"
            description = "Fails when this module depends on something the module rules forbid."
            modulePath.set(module)
            report.set(layout.buildDirectory.file("reports/module-boundaries.txt"))
        }
    afterEvaluate {
        val declared =
            configurations.flatMap { configuration ->
                configuration.dependencies.mapNotNull { dependency ->
                    val target =
                        when (dependency) {
                            is ProjectDependency -> dependency.path
                            is ExternalModuleDependency -> "${dependency.group}:${dependency.name}"
                            else -> null
                        }
                    // AGP lists a module on some of its own configurations; that is not a dependency.
                    target?.takeIf { it != module }?.let { "${configuration.name} -> $it" }
                }
            }
        task.configure { dependencies.set(declared.distinct().sorted()) }
    }
}
