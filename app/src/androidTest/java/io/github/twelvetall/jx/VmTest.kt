package io.github.twelvetall.jx

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import java.io.DataInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class VmTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val jx = Jx(inst.targetContext)
    private val assets = inst.context.assets
    private val dir = File(inst.targetContext.cacheDir, "vm-${System.nanoTime()}").apply { mkdir() }

    @After fun cleanup() { dir.deleteRecursively() }

    private fun program(text: String): String {
        File(dir, "test.jx").writeText(text.trimIndent())
        return "test.jx"
    }

    private fun run(file: String, vararg flags: String, ok: Boolean = true, input: String = ""): String {
        val p = jx.start(dir, "run", file, *flags)
        val stdout = FutureTask { p.inputStream.bufferedReader().readText() }
        val stderr = FutureTask { p.errorStream.bufferedReader().readText() }
        Thread(stdout).start()
        Thread(stderr).start()
        try {
            p.outputStream.use { if (input.isNotEmpty()) it.write(input.toByteArray()) }
            assertTrue(file, p.awaitExit(20000))
            val result = stdout.get(3, TimeUnit.SECONDS) + stderr.get(3, TimeUnit.SECONDS)
            assertEquals("$file exit=${p.exitValue()} $result", ok, p.exitValue() == 0)
            return result.trim()
        } finally { if (p.isAlive) p.stopAndWait() }
    }

    @Test fun upstreamExamples() {
        fun copy(path: String) {
            val names = assets.list(path)!!
            if (names.isEmpty()) assets.open(path).use { File(dir, path).writeBytes(it.readBytes()) }
            else {
                File(dir, path).mkdirs()
                names.forEach { copy("$path/$it") }
            }
        }
        copy("examples")
        File(dir, "sample").writeText("[1,2,3]")
        val files = assets.list("examples")!!.filter { it.endsWith(".jx") } +
            listOf("modules/main.jx", "protobuf/main.jx")
        assertEquals(91, files.size)
        for (name in files) {
            val file = "examples/$name"
            when (name) {
                "file_lines.jx", "source_stats.jx" -> run(file, "--", "sample", "$name.txt")
                "json_mean.jx" -> run(file, "--", "[1,2,3]")
                "json_read.jx" -> run(file, "--", "sample")
                "async_bytes.jx" -> assertTrue(run(file, "--coroutines", "reader", "compute",
                    input = "A").contains("A\n65"))
                "coroutines.jx" -> assertTrue(run(file, "--coroutines", "producer", "consumer").endsWith("42"))
                "network.jx" -> assertEquals("computing\n42\ndone",
                    run(file, "--coroutines", "server", "client", "compute"))
                "isolated.jx" -> assertTrue(run(file, "--isolated=2", "--task-stats", "count", "count", "report")
                    .contains("workers=2 completed=3"))
                "industrial.jx" -> assertTrue(run(file).contains("snapshot.checked"))
                else -> run(file)
            }
        }
    }

    @Test fun processAndSafety() {
        val result = run(program("""
            import { runProcess } from "std.os"
            fn test(path, cmd) {
                const n, err = runProcess(path, ["-c", cmd])
                if err == null { print(n) } else { print(err) }
                return 0
            }
            test("/system/bin/sh", "exit 127")
            test("/system/bin/sh", "kill -KILL $$")
            test("./missing", "")
            test("./test.jx", "")
            test("sh", "")
        """))
        assertEquals("127\nSignaled\nNotFound\nPermissionDenied\nInvalidPath", result)
        assertEquals("2", run(program("""
            import { argCount } from "std.process"
            print(argCount())
        """), "--check-safety", "--", "a", "b"))
    }

    @Test fun pipeTimeoutAndEof() {
        val p = jx.start(dir, "run", program("""
            fn reader(){
                print(awaitStdinByte(0))
                print(awaitStdinByte(30))
                print(awaitStdinByte(3000))
                print(awaitStdinByte(3000))
                return 0
            }
        """), "--coroutines", "reader")
        try {
            val session = Session(p)
            session.expect("-2\n  -2")
            session.send("A")
            p.outputStream.close()
            assertTrue(p.awaitExit(4000))
            session.reader.join(2000)
            assertEquals(0, p.exitValue())
            session.expect("65")
            session.expect("-1")
        } finally { if (p.isAlive) p.stopAndWait() }
    }

    @Test fun loopback() {
        for (host in listOf("127.0.0.1", "::1")) {
            assertEquals("$host true\ntrue\n1 true\n[42]\n[]\ntrue", run(program("""
                import {tcpListen,tcpConnect,tcpAccept,localPort,peerHost,peerPort,tcpReceive,tcpSend,tcpShutdownWrite,closeSocket} from "std.net"
                const l=tcpListen("$host",0)
                const c=tcpConnect("$host",localPort(l),2000)
                const s=tcpAccept(l,2000)
                print(peerHost(c),peerPort(s)==localPort(c))
                print(tcpReceive(s,1,10)==null)
                print(tcpSend(c,[42],2000),tcpShutdownWrite(c))
                print(tcpReceive(s,1,2000))
                print(tcpReceive(s,1,2000))
                print(closeSocket(l))
            """)))
        }
        assertEquals("127.0.0.1\nready\n[42]\ntrue", run(program("""
            import {resolve,udpBind,udpReceive,udpSendTo,localPort} from "std.net"
            const h="127.0.0.1"
            print(resolve(h)[0])
            const s=udpBind(h,0)
            fn receiver(){print(udpReceive(s,1,2000).bytes);return 0}
            fn sender(){sleepMs(10);print("ready");udpSendTo(s,h,localPort(s),[42],2000);return 0}
            fn timeout(){awaitTask(0);print(udpReceive(s,10,10)==null);return 0}
        """), "--coroutines", "receiver", "sender", "timeout"))
    }

    @Test fun web() {
        ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            val peer = FutureTask {
                for (websocket in listOf(false, true)) server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val input = DataInputStream(socket.getInputStream())
                    val out = socket.getOutputStream()
                    val headers = generateSequence {
                        val line = ByteArrayOutputStream()
                        while (true) {
                            val b = input.readUnsignedByte()
                            if (b == 10) break
                            if (b != 13) line.write(b)
                        }
                        line.toString("US-ASCII")
                    }.takeWhile { it.isNotEmpty() }.toList()
                    assertEquals("GET /test HTTP/1.1", headers.first())
                    if (!websocket) {
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".toByteArray())
                    } else {
                        val key = headers.single { it.startsWith("Sec-WebSocket-Key:") }.substringAfter(": ")
                        val digest = MessageDigest.getInstance("SHA-1")
                            .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray())
                        val accept = Base64.encodeToString(digest, Base64.NO_WRAP)
                        out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n" +
                            "Connection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n").toByteArray())
                        for (op in listOf(129, 136)) {
                            assertEquals(op, input.readUnsignedByte())
                            assertEquals(130, input.readUnsignedByte())
                            val mask = ByteArray(4).also(input::readFully)
                            val data = ByteArray(2) { (input.readUnsignedByte() xor mask[it].toInt()).toByte() }
                            if (op == 129) assertEquals("hi", data.decodeToString())
                            out.write(byteArrayOf(op.toByte(), 2) + data)
                        }
                    }
                }
            }
            Thread(peer).start()
            val result = run(program("""
                import {httpGet,wsConnect,wsSendText,wsReadText,wsClose} from "std.net"
                const p=${server.localPort}
                const r=httpGet("127.0.0.1",p,"/test",3000)
                print(r.status,r.body)
                const w=wsConnect("127.0.0.1",p,"/test",3000)
                print(wsSendText(w,"hi",3000),wsReadText(w,3000),wsClose(w,3000))
            """))
            peer.get(6, TimeUnit.SECONDS)
            assertEquals("200 ok\ntrue hi true", result)
        }
    }

    @Test fun providers() {
        val abc = listOf(31,139,8,0,0,0,0,0,0,3,75,76,74,6,0,194,65,36,53,3,0,0,0)
        // Linux v0.8.0 provider.py pack, unit 17, first 107, values 42/1024/65535.
        val fixture = assets.open("linux.gz.bin").use { it.readBytes().map { b -> b.toInt() and 255 } }
        val imports = """
            import {registerBank,readRegisters} from "std.device"
            import {sqliteSnapshot,openSnapshot} from "std.db"
            import {gzip,gunzip} from "std.compress"
            import {sha256} from "std.crypto"
        """.trimIndent()
        val result = run(program("""
            $imports
            print(sha256("abc"))
            print(gzip([97,98,99]))
            print(gunzip($abc,3))
            print(readRegisters(openSnapshot(gunzip($fixture,262144)),107,3))
            const db=sqliteSnapshot(registerBank(17,107,[42,1024,65535]))
            print(readRegisters(openSnapshot(db),107,3))
            print(gzip(db))
        """)).lines()
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", result[0])
        assertEquals(abc.toString(), result[1])
        assertEquals("[97, 98, 99]", result[2])
        assertEquals("[42, 1024, 65535]", result[3])
        assertEquals(result[3], result[4])
        android.util.Log.i("JxSnapshotTest", result[5])
        for ((expr, error) in listOf(
            "gunzip(${abc + 0},3)" to "expected one complete gzip member",
            "gunzip(${abc + abc},6)" to "expected one complete gzip member",
            "gunzip(${abc.dropLast(1)},10)" to "expected one complete gzip member",
            "gunzip($abc,2)" to "provider output limit exceeded",
            "openSnapshot([1,2,3])" to "invalid SQLite register snapshot",
            "const db=gunzip($fixture,262144);db[100]=255;openSnapshot(db)" to "invalid SQLite register snapshot",
            "const db=gunzip($fixture,262144);db[8166]=111;openSnapshot(db)" to "invalid SQLite register snapshot",
            "const db=gunzip($fixture,262144);db[8181]=18;openSnapshot(db)" to "invalid SQLite register snapshot",
            "const db=gunzip($fixture,262144);db[8172]=1;openSnapshot(db)" to "invalid SQLite register snapshot",
            "const db=gunzip($fixture,262144);db[17]=1;openSnapshot(db)" to "invalid SQLite register snapshot"
        )) {
            val message = run(program("$imports\n$expr"), ok = false)
            assertTrue(message, message.contains(error))
        }
    }
    private class Session(val p: Process) {
        val tty = Terminal()
        val reader = Thread {
            try { drain(p.inputStream, tty::feed) } catch (_: java.io.InterruptedIOException) {
                // Process.destroy closes the pipe while drain is waiting.
            }
        }.apply { start() }

        fun send(text: String) {
            p.outputStream.write(text.toByteArray())
            p.outputStream.flush()
        }

        fun expect(text: String): String {
            repeat(500) {
                val ended = !reader.isAlive
                val frame = tty.snapshot()!!.text()
                if (frame.contains(text)) return frame
                if (ended) fail("No $text in $frame")
                Thread.sleep(10)
            }
            error("Missing $text in ${tty.snapshot()!!.text()}")
        }
    }

    private fun terminal(vararg command: String, code: Int = 0, block: Session.() -> Unit) {
        val p = jx.start(dir, "__pty", *command)
        try {
            val session = Session(p)
            session.block()
            assertTrue(p.awaitExit(4000))
            session.reader.join(2000)
            assertEquals(session.tty.snapshot()!!.text(), code, p.exitValue())
        } finally { if (p.isAlive) p.stopAndWait() }
    }

    @Test fun terminalEvents() {
        val file = program("""
            import {openScreen,drawFrame,readEvent,closeScreen} from "std.tui"
            if openScreen(true) {
                drawFrame("ready")
                while true {
                    const e=readEvent(3000)
                    if e.key=="q" {break}
                    drawFrame(e.kind+" "+e.key+" "+String(e.cols)+" "+String(e.rows))
                }
                closeScreen()
            }
        """)
        terminal("run", file) {
            expect("ready")
            p.outputStream.write(byteArrayOf(-1, 0, 16, 0, 44))
            p.outputStream.flush()
            expect("resize  44 16")
            send("\u001b[C")
            expect("key right")
            send(tty.pointer(3, 2, false, false)!!)
            expect("mouse down")
            send(tty.pointer(4, 2, true, false)!!)
            expect("mouse drag")
            send(tty.pointer(4, 2, false, true)!!)
            expect("mouse up")
            send("q")
        }
        val source = assets.open("examples/tui.jx").bufferedReader().use { it.readText() }
        terminal("run", program(source)) {
            expect("MOTOR 17")
            send("b")
            expect("3300 / bar")
            send("\t\u001b[Cq")
        }
        terminal("repl") {
            expect(">")
            send("pri\t(40+2)\r")
            expect("\n42")
            send("\u001b[A\u001b[D\u007f3\r")
            expect("\n43")
            send(".exit\r")
        }
    }

    @Test fun replSuggestsWhileTyping() = terminal("repl") {
        expect(">")
        send("const total = 1\r")
        expect("\n>")
        send("const totem = 2\r")
        send("to")
        // The prediction follows the cursor and the names are on the next row.
        expect("> totem\ntotem  total")
        send("ta")
        expect("> total\ntotal")
        send("\u001b[C + 41\r")
        expect("\n42")
        send("t")
        expect("> total + 41")
        send("\u001b[C\r")
        expect("42\n> total + 41\n42")
        send(".e")
        expect("> .exit")
        send("\u001b[C\r")
    }

    @Test fun terminalBytesAndStatus() {
        terminal("run", program("""
            fn worker(){
                print("ready")
                const n=awaitStdinByte(3000)
                print(awaitStdoutByte(n+1,3000))
                return 0
            }
        """), "--coroutines", "worker") {
            expect("ready")
            send("A\r")
            expect("Btrue")
        }
        terminal("run", program("""
            import {setExitCode} from "std.process"
            setExitCode(37)
        """), code = 37) {}
        terminal("run", program("""
            import {runProcess} from "std.os"
            const _, _ = runProcess("/system/bin/sh",["-c","kill -TERM ${'$'}PPID"])
        """), code = 143) {}
    }

    @Test fun terminalErasesWholeCharacters() {
        terminal("run", program("""
            import {readStdin} from "std.io"
            print("ready")
            const text, err = readStdin(64)
            if err==null {print("got:"+text)} else {print("failed")}
        """)) {
            expect("ready")
            send("中\u007fa\r\u0004")
            expect("got:a")
        }
    }

    // Stopping also closes stdin. A program that ends on EOF first was still stopped.
    @Test fun stopIsReportedWhenTheProgramSeesEofFirst() {
        val p = jx.start(dir, "run", program("""
            import {runProcess} from "std.os"
            import {readStdin} from "std.io"
            const _, _ = runProcess("/system/bin/sh",["-c","read a b c d e < /proc/${'$'}PPID/stat; echo driver ${'$'}d."])
            const _, _ = readStdin(16)
        """))
        try {
            val driver = Regex("driver ([0-9]+)\\.").find(Session(p).expect("."))!!.groupValues[1].toInt()
            Os.kill(driver, OsConstants.SIGSTOP)
            p.destroy()
            Thread.sleep(500)
            Os.kill(driver, OsConstants.SIGCONT)
            assertTrue(p.awaitExit(4000))
            assertNotEquals(0, p.exitValue())
        } finally { if (p.isAlive) p.stopAndWait() }
    }

    @Test fun stopAndTimeoutReapChildren() {
        val file = program("""
            import {runProcess} from "std.os"
            const _, _ = runProcess("/system/bin/sh",["-c","echo children $$ ${'$'}PPID; exec /system/bin/sleep 60"])
        """)
        for (tty in listOf(true, false)) for (timeout in listOf(false, true)) {
            val p = if (tty) jx.start(dir, "__pty", "run", file) else jx.start(dir, "run", file)
            try {
                val children = Session(p).expect("children ").trim().split(' ').drop(1).map(String::toInt)
                assertEquals(2, children.size)
                if (timeout) assertFalse(p.awaitExit(150)) else p.stopAndWait()
                assertFalse(p.isAlive)
                for (pid in children) {
                    fun gone() = try {
                        Os.kill(pid, 0)
                        false
                    } catch (e: ErrnoException) { e.errno == OsConstants.ESRCH }
                    for (i in 0..100) { if (gone()) break; Thread.sleep(20) }
                    assertTrue("pid $pid tty=$tty timeout=$timeout", gone())
                }
            } finally { if (p.isAlive) p.stopAndWait() }
        }
    }
}
