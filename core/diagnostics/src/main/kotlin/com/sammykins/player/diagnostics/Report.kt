package com.sammykins.player.diagnostics

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

enum class DeviceKind(
    internal val label: String,
) {
    Tv("TV"),
    Touch("phone or tablet"),
}

/**
 * What a report says about the device: the model people can buy, never this unit. No serial
 * number, Android ID, device name, network name or address belongs here.
 */
class DeviceDetails(
    private val appVersion: String,
    private val appBuild: Long,
    private val manufacturer: String,
    private val model: String,
    private val android: String,
    private val sdk: Int,
    private val abi: String,
    private val kind: DeviceKind,
    private val displayWidth: Int,
    private val displayHeight: Int,
    private val refreshRate: Int,
) {
    internal fun lines() =
        listOf(
            "App: ${label(appVersion)} (build $appBuild)",
            "Device: ${label(manufacturer)} ${label(model)}, ${kind.label}",
            "Android: ${label(android)} (API $sdk), ${label(abi)}",
            "Display: ${displayWidth}x$displayHeight at $refreshRate Hz",
        )

    private companion object {
        val unsafe = Regex("[^A-Za-z0-9 ._()+-]")

        /** Model names have spaces and brackets, so they get a looser filter than [Safe] and a short length. */
        fun label(raw: String) =
            raw
                .replace(unsafe, "")
                .trim()
                .take(40)
                .ifEmpty { "unknown" }
    }
}

/** The plain text a person reads, then chooses to share. It fits in one GitHub issue comment. */
fun report(
    device: DeviceDetails,
    events: List<Event>,
): String {
    val head =
        buildString {
            appendLine("Shelfskip diagnostic report")
            device.lines().forEach(::appendLine)
        }
    val body = StringBuilder()
    var shown = 0
    for (event in events.asReversed()) {
        val line =
            buildString {
                append(time.format(Instant.ofEpochMilli(event.atMillis))).append("  ")
                append(event.area.name.lowercase()).append(' ').append(event.name.replace('-', ' '))
                event.values.forEach { (field, value) -> append("  ").append(field.key).append('=').append(value) }
                append('\n')
            }
        if (head.length + body.length + line.length > MAX_REPORT - 80) break
        body.append(line)
        shown += 1
    }
    val count = if (shown == 0) "Events: none recorded" else "Events: $shown, newest first, times in UTC\n"
    return "$head$count\n$body".trimEnd() + "\n"
}

/** GitHub accepts 65,536 characters in an issue or comment; this leaves room for the person's own words. */
const val MAX_REPORT = 60_000

private val time = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC)
