package io.github.mangi.eta.agent.terminal.linux

import java.io.File
import java.nio.file.Files
import io.github.mangi.eta.agent.terminal.TerminalRuntime
import io.github.mangi.eta.agent.terminal.shellQuote
import io.github.mangi.eta.core.PlatformCompat

/** guest 的 root 只是 UID 映射，宿主进程始终保留 App UID。 */
internal object ProotCommandBuilder {
    private const val INTERACTIVE_TERM_TYPE = "xterm-256color"

    fun available(): Boolean = TerminalRuntime.nativeExecutable("libproot_exec.so") != null &&
        TerminalRuntime.nativeExecutable("libproot_loader.so") != null

    fun payload(
        rootfsPath: String,
        command: String?,
        sharedMounts: List<SharedFolderMount> = emptyList(),
        termType: String = "dumb",
        interactivePty: Boolean = false,
        nativeDirectory: File? = TerminalRuntime.nativeLibraryDir,
        workspace: String = TerminalRuntime.userWorkspacePath,
        tempDirectory: File = TerminalRuntime.temporaryDirectory,
        publicStorageGranted: Boolean = TerminalRuntime.publicStorageGranted,
    ): String {
        val native = nativeDirectory
            ?: return "echo ${LinuxLaunchDiagnostics.PROOT_UNAVAILABLE_MARKER} >&2; exit ${LinuxLaunchDiagnostics.LAUNCH_PREREQUISITE_MISSING_EXIT_CODE}"
        val proot = File(native, "libproot_exec.so").absolutePath
        val loader = File(native, "libproot_loader.so").absolutePath
        val effectiveTermType = if (interactivePty && termType == "dumb") INTERACTIVE_TERM_TYPE else termType
        val shell = if (command == null && interactivePty) resolveInteractiveShell(rootfsPath) else "/bin/sh"
        val args = mutableListOf(proot, "--root-id", "--link2symlink", "--kill-on-exit", "--sysvipc", "-r", rootfsPath, "-w", "/workspace")
        fun bind(source: String, destination: String = source) {
            require(':' !in source && ':' !in destination) { "共享路径不能包含冒号" }
            args += listOf("-b", "$source:$destination")
        }
        listOf("/dev", "/proc", "/sys").filter { File(it).isDirectory }.forEach { bind(it) }
        bind(workspace, "/workspace")
        bind(tempDirectory.absolutePath, "/dev/shm")
        if (publicStorageGranted && File(PlatformCompat.PUBLIC_STORAGE_ROOT).canRead()) {
            bind(PlatformCompat.PUBLIC_STORAGE_ROOT)
        }
        mountableSharedMounts(sharedMounts, publicStorageGranted).forEach {
            bind(it.sourcePath, "${SharedFolderMounts.LINUX_MOUNTS_ROOT}/${it.name}")
        }
        args += listOf("/usr/bin/env", "-i", "HOME=/root", "USER=root", "LOGNAME=root", "SHELL=$shell", "TERM=$effectiveTermType",
            "LANG=C.UTF-8", "LC_ALL=C.UTF-8", "TMPDIR=/tmp", "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
        if (command != null) args += "NO_COLOR=1"
        args += shell
        if (command != null) args += listOf("-lc", command)
        return "[ -x ${shellQuote(proot)} ] && [ -x ${shellQuote(loader)} ] || " +
            "{ echo ${LinuxLaunchDiagnostics.PROOT_UNAVAILABLE_MARKER} >&2; exit ${LinuxLaunchDiagnostics.LAUNCH_PREREQUISITE_MISSING_EXIT_CODE}; }; " +
            "mkdir -p ${shellQuote(workspace)} ${shellQuote(tempDirectory.absolutePath)} || " +
            "{ echo '${LinuxLaunchDiagnostics.MOUNT_FAILED_PREFIX}${LinuxLaunchDiagnostics.STAGE_PROOT_WORKSPACE}' >&2; " +
            "exit ${LinuxLaunchDiagnostics.LAUNCH_SETUP_FAILED_EXIT_CODE}; }; " +
            "export PROOT_LOADER=${shellQuote(loader)} PROOT_TMP_DIR=${shellQuote(tempDirectory.absolutePath)}; " +
            "unset LD_PRELOAD; " + args.joinToString(" ", transform = ::shellQuote)
    }
    /**
     * 交互式 PTY 控制台优先选用 rootfs 内的 bash，避免 Debian 默认 /bin/sh (dash) 缺少行编辑与历史；
     * Alpine 等不含 bash 的 rootfs 回退到 /bin/sh。校验目标位于 rootfs 内，防止绝对符号链接误命中宿主文件。
     */
    internal fun resolveInteractiveShell(rootfsPath: String): String {
        val root = File(rootfsPath)
        val canonicalRoot = runCatching { root.canonicalFile.toPath() }.getOrNull() ?: return "/bin/sh"
        val candidates = listOf("bin/bash" to "/bin/bash", "usr/bin/bash" to "/usr/bin/bash")
        candidates.firstOrNull { (relative, _) ->
            val file = File(root, relative)
            file.isFile && file.canExecute() &&
                runCatching { file.canonicalFile.toPath().startsWith(canonicalRoot) }.getOrDefault(false)
        }?.let { return it.second }
        candidates.firstOrNull { (relative, _) ->
            val path = File(root, relative).toPath()
            Files.isSymbolicLink(path) &&
                runCatching { path.parent?.toRealPath()?.startsWith(canonicalRoot) == true }.getOrDefault(false)
        }?.let { return it.second }
        return "/bin/sh"
    }

    /**
     * 本会话实际会挂载的共享源：名称合法、路径未被限制、源目录当前可读。
     * 公共存储下的源依赖 [publicStorageGranted]，撤销授权后不再挂载但配置保留。
     */
    internal fun mountableSharedMounts(
        sharedMounts: List<SharedFolderMount>,
        publicStorageGranted: Boolean,
        sourceAvailable: (String) -> Boolean = { File(it).isDirectory && File(it).canRead() },
    ): List<SharedFolderMount> = sharedMounts.filter {
        SharedFolderMounts.validateName(it.name, emptyList()) == null &&
            permittedSharedSource(it.sourcePath, publicStorageGranted) &&
            sourceAvailable(it.sourcePath)
    }

    internal fun permittedSharedSource(path: String, publicStorageGranted: Boolean): Boolean {
        // 路径受限判定用于每次挂载与路径换算；词法路径与符号链接解析结果都要过一遍：
        // 只要其中一种形式指向公共存储就按未授权处理，解析失败或宿主差异不能让路径被放行。
        val file = File(path)
        val candidates = buildList {
            add(file.path)
            add(file.absolutePath)
            runCatching { file.canonicalPath }.getOrNull()?.let(::add)
        }
        val publicPath = candidates.any(::isPublicStoragePath)
        return !publicPath || publicStorageGranted
    }

    /** 公共存储及其别名（/sdcard、/storage、/mnt/media_rw 等）的宿主路径前缀。 */
    private fun isPublicStoragePath(path: String): Boolean {
        val normalized = path.replace('\\', '/')
        return normalized == "/sdcard" || normalized.startsWith("/sdcard/") ||
            normalized == "/storage" || normalized.startsWith("/storage/") ||
            normalized == "/mnt/media_rw" || normalized.startsWith("/mnt/media_rw/") ||
            normalized.startsWith("/mnt/runtime/") || normalized.startsWith("/mnt/user/")
    }

}
