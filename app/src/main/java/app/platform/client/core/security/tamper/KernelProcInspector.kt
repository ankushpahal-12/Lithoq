package app.platform.client.core.security.tamper

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.lang.reflect.Modifier
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

/**
 * Low-level kernel `/proc`, POSIX syscall (`android.system.Os`), and ART VM hook inspector.
 *
 * Designed to look beneath standard Java SDK wrappers (`Debug.isDebuggerConnected()`,
 * `java.io.File`, `ConnectivityManager`, `NetworkInterface`, `PackageManager`) that are
 * routinely hooked by Frida / Xposed / LSPosed / MagiskHide modules.
 */
object KernelProcInspector {

    interface ProcBackend {
        fun readText(path: String, maxBytes: Int = 512 * 1024): String?
        fun listEntries(dirPath: String): List<String>
        fun readLink(path: String): String?
        fun accessExists(path: String): Boolean
    }

    @Volatile
    internal var backendOverrideForTests: ProcBackend? = null

    private val posixBackend = object : ProcBackend {
        override fun readText(path: String, maxBytes: Int): String? {
            return try {
                val fd = Os.open(path, OsConstants.O_RDONLY, 0)
                try {
                    val buf = ByteBuffer.allocate(8192)
                    val out = java.io.ByteArrayOutputStream()
                    while (out.size() < maxBytes) {
                        buf.clear()
                        val n = Os.read(fd, buf)
                        if (n <= 0) break
                        val toCopy = minOf(n, maxBytes - out.size())
                        out.write(buf.array(), 0, toCopy)
                    }
                    String(out.toByteArray(), StandardCharsets.UTF_8)
                } finally {
                    try {
                        Os.close(fd)
                    } catch (_: Throwable) {}
                }
            } catch (_: Throwable) {
                null
            }
        }

        override fun listEntries(dirPath: String): List<String> {
            return try {
                File(dirPath).list()?.toList() ?: emptyList()
            } catch (_: Throwable) {
                emptyList()
            }
        }

        override fun readLink(path: String): String? {
            return try {
                Os.readlink(path)
            } catch (_: Throwable) {
                null
            }
        }

        override fun accessExists(path: String): Boolean {
            return try {
                Os.access(path, OsConstants.F_OK)
            } catch (_: LinkageError) {
                false
            } catch (_: RuntimeException) {
                false
            } catch (_: Throwable) {
                false
            }
        }
    }

    private fun backend(): ProcBackend = backendOverrideForTests ?: posixBackend

    data class KernelTamperFindings(
        val maxTracerPid: Int,
        val suspiciousParentProcess: String?,
        val hookMappingHits: List<String>,
        val anonymousRwxHits: List<String>,
        val suspiciousThreadNames: List<String>,
        val suspiciousFdTargets: List<String>,
        val suspiciousMounts: List<String>,
        val suspiciousDebugTcpPorts: List<Int>,
        val artHookedMethods: List<String>,
        val hookStackOrLoaderHits: List<String>
    ) {
        val isDebuggerOrTracerDetected: Boolean
            get() = maxTracerPid > 0 || suspiciousParentProcess != null

        val isHookOrFridaDetected: Boolean
            get() = hookMappingHits.isNotEmpty() ||
                suspiciousThreadNames.isNotEmpty() ||
                suspiciousFdTargets.isNotEmpty() ||
                suspiciousDebugTcpPorts.isNotEmpty() ||
                artHookedMethods.isNotEmpty() ||
                hookStackOrLoaderHits.isNotEmpty()

        val isRootMountDetected: Boolean
            get() = suspiciousMounts.isNotEmpty()

        val isMemoryTampered: Boolean
            get() = anonymousRwxHits.isNotEmpty()
    }

    data class KernelNetworkFindings(
        val vpnInterfaces: List<String>,
        val usbInterfaces: List<String>,
        val localMitmProxyPorts: List<Int>,
        val adbForwardPorts: List<Int>
    )

    private val HOOK_KEYWORDS = arrayOf(
        "frida",
        "gadget",
        "xposed",
        "lsposed",
        "edxposed",
        "zygisk",
        "riru",
        "lsplant",
        "substrate",
        "cydia",
        "sandhook",
        "whale",
        "dobby",
        "epic",
        "pine"
    )

    private val FRIDA_THREAD_NAMES = arrayOf(
        "gum-js-loop",
        "pool-frida",
        "frida-helper",
        "linjector",
        "gmain",
        "gdbus",
        "lspd"
    )

    private val SUSPICIOUS_DEBUGGER_PARENTS = arrayOf(
        "gdb",
        "lldb",
        "strace",
        "frida",
        "valgrind"
    )

    private val ROOT_MOUNT_KEYWORDS = arrayOf(
        "magisk",
        "kernelsu",
        "apatch",
        "zygisk",
        "/data/adb/"
    )

    private val SUSPICIOUS_DEBUG_TCP_PORTS = setOf(27042, 27043, 23946)
    private val SUSPICIOUS_MITM_PROXY_PORTS = setOf(8080, 8888, 8889, 9001, 3128)
    private val KNOWN_BENIGN_SOCKS_PORTS = setOf(9050, 47351)

    fun readMaxTracerPidAcrossAllTasks(): Int {
        val b = backend()
        var maxTracer = parseTracerPid(b.readText("/proc/self/status", 32 * 1024))
        for (tid in b.listEntries("/proc/self/task")) {
            if (tid.all { it.isDigit() }) {
                val t = parseTracerPid(b.readText("/proc/self/task/$tid/status", 16 * 1024))
                if (t > maxTracer) maxTracer = t
            }
        }
        return maxTracer
    }

    fun checkSuspiciousParentProcess(): String? {
        val b = backend()
        val selfStatus = b.readText("/proc/self/status", 32 * 1024) ?: return null
        val ppid = parseIntField(selfStatus, "PPid:") ?: return null
        if (ppid <= 1) return null
        val comm = b.readText("/proc/$ppid/comm", 256)?.trim()?.lowercase().orEmpty()
        val cmdline = b.readText("/proc/$ppid/cmdline", 1024)
            ?.replace('\u0000', ' ')
            ?.trim()
            ?.lowercase()
            .orEmpty()
        for (dbg in SUSPICIOUS_DEBUGGER_PARENTS) {
            if (comm.contains(dbg) || cmdline.contains(dbg)) {
                return "$dbg (ppid=$ppid)"
            }
        }
        return null
    }

    fun pathExistsViaPosixAccess(path: String): Boolean {
        return backend().accessExists(path)
    }

    fun inspectTamperSignals(protectedClasses: Array<Class<*>>): KernelTamperFindings {
        val b = backend()

        val maxTracer = readMaxTracerPidAcrossAllTasks()
        val suspiciousParent = checkSuspiciousParentProcess()

        val hookMappingHits = linkedSetOf<String>()
        val anonRwxHits = linkedSetOf<String>()
        val mapsText = b.readText("/proc/self/maps", 1024 * 1024)
        if (!mapsText.isNullOrEmpty()) {
            for (line in mapsText.lineSequence()) {
                val lower = line.lowercase()
                for (kw in HOOK_KEYWORDS) {
                    if (lower.contains(kw)) {
                        hookMappingHits.add(kw)
                    }
                }
                if (isSuspiciousExecutableMapping(line)) {
                    anonRwxHits.add(formatSuspiciousMappingLabel(line))
                }
            }
        }

        val suspiciousThreads = linkedSetOf<String>()
        for (tid in b.listEntries("/proc/self/task")) {
            if (!tid.all { it.isDigit() }) continue
            val comm = b.readText("/proc/self/task/$tid/comm", 256)?.trim()?.lowercase().orEmpty()
            if (comm.isEmpty()) continue
            for (threadName in FRIDA_THREAD_NAMES) {
                if (comm.contains(threadName)) {
                    suspiciousThreads.add(comm)
                }
            }
        }

        val suspiciousFdTargets = linkedSetOf<String>()
        for (fdName in b.listEntries("/proc/self/fd")) {
            val target = b.readLink("/proc/self/fd/$fdName")?.lowercase() ?: continue
            for (kw in HOOK_KEYWORDS) {
                if (target.contains(kw)) {
                    suspiciousFdTargets.add("$fdName->$kw")
                }
            }
            if (target.contains("/data/local/tmp/") && target.endsWith(".so")) {
                suspiciousFdTargets.add("$fdName->tmp-so")
            }
        }

        val suspiciousMounts = linkedSetOf<String>()
        val mountsText = b.readText("/proc/self/mounts", 256 * 1024)
        if (!mountsText.isNullOrEmpty()) {
            for (line in mountsText.lineSequence()) {
                val lower = line.lowercase()
                for (kw in ROOT_MOUNT_KEYWORDS) {   
                    if (lower.contains(kw)) {
                        suspiciousMounts.add(kw)
                    }
                }
                if (lower.startsWith("overlay /system") || lower.startsWith("overlay /vendor")) {
                    suspiciousMounts.add("overlay-system")
                }
            }
        }

        val listeningPorts = parseListeningLocalPorts()
        val suspiciousDebugPorts = listeningPorts.filter { it in SUSPICIOUS_DEBUG_TCP_PORTS }.sorted()

        val artHookedMethods = detectArtNativeMethodHooks(*protectedClasses)
        val hookStackOrLoaders = detectHookClassLoadersAndStack()

        return KernelTamperFindings(
            maxTracerPid = maxTracer,
            suspiciousParentProcess = suspiciousParent,
            hookMappingHits = hookMappingHits.toList(),
            anonymousRwxHits = anonRwxHits.take(5),
            suspiciousThreadNames = suspiciousThreads.toList(),
            suspiciousFdTargets = suspiciousFdTargets.take(5),
            suspiciousMounts = suspiciousMounts.toList(),
            suspiciousDebugTcpPorts = suspiciousDebugPorts,
            artHookedMethods = artHookedMethods.take(5),
            hookStackOrLoaderHits = hookStackOrLoaders.take(5)
        )
    }

    fun inspectKernelNetworkSignals(allowedTorPorts: Set<Int> = KNOWN_BENIGN_SOCKS_PORTS): KernelNetworkFindings {
        val b = backend()
        val vpnInterfaces = linkedSetOf<String>()
        val usbInterfaces = linkedSetOf<String>()

        fun classifyIface(rawName: String) {
            val name = rawName.trim().lowercase()
            if (name.isEmpty()) return
            if (name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("wg") ||
                name.startsWith("utun") || name.startsWith("ipsec") || name.startsWith("tap")
            ) {
                vpnInterfaces.add(rawName.trim())
            }
            if (name.startsWith("rndis") || name.startsWith("usb") || name.startsWith("ncm")) {
                usbInterfaces.add(rawName.trim())
            }
        }

        val routeText = b.readText("/proc/net/route", 64 * 1024)
        if (!routeText.isNullOrEmpty()) {
            for (line in routeText.lineSequence().drop(1)) {
                val cols = line.trim().split(Regex("\\s+"))
                if (cols.isNotEmpty()) {
                    classifyIface(cols[0])
                }
            }
        }

        val devText = b.readText("/proc/net/dev", 64 * 1024)
        if (!devText.isNullOrEmpty()) {
            for (line in devText.lineSequence().drop(2)) {
                val colonIdx = line.indexOf(':')
                if (colonIdx > 0) {
                    val iface = line.substring(0, colonIdx).trim()
                    val counters = line.substring(colonIdx + 1).trim().split(Regex("\\s+"))
                    val rxBytes = counters.firstOrNull()?.toLongOrNull() ?: 0L
                    val txBytes = counters.getOrNull(8)?.toLongOrNull() ?: 0L
                    if (rxBytes > 0L || txBytes > 0L) {
                        classifyIface(iface)
                    }
                }
            }
        }

        val listeners = parseListeningLocalPorts()
        val mitmProxyPorts = listeners
            .filter { it in SUSPICIOUS_MITM_PROXY_PORTS && it !in allowedTorPorts }
            .sorted()
        val adbForwardPorts = listeners
            .filter { it == 5037 }
            .sorted()

        return KernelNetworkFindings(
            vpnInterfaces = vpnInterfaces.toList(),
            usbInterfaces = usbInterfaces.toList(),
            localMitmProxyPorts = mitmProxyPorts,
            adbForwardPorts = adbForwardPorts
        )
    }

    internal fun detectArtNativeMethodHooks(vararg classes: Class<*>): List<String> {
        val hooked = mutableListOf<String>()
        for (clazz in classes) {
            try {
                for (method in clazz.declaredMethods) {
                    if (!method.isSynthetic && Modifier.isNative(method.modifiers)) {
                        hooked.add("${clazz.simpleName}.${method.name}")
                    }
                }
            } catch (_: Throwable) {}
        }
        return hooked
    }

    private fun detectHookClassLoadersAndStack(): List<String> {
        val hits = linkedSetOf<String>()
        val trace = Thread.currentThread().stackTrace
        for (frame in trace) {
            val cls = frame.className.lowercase()
            if (cls.contains("xposed") || cls.contains("lsposed") || cls.contains("lsplant") ||
                cls.contains("edhooker") || cls.contains("sandhook") || cls.contains("frida")
            ) {
                hits.add(frame.className)
            }
        }
        var cl: ClassLoader? = KernelProcInspector::class.java.classLoader
        var depth = 0
        while (cl != null && depth < 8) {
            val name = cl.javaClass.name.lowercase()
            if (name.contains("xposed") || name.contains("lsposed") || name.contains("edhooker") ||
                name.contains("frida")
            ) {
                hits.add(cl.javaClass.name)
            }
            cl = cl.parent
            depth++
        }
        return hits.toList()
    }

    private fun parseListeningLocalPorts(): Set<Int> {
        val b = backend()
        val ports = linkedSetOf<Int>()
        for (path in arrayOf("/proc/net/tcp", "/proc/net/tcp6")) {
            val text = b.readText(path, 256 * 1024) ?: continue
            for (line in text.lineSequence().drop(1)) {
                val cols = line.trim().split(Regex("\\s+"))
                if (cols.size < 4) continue
                // State "0A" == TCP_LISTEN
                if (!cols[3].equals("0A", ignoreCase = true)) continue
                val localAddrPort = cols[1].split(':')
                if (localAddrPort.size != 2) continue
                val port = localAddrPort[1].toIntOrNull(16) ?: continue
                ports.add(port)
            }
        }
        return ports
    }

    internal fun isSuspiciousExecutableMapping(mapLine: String): Boolean {
        val cols = mapLine.trim().split(Regex("\\s+"), limit = 6)
        if (cols.size < 2) return false
        val perms = cols[1]
        val isExec = perms.length >= 3 && perms[2] == 'x'
        if (!isExec) return false
        val isWriteExec = perms.length >= 2 && perms[1] == 'w'
        val path = cols.getOrNull(5).orEmpty()
        val lowerPath = path.lowercase()

        if (lowerPath.startsWith("/data/local/tmp/") ||
            lowerPath.startsWith("/dev/shm/") ||
            lowerPath.startsWith("/sdcard/") ||
            lowerPath.startsWith("/storage/emulated/")
        ) {
            return true
        }
        // Android 10+ ART legitimately maps executable JIT code via /memfd:jit-cache and /memfd:jit-zygote-cache.
        if (lowerPath.contains("memfd:") && !isAllowlistedRuntimeExecPath(lowerPath)) {
            return true
        }
        if (isWriteExec && !isAllowlistedRuntimeExecPath(lowerPath)) {
            return true
        }
        return false
    }

    private fun isAllowlistedRuntimeExecPath(lowerPath: String): Boolean =
        lowerPath.contains("jit-cache") ||
            lowerPath.contains("jit-zygote-cache") ||
            lowerPath.contains("dalvik-jit") ||
            lowerPath.contains("[anon:dalvik-") ||
            lowerPath.contains("v8") ||
            lowerPath.contains("webview") ||
            lowerPath.contains("chromium") ||
            lowerPath.contains("libmonochrome") ||
            lowerPath.contains("kgsl") ||
            lowerPath.contains("/dev/mali") ||
            lowerPath.contains("[anon:mali")

    private fun formatSuspiciousMappingLabel(mapLine: String): String {
        val cols = mapLine.trim().split(Regex("\\s+"), limit = 6)
        val perms = cols.getOrNull(1).orEmpty().ifBlank { "?" }
        val rawPath = cols.getOrNull(5)?.trim().orEmpty()
        val label = if (rawPath.isBlank()) "<anonymous>" else rawPath.take(48)
        return "$perms:$label"
    }

    private fun parseTracerPid(statusText: String?): Int {
        return parseIntField(statusText, "TracerPid:") ?: 0
    }

    private fun parseIntField(statusText: String?, prefix: String): Int? {
        if (statusText.isNullOrEmpty()) return null
        for (line in statusText.lineSequence()) {
            if (line.startsWith(prefix)) {
                return line.substring(prefix.length).trim().toIntOrNull()
            }
        }
        return null
    }
}
