package io.github.mangi.eta.agent.terminal

import io.github.mangi.eta.core.AgentLogger
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DetachedTaskSupervisorTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val supervisors = mutableListOf<DetachedTaskSupervisor>()

    private fun newSupervisor(setsidCommand: String = "setsid"): DetachedTaskSupervisor {
        val supervisor = DetachedTaskSupervisor(
            logger = NoopLogger,
            recordsFile = File(temporaryFolder.root, "terminal-daemons.json"),
            daemonDir = File(temporaryFolder.root, "daemon").absolutePath,
            oneShotSupervisor = ShellProcessSupervisor(setsidCommand = setsidCommand),
        )
        supervisors += supervisor
        return supervisor
    }

    @After
    fun tearDown() {
        // 兜底清理测试残留的 detached 进程（正常路径 stop 已经杀掉）。
        supervisors.flatMap { it.list() }.forEach { status ->
            signal(status.task.pid, "-9")
        }
    }

    @Test
    fun setsidWithWaitFlagKeepsSessionIsolation() {
        val supervisor = newSupervisor(setsidCommand = fakeSetsid("setsid-wait", SETSID_WITH_WAIT))
        val task = startSleepingDaemon(supervisor)

        assertEquals("setsid -w 可用时应保留独立会话隔离", true, task.isolatedGroup)
        assertTrue(processAlive(task.pid))

        assertTrue(supervisor.stop(task.id))
        assertTrue("停止后托管进程必须退出", awaitGone(task.pid))
        assertTrue(supervisor.list().isEmpty())
        assertFalse("停止后任务日志随记录一起清理", File(daemonDir(), "${task.id}.log").exists())
    }

    @Test
    fun daemonFallsBackToHostShellWhenSetsidRejectsWaitFlag() {
        // 复现 Android 10 toybox：setsid 存在但不认识 -w，带该参数直接以 1 退出。
        val supervisor = newSupervisor(setsidCommand = fakeSetsid("setsid-toybox", SETSID_WITHOUT_WAIT_FLAG))
        val task = startSleepingDaemon(supervisor)

        assertEquals("不支持 -w 时应退回宿主 shell，而不是带参数撞墙", false, task.isolatedGroup)
        assertTrue("目标命令必须真的跑起来", processAlive(task.pid))
        assertEquals(1, supervisor.list().count { it.task.id == task.id && it.running })

        assertTrue("回退路径同样必须能停止", supervisor.stop(task.id))
        assertTrue("停止后托管进程必须退出", awaitGone(task.pid))
        assertTrue(supervisor.list().isEmpty())
    }

    @Test
    fun daemonStartsWhenSetsidCommandIsMissing() {
        val supervisor = newSupervisor(setsidCommand = "eta-test-missing-setsid-daemon")
        val task = startSleepingDaemon(supervisor)

        assertEquals(false, task.isolatedGroup)
        assertTrue(processAlive(task.pid))
        assertEquals(1, supervisor.list().size)

        assertTrue(supervisor.stop(task.id))
        assertTrue(awaitGone(task.pid))
        assertTrue(supervisor.list().isEmpty())
    }

    @Test
    fun stopReapsOwnedLeftoversButNeverSignalsAProcessReusingTheRootPid() {
        // PID 复用防护依赖 /proc/<pid>/environ 的 token 校验，无 /proc 的宿主没有可校验通道。
        assumeTrue("/proc is required for ownership verification", File("/proc").isDirectory)
        val supervisor = newSupervisor()
        val token = "reused-root-pid-token-0001"
        val leftoverPidFile = File(temporaryFolder.root, "leftover.pid")
        // 记录里的根 PID 被外部实例复用；它自成一个进程组，按组发信号会把无关进程一起打死。
        val foreignScript = "set -m; sleep 30 & echo \$!"
        val foreign = ProcessBuilder("sh", "-c", foreignScript).start()
        val foreignPid = foreign.inputStream.bufferedReader().use { reader ->
            reader.readLine()?.trim()?.toLongOrNull()
        } ?: -1L
        val leftover = ProcessBuilder(
            "sh",
            "-c",
            "echo \$\$ > ${shellQuote(leftoverPidFile.absolutePath)}; exec sleep 30",
        ).apply { environment()[ETA_PROCESS_OWNER_ENV] = token }.start()
        try {
            assumeTrue(
                "宿主未给后台作业单独建进程组，无法复现根 PID 被复用的组信号场景",
                foreignPid > 1 && processGroupOf(foreignPid) == foreignPid,
            )
            val leftoverPid = awaitFileLong(leftoverPidFile)
            assertTrue("残留进程应已启动", leftoverPid > 1)
            writeRecord(pid = foreignPid, token = token, isolatedGroup = true)

            assertTrue(supervisor.stop("dm_stale01"))

            assertTrue("携带本任务标记的残留必须被回收", awaitGone(leftoverPid))
            assertTrue("复用根 PID 的外部实例不得被按组误杀", processAlive(foreignPid))
            assertTrue(supervisor.list().isEmpty())
        } finally {
            leftover.destroyForcibly()
            signal(foreignPid, "-9")
        }
    }

    @Test
    fun stopKeepsRecordWhenLiveRootOwnershipIsUnreadable() {
        assumeTrue("/proc is required for ownership verification", File("/proc").isDirectory)
        // 归属不可读的对照组：以 root 或同 UID 运行时 /proc/1/environ 可读，无法复现场景。
        val unreadable = File("/proc/1/environ")
        assumeTrue(
            "/proc/1/environ 可读，无法验证归属不可读的场景",
            unreadable.exists() && !unreadable.canRead(),
        )
        val supervisor = newSupervisor()
        writeRecord(pid = 1L, token = "unreadable-owner-token")

        assertFalse("读不到归属时不得假报停止", supervisor.stop("dm_stale01"))
        assertTrue("读不到归属时不得删除记录", supervisor.list().any { it.task.id == "dm_stale01" })
    }

    @Test
    fun launcherFailureLeavesNoRunningRecord() {
        val supervisor = newSupervisor(setsidCommand = fakeSetsid("setsid-refuses", SETSID_READY_BUT_REFUSES))

        val result = supervisor.start(
            command = "sleep 30",
            cwd = temporaryFolder.root.absolutePath,
            identity = "user",
            environment = TerminalEnvironment.ANDROID,
        )

        assertEquals("PROCESS_START_FAILED", (result as DaemonStartResult.Failed).code)
        assertTrue("启动器失败不得留下任务记录", supervisor.list().isEmpty())
        // 后续启动不受失败记录影响。
        val retried = newSupervisor(setsidCommand = fakeSetsid("setsid-wait", SETSID_WITH_WAIT))
        val task = startSleepingDaemon(retried)
        assertTrue(retried.stop(task.id))
        assertTrue(awaitGone(task.pid))
    }

    @Test
    fun stoppedDaemonCanBeStartedAgain() {
        val supervisor = newSupervisor(setsidCommand = fakeSetsid("setsid-toybox-restart", SETSID_WITHOUT_WAIT_FLAG))
        val first = startSleepingDaemon(supervisor)
        assertTrue(supervisor.stop(first.id))
        assertTrue(awaitGone(first.pid))

        val second = startSleepingDaemon(supervisor)

        assertNotEquals(first.id, second.id)
        assertEquals(1, supervisor.list().size)
        assertTrue(processAlive(second.pid))
        assertTrue(supervisor.stop(second.id))
        assertTrue(awaitGone(second.pid))
    }

    @Test
    fun fallbackStopReapsTaskTreeWithoutTouchingForeignProcess() {
        val supervisor = newSupervisor(setsidCommand = fakeSetsid("setsid-toybox-tree", SETSID_WITHOUT_WAIT_FLAG))
        val childPidFile = File(temporaryFolder.root, "child.pid")
        val foreign = ProcessBuilder("sleep", "30").start()
        try {
            val task = start(
                supervisor,
                "sleep 30 & echo \$! > ${shellQuote(childPidFile.absolutePath)}; wait",
            )
            val childPid = awaitFileLong(childPidFile)
            assertTrue("任务子进程应已启动", childPid > 1)

            assertTrue(supervisor.stop(task.id))

            assertTrue("目标任务必须被回收", awaitGone(task.pid))
            assertTrue("任务子进程必须随任务一起回收", awaitGone(childPid))
            assertTrue("外部实例不得被误停", foreign.isAlive)
        } finally {
            foreign.destroyForcibly()
        }
    }

    @Test
    fun stopReleasesForegroundLeaseOfStoppedDaemon() {
        val released = java.util.concurrent.CopyOnWriteArrayList<String>()
        val supervisor = DetachedTaskSupervisor(
            logger = NoopLogger,
            recordsFile = File(temporaryFolder.root, "lease-records.json"),
            daemonDir = daemonDir(),
            oneShotSupervisor = ShellProcessSupervisor(
                setsidCommand = fakeSetsid("setsid-toybox-lease", SETSID_WITHOUT_WAIT_FLAG),
            ),
            acquireUserLease = { _, _ -> true },
            releaseUserLease = { released += it },
        )
        supervisors += supervisor

        val task = startSleepingDaemon(supervisor)
        assertTrue("运行中的任务应持有前台租约", released.isEmpty())

        assertTrue(supervisor.stop(task.id))
        assertTrue(awaitGone(task.pid))
        assertTrue("停止后必须释放租约", released.contains("daemon:${task.id}"))
    }

    @Test
    fun ownedProcessSweepOnlyReapsProcessesCarryingTaskToken() {
        val supervisor = newSupervisor()
        val token = "ownedsweeptoken0123456789"
        val owned = ProcessBuilder("sleep", "30")
            .apply { environment()[ETA_PROCESS_OWNER_ENV] = token }
            .start()
        val other = ProcessBuilder("sleep", "30").start()
        try {
            assertTrue(supervisor.killOwnedProcesses(token))

            assertTrue("携带本任务标记的残留进程应被回收", owned.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue("未携带本任务标记的进程不得被回收", other.isAlive)
        } finally {
            owned.destroyForcibly()
            other.destroyForcibly()
        }
    }

    private fun daemonDir(): String = File(temporaryFolder.root, "daemon").absolutePath

    private fun startSleepingDaemon(supervisor: DetachedTaskSupervisor): DetachedTask =
        start(supervisor, "sleep 30")

    private fun start(supervisor: DetachedTaskSupervisor, command: String): DetachedTask {
        val result = supervisor.start(
            command = command,
            cwd = temporaryFolder.root.absolutePath,
            identity = "user",
            environment = TerminalEnvironment.ANDROID,
        )
        assertTrue("$result", result is DaemonStartResult.Started)
        return (result as DaemonStartResult.Started).task
    }

    /** 可控的宿主命令替身：测试不依赖设备上真实的 setsid 能力。 */
    private fun fakeSetsid(name: String, body: String): String {
        val file = File(temporaryFolder.root, name)
        file.writeText("#!/bin/sh\n${body.trim()}\n")
        file.setExecutable(true)
        return file.absolutePath
    }

    private fun awaitGone(pid: Long, timeoutMs: Long = 10_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!processAlive(pid)) return true
            Thread.sleep(100)
        }
        return false
    }

    /**
     * Android 10 的 app_process 没有 ProcessHandle，测试统一用 `kill -0` 判断存活：
     * 它与设备上停止逻辑使用的信号语义一致，也覆盖了僵尸进程之外的“已退出”。
     */
    private fun processAlive(pid: Long): Boolean {
        if (pid <= 1) return false
        return runCatching {
            val process = ProcessBuilder("kill", "-0", pid.toString()).redirectErrorStream(true).start()
            process.inputStream.use { it.readBytes() }
            process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS) && process.exitValue() == 0
        }.getOrDefault(false)
    }

    /** 进程组号：与生产侧 eta_process_group 同算法，取 /proc/<pid>/stat 的第 5 个字段。 */
    private fun processGroupOf(pid: Long): Long? = runCatching {
        val script = "IFS= read -r eta_line < /proc/$pid/stat || exit 1; " +
            "eta_rest=\${eta_line##*) }; set -- \$eta_rest; printf '%s\\n' \"\$3\""
        val process = ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start()
        val text = process.inputStream.bufferedReader().use { it.readText() }
        process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)
        text.trim().toLongOrNull()
    }.getOrNull()

    private fun signal(pid: Long, signal: String) {
        if (pid <= 1) return
        runCatching {
            val process = ProcessBuilder("kill", signal, pid.toString()).redirectErrorStream(true).start()
            process.inputStream.use { it.readBytes() }
            process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)
        }
    }

    private fun awaitFileLong(file: File, timeoutMs: Long = 10_000): Long {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val value = if (file.isFile) file.readText().trim().toLongOrNull() else null
            if (value != null && value > 1) return value
            Thread.sleep(50)
        }
        return -1
    }

    private companion object {
        /**
         * 支持等待参数的替身：探测放行，运行时交给系统 setsid 建独立会话；
         * 宿主的 setsid 也不支持 -w 时退回直接执行，命令仍然跑得起来。
         */
        val SETSID_WITH_WAIT = """
            if [ "${'$'}1" = "-w" ]; then
              if [ "${'$'}2" = "true" ]; then exit 0; fi
              shift
              for candidate in /usr/bin/setsid /bin/setsid /system/bin/setsid; do
                if [ -x "${'$'}candidate" ] && "${'$'}candidate" -w true >/dev/null 2>&1; then
                  exec "${'$'}candidate" -w "${'$'}@"
                fi
              done
              exec "${'$'}@"
            fi
            exit 1
        """.trimIndent()

        /** Android 10 的 toybox：能执行但拒绝 -w。 */
        val SETSID_WITHOUT_WAIT_FLAG = """
            if [ "${'$'}1" = "-w" ]; then
              echo "Unknown option w" >&2
              exit 1
            fi
            exec sh -c "${'$'}*"
        """.trimIndent()

        /** 探测通过但真实启动拒绝执行，用于验证启动失败不留假运行记录。 */
        val SETSID_READY_BUT_REFUSES = """
            if [ "${'$'}1" = "-w" ] && [ "${'$'}2" = "true" ]; then exit 0; fi
            echo "setsid refused" >&2
            exit 1
        """.trimIndent()
    }

    @Test
    fun deniedForegroundLeaseNeverStartsProcess() {
        val marker = File(temporaryFolder.root, "must-not-exist")
        val supervisor = DetachedTaskSupervisor(NoopLogger, File(temporaryFolder.root, "records"),
            daemonDir = File(temporaryFolder.root, "daemon").path,
            acquireUserLease = { _, _ -> false })
        val result = supervisor.start("touch ${shellQuote(marker.path)}", temporaryFolder.root.path, "user", TerminalEnvironment.ANDROID)
        assertEquals("BACKGROUND_START_NOT_ALLOWED", (result as DaemonStartResult.Failed).code)
        assertFalse(marker.exists())
        assertTrue(supervisor.list().isEmpty())
    }

    @Test
    fun stopDuringLeaseAcquisitionNeverStartsProcess() {
        val marker = File(temporaryFolder.root, "must-not-exist")
        var released = false
        val supervisor = DetachedTaskSupervisor(NoopLogger, File(temporaryFolder.root, "records"),
            daemonDir = File(temporaryFolder.root, "daemon").path,
            acquireUserLease = { _, stop -> stop(); true },
            releaseUserLease = { released = true })
        val result = supervisor.start("touch ${shellQuote(marker.path)}", temporaryFolder.root.path, "user", TerminalEnvironment.ANDROID)
        assertEquals("TASK_CANCELLED", (result as DaemonStartResult.Failed).code)
        assertFalse(marker.exists())
        assertTrue(released)
    }

    @Test
    fun rootStartWithoutGrantIsRejectedBeforeLaunchingShell() {
        val supervisor = DetachedTaskSupervisor(NoopLogger, File(temporaryFolder.root, "records"), rootAvailable = { false })
        val result = supervisor.start("id", "/", "root", TerminalEnvironment.ANDROID)
        assertEquals("ROOT_REQUIRED", (result as DaemonStartResult.Failed).code)
    }

    @Test
    fun startedTaskKeepsRunningAfterLauncherExits() {
        val supervisor = newSupervisor()
        val result = supervisor.start(
            command = "sleep 30",
            cwd = temporaryFolder.root.absolutePath,
            identity = "user",
            environment = TerminalEnvironment.ANDROID,
        )
        assertTrue("$result", result is DaemonStartResult.Started)
        val task = (result as DaemonStartResult.Started).task

        // start 返回后宿主进程仍被托管；任务不依赖前台命令会话。
        assertTrue(processAlive(task.pid))

        val statuses = supervisor.list()
        assertEquals(1, statuses.size)
        assertTrue(statuses.single().running)

        assertTrue(supervisor.stop(task.id))
        assertTrue(supervisor.list().isEmpty())
    }

    @Test
    fun logsRemainReadableAfterTaskExits() {
        val supervisor = newSupervisor()
        val result = supervisor.start(
            command = "for i in 1 2 3; do echo line\$i; done",
            cwd = temporaryFolder.root.absolutePath,
            identity = "user",
            environment = TerminalEnvironment.ANDROID,
        )
        assertTrue("$result", result is DaemonStartResult.Started)
        val task = (result as DaemonStartResult.Started).task

        assertTrue("task should exit shortly", awaitExited(supervisor, task.id))

        val logs = supervisor.readLogs(task.id)
        assertTrue(logs.ok)
        assertTrue(logs.text.contains("line1"))
        assertTrue(logs.text.contains("line3"))

        // 已退出任务保留记录供查看日志，stop 负责清理。
        assertTrue(supervisor.stop(task.id))
        assertTrue(supervisor.list().isEmpty())
        assertFalse(supervisor.readLogs(task.id).ok)
    }

    @Test
    fun runningTaskIsAdoptedByNewSupervisorInstance() {
        val first = newSupervisor()
        val started = first.start(
            command = "sleep 30",
            cwd = temporaryFolder.root.absolutePath,
            identity = "user",
            environment = TerminalEnvironment.ANDROID,
        )
        assertTrue("$started", started is DaemonStartResult.Started)
        val task = (started as DaemonStartResult.Started).task

        // 模拟 App 重启：新实例加载同一份记录文件，仍应认领存活进程并能停止它。
        val second = newSupervisor()
        val statuses = second.list()
        assertEquals(1, statuses.size)
        assertEquals(task.id, statuses.single().task.id)
        assertTrue(statuses.single().running)
        assertTrue(second.stop(task.id))
    }

    @Test
    fun rejectsStartBeyondCapacity() {
        val supervisor = newSupervisor()
        val started = mutableListOf<DetachedTask>()
        try {
            repeat(DetachedTaskSupervisor.MAX_TASKS) {
                val result = supervisor.start(
                    command = "sleep 30",
                    cwd = temporaryFolder.root.absolutePath,
                    identity = "user",
                    environment = TerminalEnvironment.ANDROID,
                )
                assertTrue("$result", result is DaemonStartResult.Started)
                started += (result as DaemonStartResult.Started).task
            }
            val overflow = supervisor.start(
                command = "sleep 30",
                cwd = temporaryFolder.root.absolutePath,
                identity = "user",
                environment = TerminalEnvironment.ANDROID,
            )
            assertTrue("$overflow", overflow is DaemonStartResult.Failed)
            assertEquals("MAX_TASKS_REACHED", (overflow as DaemonStartResult.Failed).code)
        } finally {
            started.forEach { supervisor.stop(it.id) }
        }
    }

    @Test
    fun stopCleansRecordOfDeadTask() {
        val supervisor = newSupervisor()
        writeRecord(pid = 4_000_000_000L, token = "any-token")
        assertEquals(1, supervisor.list().size)
        assertFalse(supervisor.list().single().running)
        assertTrue(supervisor.stop("dm_stale01"))
        assertTrue(supervisor.list().isEmpty())
    }

    @Test
    fun stopWithMismatchedTokenDoesNotSignalProcess() {
        // PID 复用防护依赖 /proc/<pid>/environ 的 token 校验，无 /proc 的宿主上没有可校验通道。
        assumeTrue("/proc is required for token verification", File("/proc").isDirectory)
        val supervisor = newSupervisor()
        val pidFile = File(temporaryFolder.root, "mismatched.pid")
        val foreign = ProcessBuilder(
            "sh",
            "-c",
            "echo \$\$ > ${shellQuote(pidFile.absolutePath)}; exec sleep 30",
        ).start()
        try {
            val foreignPid = awaitFileLong(pidFile)
            assertTrue("外部进程应已启动", foreignPid > 1)
            writeRecord(pid = foreignPid, token = "stale-token")

            assertTrue(supervisor.stop("dm_stale01"))
            assertTrue("外部进程必须在不匹配的 token 下存活", processAlive(foreignPid))
            assertTrue(supervisor.list().isEmpty())
        } finally {
            foreign.destroyForcibly()
        }
    }

    @Test
    fun linuxTaskPathsTranslateToHostDaemonDir() {
        val supervisor = newSupervisor()
        val linuxTask = DetachedTask(
            id = "dm_linux01",
            pid = 1234,
            token = "token",
            command = "python3 -m http.server",
            cwd = "/workspace",
            identity = "root",
            environment = TerminalEnvironment.DEBIAN,
            logPath = "/workspace/daemon/dm_linux01.log",
            startedAt = 0L,
        )
        val androidTask = linuxTask.copy(
            environment = TerminalEnvironment.ANDROID,
            logPath = "/data/local/tmp/eta/daemon/dm_android01.log",
        )

        assertEquals(
            "/data/local/tmp/eta/daemon/dm_linux01.log",
            supervisor.hostDaemonPath(linuxTask, linuxTask.logPath),
        )
        assertEquals(
            "/data/local/tmp/eta/daemon/dm_linux01.pid",
            supervisor.hostDaemonPath(linuxTask, linuxTask.logPath.removeSuffix(".log") + ".pid"),
        )
        // Android 任务的路径原样保留。
        assertEquals(
            androidTask.logPath,
            supervisor.hostDaemonPath(androidTask, androidTask.logPath),
        )
    }

    private fun writeRecord(pid: Long, token: String, isolatedGroup: Boolean? = null) {
        val records = JSONArray().put(
            JSONObject()
                .put("id", "dm_stale01")
                .put("pid", pid)
                .put("token", token)
                .put("command", "fake")
                .put("cwd", temporaryFolder.root.absolutePath)
                .put("identity", "user")
                .put("environment", TerminalEnvironment.ANDROID.wireName)
                .put("log_path", File(temporaryFolder.root, "daemon/dm_stale01.log").absolutePath)
                .put("started_at", System.currentTimeMillis())
                .put("isolated_group", isolatedGroup ?: JSONObject.NULL)
        )
        File(temporaryFolder.root, "terminal-daemons.json").writeText(records.toString())
    }

    private fun awaitExited(
        supervisor: DetachedTaskSupervisor,
        id: String,
        timeoutMs: Long = 5_000,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val status = supervisor.list().firstOrNull { it.task.id == id } ?: return true
            if (!status.running) return true
            Thread.sleep(150)
        }
        return false
    }

    private object NoopLogger : AgentLogger {
        override fun debug(message: () -> String) = Unit
        override fun info(message: String) = Unit
        override fun warn(message: String) = Unit
        override fun error(message: String, throwable: Throwable?) = Unit
    }
}
