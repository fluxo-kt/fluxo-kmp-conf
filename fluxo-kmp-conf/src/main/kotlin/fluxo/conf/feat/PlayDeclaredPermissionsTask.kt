package fluxo.conf.feat

import groovy.json.JsonOutput
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Element

/**
 * Finds permissions in an app variant's merged manifest that Google Play accepts only with a
 * Play Console declaration, and writes each one the consumer hasn't acknowledged
 * (`playDeclaredPermissions`) as a SARIF result for the root `mergeLintSarif` verdict.
 *
 * Why: such a permission often arrives from an SDK's manifest, never written by the app, and Play
 * then rejects or removes the release at review, long after the build passed. The merged manifest
 * is the one place that shows what Play will see. Android Lint already covers the rest of the
 * policy (targetSdk deadlines, `HardcodedDebugMode`, `QueryAllPackagesPermission`, Play SDK Index),
 * so this check holds only the declaration-form permissions Lint has no issue for. It writes a
 * report instead of failing, so every variant and module is judged before the one failure.
 */
@CacheableTask
internal abstract class PlayDeclaredPermissionsTask : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    @get:Input
    abstract val declared: SetProperty<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val found = sensitivePermissions(mergedManifest.get().asFile.readText())
        val acknowledged = declared.get()
        val results = (found - acknowledged).map { (permission, source) ->
            mapOf(
                "ruleId" to RULE_ID,
                "level" to "error",
                "message" to mapOf(
                    "text" to "$permission (${source.policy}) needs a Play Console declaration, " +
                        "or Play rejects the release (${source.url}). Submit it under " +
                        "App content > Sensitive app permissions, then add \"$permission\" to " +
                        "playDeclaredPermissions; or, if the app doesn't need it, remove it " +
                        "with tools:node=\"remove\" (it may come from a dependency's manifest).",
                ),
                "locations" to listOf(
                    mapOf(
                        "physicalLocation" to mapOf(
                            "artifactLocation" to mapOf("uri" to name),
                            "region" to mapOf("startLine" to 1),
                        ),
                    ),
                ),
            )
        }
        val sarif = mapOf(
            "version" to "2.1.0",
            "runs" to listOf(
                mapOf(
                    "tool" to mapOf(
                        "driver" to mapOf(
                            "name" to "FluxoKMPConf",
                            "rules" to listOf(mapOf("id" to RULE_ID)),
                        ),
                    ),
                    "results" to results,
                ),
            ),
        )
        report.get().asFile.writeText(JsonOutput.toJson(sarif))
    }

    internal companion object {
        const val RULE_ID = "PlayDeclaredPermission"
    }
}

/** A Play policy that gates permissions behind a declaration, with the page that states it. */
internal enum class PlayPolicy(val policy: String, val url: String) {
    BACKGROUND_LOCATION(
        "background location",
        "https://support.google.com/googleplay/android-developer/answer/9799150",
    ),
    FINE_LOCATION(
        "precise location, declaration required from 2027-01-27",
        "https://support.google.com/googleplay/android-developer/answer/16909972",
    ),
    SMS_CALL_LOG(
        "SMS or Call Log group",
        "https://support.google.com/googleplay/android-developer/answer/10208820",
    ),
    ALL_FILES(
        "All files access",
        "https://support.google.com/googleplay/android-developer/answer/10467955",
    ),
    SENSITIVE(
        "sensitive permission or API",
        "https://support.google.com/googleplay/android-developer/answer/16558241",
    ),
}

/**
 * The declaration-form permissions, read 2026-11-28 from the pages each [PlayPolicy] links.
 * Policy facts, not derivable from any toolchain: update with the policy pages.
 * `QUERY_ALL_PACKAGES` is absent on purpose: Lint's `QueryAllPackagesPermission` reports it.
 */
private val DECLARATION_PERMISSIONS: Map<String, PlayPolicy> = buildMap {
    put("android.permission.ACCESS_BACKGROUND_LOCATION", PlayPolicy.BACKGROUND_LOCATION)
    put("android.permission.ACCESS_FINE_LOCATION", PlayPolicy.FINE_LOCATION)
    for (p in listOf(
        "READ_SMS", "SEND_SMS", "WRITE_SMS", "RECEIVE_SMS", "RECEIVE_WAP_PUSH", "RECEIVE_MMS",
        "READ_CALL_LOG", "WRITE_CALL_LOG", "PROCESS_OUTGOING_CALLS",
    )) {
        put("android.permission.$p", PlayPolicy.SMS_CALL_LOG)
    }
    put("android.permission.MANAGE_EXTERNAL_STORAGE", PlayPolicy.ALL_FILES)
    put("android.permission.REQUEST_INSTALL_PACKAGES", PlayPolicy.SENSITIVE)
    put("android.permission.BIND_ACCESSIBILITY_SERVICE", PlayPolicy.SENSITIVE)
}

/** Health Connect data permissions all share this prefix and the declaration requirement. */
private const val HEALTH_PREFIX = "android.permission.health."

private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

/**
 * Declaration-form permissions in a merged manifest: requested ones (`uses-permission`, also the
 * `-sdk-23` form) and the accessibility binding, which appears as a service's `android:permission`.
 */
internal fun sensitivePermissions(manifestXml: String): Map<String, PlayPolicy> {
    val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(manifestXml.byteInputStream())
    val names = sequenceOf("uses-permission", "uses-permission-sdk-23", SERVICE)
        .flatMap { tag ->
            val nodes = doc.getElementsByTagName(tag)
            (0 until nodes.length).asSequence().map { nodes.item(it) as Element }
        }
        .map { it.getAttributeNS(ANDROID_NS, if (it.tagName == SERVICE) "permission" else "name") }
    return names.mapNotNull { name ->
        val policy = DECLARATION_PERMISSIONS[name]
            ?: PlayPolicy.SENSITIVE.takeIf { name.startsWith(HEALTH_PREFIX) }
        policy?.let { name to it }
    }.toMap()
}

private const val SERVICE = "service"
