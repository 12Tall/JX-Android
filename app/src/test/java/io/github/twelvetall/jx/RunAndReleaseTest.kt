package io.github.twelvetall.jx

import org.junit.Assert.*
import org.junit.Test

class RunAndReleaseTest {
    @Test fun modes() {
        fun command(o: RunOptions, args: String = "") = o.command("m.jx", args)
        assertEquals(listOf("run", "m.jx"), command(RunOptions()))
        assertEquals(listOf("__pty", "run", "m.jx", "--check-safety", "--", "x y", "42"),
            command(RunOptions(true, RunMode.SAFETY), "'x y' 42"))
        val tasks = RunOptions(false, RunMode.COROUTINES, "a b")
        assertEquals(listOf("run", "m.jx", "--coroutines", "a", "b"), command(tasks))
        val pool = tasks.copy(mode = RunMode.ISOLATED, stats = true)
        assertEquals(pool, RunOptions.decode(pool.encode()))
        assertEquals(listOf("run", "m.jx", "--isolated=2", "--task-stats", "a", "b"), command(pool))
        for (o in listOf(tasks, pool)) {
            assertThrows(IllegalArgumentException::class.java) { command(o, "42") }
            for (bad in listOf("", "--", "a --task-stats", "a ".repeat(1025)))
                assertThrows(IllegalArgumentException::class.java) { command(o.copy(entries = bad)) }
        }
        for (bad in listOf("0", "33", "xx"))
            assertThrows(IllegalArgumentException::class.java) { command(pool.copy(workers = bad)) }
    }

    @Test fun tags() {
        assertTrue(compareTags("v0.10.0", "v0.9.0") > 0)
        assertEquals(0, compareTags("v00.3.01", "v0.3.1"))
        assertTrue(compareTags("v999999999999999999999999.0.0", "v10.0.0") > 0)
        val data = """[{"draft":true,"tag_name":"v8.0.0"},
            {"draft":false,"prerelease":true,"tag_name":"v0.10.0","html_url":"bad"},
            {"draft":false,"tag_name":"v0.9.0"}]"""
        val tag = newestTag(data.toByteArray())
        assertEquals("v0.10.0", tag)
        assertEquals("https://github.com/12Tall/JX-Android/releases/tag/v0.10.0", releasePage(tag!!))
        for (bad in listOf("v2", "v1.2.3-beta", "1.2.3", "v1.2.3/../", "v1.2.3?x", "v1.２.3")) {
            assertNull(newestTag("""[{"draft":false,"tag_name":"$bad"}]""".toByteArray()))
            assertThrows(IllegalArgumentException::class.java) { releasePage(bad) }
        }
    }

    @Test fun malformed() {
        for (bad in listOf("", "[", "[] true", "{}", "[{draft:false}]", "[1]", "[{},")) {
            assertThrows(Exception::class.java) { newestTag(bad.toByteArray()) }
        }
        assertThrows(IllegalArgumentException::class.java) { newestTag(ByteArray(1048577)) }
    }
}
