package io.github.twelvetall.jx

import org.json.JSONObject

enum class RunMode { DEFAULT, SAFETY, COROUTINES, ISOLATED }

private val entry = Regex("""[\p{L}_$][\p{L}\p{N}_$]*""")

data class RunOptions(
    val terminal: Boolean = false,
    val mode: RunMode = RunMode.DEFAULT,
    val entries: String = "",
    val workers: String = "2",
    val stats: Boolean = false
) {
    val tasks get() = mode == RunMode.COROUTINES || mode == RunMode.ISOLATED

    fun command(file: String, args: String): List<String> = buildList {
        if (terminal) add("__pty")
        add("run")
        add(file)
        if (tasks) {
            require(args.isBlank())
            if (mode == RunMode.ISOLATED) {
                val n = workers.toIntOrNull()
                require(n != null && n in 1..32)
                add("--isolated=$n")
                if (stats) add("--task-stats")
            } else add("--coroutines")
            val names = entries.trim().split(Regex("\\s+"))
            require(names.size in 1..1024 && names.all(entry::matches))
            addAll(names)
        } else {
            if (mode == RunMode.SAFETY) add("--check-safety")
            if (args.isNotBlank()) {
                add("--")
                addAll(parseArguments(args))
            }
        }
    }

    fun encode() = JSONObject().put("terminal", terminal).put("mode", mode.name)
        .put("entries", entries).put("workers", workers).put("stats", stats).toString()

    companion object {
        fun decode(value: String?) = if (value == null) RunOptions() else with(JSONObject(value)) {
            RunOptions(getBoolean("terminal"), RunMode.valueOf(getString("mode")),
                getString("entries"), getString("workers"), getBoolean("stats"))
        }
    }
}
