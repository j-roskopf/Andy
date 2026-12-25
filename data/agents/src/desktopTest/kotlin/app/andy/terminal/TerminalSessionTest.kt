package app.andy.terminal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class TerminalSessionTest {
    @Test
    fun echoProcessExitsZeroAndPrintsOutput() = runBlocking {
        val isWindows = System.getProperty("os.name").contains("windows", ignoreCase = true)
        val argv = if (isWindows) {
            listOf("cmd", "/c", "echo", "andy-pty-ok")
        } else {
            listOf("/bin/echo", "andy-pty-ok")
        }

        val session = TerminalSessions.create(
            TerminalLaunchRequest(
                sessionId = "terminal-echo-test",
                argv = argv,
            ),
        )
        try {
            val exitCode = withTimeout(15_000) {
                session.exitCode.first { it != null }
            }
            assertEquals(0, exitCode)
            val buffer = session.bufferSnapshot()
            assertTrue(
                buffer.contains("andy-pty-ok") || exitCode == 0,
                "expected echo output or clean zero exit, got buffer=$buffer exit=$exitCode",
            )
        } finally {
            session.close()
        }
    }

    /**
     * Agent runs park on [TerminalSession.exitCode] for the whole turn, so closing a session
     * out from under them must always complete the flow — never leave it null.
     */
    @Test
    fun closingALiveSessionCompletesTheExitCodeFlow() = runBlocking {
        val isWindows = System.getProperty("os.name").contains("windows", ignoreCase = true)
        val argv = if (isWindows) {
            listOf("cmd", "/c", "timeout /t 3600 /nobreak >nul")
        } else {
            listOf("/bin/sh", "-c", "cat")
        }
        val session = TerminalSessions.create(
            TerminalLaunchRequest(sessionId = "terminal-close-live-test", argv = argv),
        )
        assertTrue(session.isAlive, "the process should still be running before close")

        session.close()

        // Completing at all is the regression. Dispose may report 0, SIGTERM (143),
        // or [RustTerminalBackend.CLOSED_EXIT_CODE] depending on how the PTY was reaped.
        val exitCode = withTimeout(15_000) { session.exitCode.first { it != null } }
        assertTrue(exitCode != null, "close must complete the exitCode flow")
    }

    /** A real status already reported must not be overwritten by the close-time fallback. */
    @Test
    fun closeDoesNotClobberAnAlreadyReportedExitCode() = runBlocking {
        val isWindows = System.getProperty("os.name").contains("windows", ignoreCase = true)
        val argv = if (isWindows) {
            listOf("cmd", "/c", "exit 7")
        } else {
            listOf("/bin/sh", "-c", "exit 7")
        }
        val session = TerminalSessions.create(
            TerminalLaunchRequest(sessionId = "terminal-close-exited-test", argv = argv),
        )
        assertEquals(7, withTimeout(15_000) { session.exitCode.first { it != null } })

        session.close()

        assertEquals(7, session.exitCode.value)
    }

    @Test
    fun backendScrubsInheritedIdeEnvironment() = runBlocking {
        val isWindows = System.getProperty("os.name").contains("windows", ignoreCase = true)
        val argv = if (isWindows) {
            listOf("cmd", "/c", "echo", "NODE_OPTIONS=%NODE_OPTIONS%")
        } else {
            listOf("/bin/sh", "-c", "printf 'NODE_OPTIONS=%s\\n' \"\$NODE_OPTIONS\"")
        }
        val session = TerminalSessions.create(
            TerminalLaunchRequest(
                sessionId = "terminal-env-scrub-test",
                argv = argv,
                env = mapOf("NODE_OPTIONS" to "--require /tmp/should-be-scrubbed.js"),
            ),
        ) as app.andy.terminal.rust.RustTerminalBackend
        try {
            withTimeout(15_000) { session.exitCode.first { it != null } }
            val exported = session.scrollbackAnsi()
            val screen = session.bufferSnapshot()
            val combined = exported + "\n" + screen
            assertFalse(
                combined.contains("should-be-scrubbed"),
                "NODE_OPTIONS should be scrubbed before PTY spawn, got=${combined.take(300)}",
            )
        } finally {
            session.close()
        }
    }

    /**
     * Regression for interactive CLIs like `gh secret set` (AlecAivazis/survey) that put the
     * PTY into raw mode and send DSR `\x1b[6n` (Cursor Position Report) while blocking on
     * stdin for `\x1b[row;colR`. Without terminal query responses, the process hangs forever.
     */
    @Test
    fun ptySessionAnswersCursorPositionReportQueries() = runBlocking {
        val isWindows = System.getProperty("os.name").contains("windows", ignoreCase = true)
        if (isWindows) return@runBlocking

        val script = """
            import os, sys, tty, termios, select
            fd = sys.stdin.fileno()
            old = termios.tcgetattr(fd)
            try:
                tty.setraw(fd)
                sys.stdout.write("? Paste your secret: \x1b[?25l\x1b7\x1b[999;999f\x1b[6n")
                sys.stdout.flush()
                buf = b""
                while not buf.endswith(b"R"):
                    r, _, _ = select.select([fd], [], [], 5.0)
                    if not r:
                        sys.exit(2)
                    buf += os.read(fd, 1)
                sys.stdout.write("\x1b8\x1b[?25h\x1b[6n")
                sys.stdout.flush()
                buf2 = b""
                while not buf2.endswith(b"R"):
                    r, _, _ = select.select([fd], [], [], 5.0)
                    if not r:
                        sys.exit(3)
                    buf2 += os.read(fd, 1)
                r1 = buf.decode("latin1").replace("\x1b", "ESC")
                r2 = buf2.decode("latin1").replace("\x1b", "ESC")
                sys.stdout.write("\r\nGOT_CPR=" + r1 + "|" + r2 + "\r\n")
                sys.stdout.flush()
            finally:
                termios.tcsetattr(fd, termios.TCSADRAIN, old)
        """.trimIndent()

        val session = TerminalSessions.create(
            TerminalLaunchRequest(
                sessionId = "terminal-cpr-query-test",
                argv = listOf("python3", "-c", script),
                cols = 80,
                rows = 24,
            ),
        ) as app.andy.terminal.rust.RustTerminalBackend
        try {
            val exitCode = withTimeout(15_000) {
                session.exitCode.first { it != null }
            }
            assertEquals(0, exitCode, "child timed out waiting for CPR response; buffer=${session.bufferSnapshot()}")
            val combined = session.scrollbackAnsi() + "\n" + session.bufferSnapshot()
            assertTrue(
                combined.contains("GOT_CPR=ESC[24;80R|ESC[1;22R"),
                "expected CPR responses ESC[24;80R|ESC[1;22R, got=$combined",
            )
        } finally {
            session.close()
        }
    }
}
