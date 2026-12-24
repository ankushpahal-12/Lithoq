package app.platform.client.core.security.tamper

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.os.Build
import app.platform.client.core.network.NetworkEnvironmentConfig

/**
 * Classification of native library page-mapping & installer provenance for the running binary.
 */
enum class ProvenanceStatus {
    VERIFIED_STORE,
    SIDELOADED_UNVERIFIED,
    SPOOFED_INSTALLER,
    MANIFEST_NATIVE_EXTRACT_ENABLED
}

data class InstallProvenanceReport(
    val status: ProvenanceStatus,
    val isTrustedStoreInstall: Boolean,
    val isSpoofedOrShellInitiated: Boolean,
    val isNativeLibsPageMapped: Boolean,
    val installingPackageName: String?,
    val initiatingPackageName: String?,
    val originatingPackageName: String?,
    val packageSource: Int?,
    val warningSummary: String?
)

/**
 * Pure JVM evaluator for Android installer provenance (`InstallSourceInfo` + `FLAG_EXTRACT_NATIVE_LIBS`),
 * detecting sideloaded APKs, `adb install -i` installer spoofing, and repackaged manifests.
 */
object InstallProvenancePolicy {

    const val TRUSTED_PLAY_STORE_PACKAGE = "com.android.vending"
    val TRUSTED_STORE_PACKAGES = setOf(TRUSTED_PLAY_STORE_PACKAGE)

    // Matches android.content.pm.PackageInstaller.PACKAGE_SOURCE_* (API 33+)
    const val PACKAGE_SOURCE_UNSPECIFIED = 0
    const val PACKAGE_SOURCE_OTHER = 1
    const val PACKAGE_SOURCE_STORE = 2
    const val PACKAGE_SOURCE_LOCAL_FILE = 3
    const val PACKAGE_SOURCE_DOWNLOADED_FILE = 4

    // Matches android.content.pm.ApplicationInfo.FLAG_EXTRACT_NATIVE_LIBS
    const val FLAG_EXTRACT_NATIVE_LIBS = 0x10000000

    private const val SHELL_INSTALLER_PACKAGE = "com.android.shell"

    fun evaluateProvenance(
        installingPackageName: String?,
        initiatingPackageName: String?,
        originatingPackageName: String?,
        packageSource: Int?,
        isNativeLibsPageMapped: Boolean,
        sdkInt: Int
    ): InstallProvenanceReport {
        val installer = installingPackageName?.trim()?.takeIf { it.isNotEmpty() }
        val initiator = initiatingPackageName?.trim()?.takeIf { it.isNotEmpty() }
        val originator = originatingPackageName?.trim()?.takeIf { it.isNotEmpty() }

        if (!isNativeLibsPageMapped) {
            return InstallProvenanceReport(
                status = ProvenanceStatus.MANIFEST_NATIVE_EXTRACT_ENABLED,
                isTrustedStoreInstall = false,
                isSpoofedOrShellInitiated = false,
                isNativeLibsPageMapped = false,
                installingPackageName = installer,
                initiatingPackageName = initiator,
                originatingPackageName = originator,
                packageSource = packageSource,
                warningSummary = "Native libraries configured for writable disk extraction instead of direct APK mmap (possible APK repackaging)"
            )
        }

        val hasTrustedInstallerName = installer in TRUSTED_STORE_PACKAGES
        val hasShellOrMismatchInitiator = sdkInt >= Build.VERSION_CODES.R &&
            hasTrustedInstallerName &&
            initiator != null &&
            initiator !in TRUSTED_STORE_PACKAGES
        val hasOriginatingMismatch = sdkInt >= Build.VERSION_CODES.R &&
            hasTrustedInstallerName &&
            originator != null &&
            originator !in TRUSTED_STORE_PACKAGES
        val hasNonStorePackageSource = sdkInt >= Build.VERSION_CODES.TIRAMISU &&
            hasTrustedInstallerName &&
            packageSource != null &&
            packageSource != PACKAGE_SOURCE_UNSPECIFIED &&
            packageSource != PACKAGE_SOURCE_STORE

        if (hasShellOrMismatchInitiator || hasOriginatingMismatch || hasNonStorePackageSource) {
            val spoofDetail = if (initiator == SHELL_INSTALLER_PACKAGE) {
                "Installer metadata claims Play Store while initiated by ADB shell ($initiator)"
            } else {
                "Installer metadata mismatch (installer=$installer initiator=$initiator originator=$originator source=$packageSource)"
            }
            return InstallProvenanceReport(
                status = ProvenanceStatus.SPOOFED_INSTALLER,
                isTrustedStoreInstall = false,
                isSpoofedOrShellInitiated = true,
                isNativeLibsPageMapped = true,
                installingPackageName = installer,
                initiatingPackageName = initiator,
                originatingPackageName = originator,
                packageSource = packageSource,
                warningSummary = spoofDetail
            )
        }

        if (hasTrustedInstallerName) {
            return InstallProvenanceReport(
                status = ProvenanceStatus.VERIFIED_STORE,
                isTrustedStoreInstall = true,
                isSpoofedOrShellInitiated = false,
                isNativeLibsPageMapped = true,
                installingPackageName = installer,
                initiatingPackageName = initiator,
                originatingPackageName = originator,
                packageSource = packageSource,
                warningSummary = null
            )
        }

        val label = installer ?: initiator ?: "direct/adb"
        return InstallProvenanceReport(
            status = ProvenanceStatus.SIDELOADED_UNVERIFIED,
            isTrustedStoreInstall = false,
            isSpoofedOrShellInitiated = initiator == SHELL_INSTALLER_PACKAGE,
            isNativeLibsPageMapped = true,
            installingPackageName = installer,
            initiatingPackageName = initiator,
            originatingPackageName = originator,
            packageSource = packageSource,
            warningSummary = "Unauthorized or sideloaded install source detected ($label)"
        )
    }
}

/**
 * Runtime inspector verifying `android:extractNativeLibs="false"` (`FLAG_EXTRACT_NATIVE_LIBS == 0`)
 * and OS [android.content.pm.InstallSourceInfo] provenance via [android.content.pm.PackageManager].
 */
object InstallSourceProvenanceGuard {

    fun isStrictStoreProvenanceRequired(context: Context): Boolean {
        val raw = runCatching {
            context.getString(app.platform.client.R.string.lithoq_require_trusted_store_install).trim().lowercase()
        }.getOrNull().orEmpty()
        return raw == "true" || raw == "1" || raw == "yes"
    }

    fun evaluate(context: Context): InstallProvenanceReport {
        val appInfo = runCatching { context.applicationInfo }.getOrNull()
        val nativeLibsPageMapped = appInfo == null ||
            (appInfo.flags and ApplicationInfo.FLAG_EXTRACT_NATIVE_LIBS) == 0

        val pm = context.packageManager
        val packageName = context.packageName

        var installingPkg: String? = null
        var initiatingPkg: String? = null
        var originatingPkg: String? = null
        var pkgSource: Int? = null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val info = pm.getInstallSourceInfo(packageName)
                installingPkg = info.installingPackageName
                initiatingPkg = info.initiatingPackageName
                originatingPkg = info.originatingPackageName
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pkgSource = info.packageSource
                }
            }.onFailure {
                @Suppress("DEPRECATION")
                installingPkg = runCatching { pm.getInstallerPackageName(packageName) }.getOrNull()
            }
        } else {
            @Suppress("DEPRECATION")
            installingPkg = runCatching { pm.getInstallerPackageName(packageName) }.getOrNull()
        }

        // Cross-check PACKAGE_SOURCE constants remain aligned in Android 13+ compilation
        if (pkgSource == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pkgSource = PackageInstaller.PACKAGE_SOURCE_UNSPECIFIED
        }

        return InstallProvenancePolicy.evaluateProvenance(
            installingPackageName = installingPkg,
            initiatingPackageName = initiatingPkg,
            originatingPackageName = originatingPkg,
            packageSource = pkgSource,
            isNativeLibsPageMapped = nativeLibsPageMapped,
            sdkInt = Build.VERSION.SDK_INT
        )
    }

    /**
     * Enforces native APK page-mapping integrity in non-debug builds and, when
     * `LITHOQ_REQUIRE_TRUSTED_STORE_INSTALL=true`, rejects sideloaded/spoofed installers.
     */
    fun assertTrustedBinaryPackaging(context: Context) {
        if (NetworkEnvironmentConfig.isDebugBuild) {
            return
        }
        val report = evaluate(context)
        if (!report.isNativeLibsPageMapped) {
            throw SecurityException(
                report.warningSummary
                    ?: "Refusing modified binary with extractNativeLibs=true in release build."
            )
        }
        if (isStrictStoreProvenanceRequired(context) && !report.isTrustedStoreInstall) {
            throw SecurityException(
                report.warningSummary
                    ?: "Refusing release binary installed outside verified store provenance."
            )
        }
    }
}
