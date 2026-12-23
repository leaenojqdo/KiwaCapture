package io.github.leaenojqdo.kiwacapture.engine

import io.github.leaenojqdo.kiwacapture.BuildConfig
import java.io.Closeable
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

class EngineUnavailableException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

data class EngineBridgeStatus(
    val aarBundledAtBuild: Boolean,
    val runtimeClassFound: Boolean,
    val resolvedClassName: String?
)

/**
 * Direct Kotlin interface mirroring the exact 15 exported functions of Go package `engine`.
 */
interface EngineBackend : Closeable {
    fun start()
    fun addChannel(channelJson: String)
    fun updateChannel(channelJson: String)
    fun setChannelEnabled(channelId: String, enabled: Boolean)
    fun startRecording(channelId: String)
    fun stopRecording(channelId: String)
    fun removeChannel(channelId: String)
    fun getSnapshotJson(): String
    fun drainEventsJson(): String
    fun getCompletedFilesJson(): String
    fun deleteCompletedFile(name: String, expectedSize: Long, expectedModifiedAt: Long)
    fun getRecoveryFilesJson(): String
    fun deleteRecoveryFile(name: String, expectedSize: Long, expectedModifiedAt: Long)
    fun supportsBrowserRecovery(): Boolean = false
    fun submitBrowserRecoveryJson(recoveryJson: String) {
        throw UnsupportedOperationException(
            "Este KiwaCaptureEngine.aar no incluye SubmitBrowserRecoveryJSON; recompila el AAR desde el motor actualizado."
        )
    }
    fun supportsBrowserSessions(): Boolean = false
    fun updateBrowserSessionCookiesJson(sessionsJson: String) {
        throw UnsupportedOperationException("El motor Go no admite sesiones WebView.")
    }
    override fun close()
}

fun interface EngineFactory {
    fun create(configJson: String): EngineBackend
}

/**
 * Binds to the real gomobile AAR (`KiwaCaptureEngine.aar`, generated with
 * `-javapkg=com.kiwacapture.engine`). Does NOT simulate or mock recording when
 * the AAR is absent; instead throws [EngineUnavailableException].
 *
 * The candidate class lookup handles both gomobile naming conventions:
 * - `com.kiwacapture.engine.engine.Engine` (when gobind appends the Go package name)
 * - `com.kiwacapture.engine.Engine` (single-package binding layout)
 */
object GomobileEngineFactory : EngineFactory {
    private val candidateClasses = listOf(
        "com.kiwacapture.engine.engine.Engine",
        "com.kiwacapture.engine.Engine"
    )

    fun probe(): EngineBridgeStatus {
        val resolved = resolveEngineClass()
        return EngineBridgeStatus(
            aarBundledAtBuild = BuildConfig.ENGINE_AAR_BUNDLED,
            runtimeClassFound = resolved != null,
            resolvedClassName = resolved?.name
        )
    }

    override fun create(configJson: String): EngineBackend {
        val engineClass = resolveEngineClass()
            ?: throw EngineUnavailableException(
                "KiwaCaptureEngine.aar no está presente en esta compilación. " +
                    "Descarga el artefacto KiwaCaptureEngine-ARM64-AAR desde GitHub Actions " +
                    "(o ejecuta el workflow android-release.yml) e intégralo en app/libs/KiwaCaptureEngine.aar."
            )

        val instance = try {
            val factoryMethod = findStaticFactory(engineClass)
                ?: throw EngineUnavailableException(
                    "No se encontró el método estático newEngine(String) en ${engineClass.name}. " +
                        "Revisa el classes.jar del AAR con javap."
                )
            factoryMethod.invoke(null, configJson)
                ?: throw EngineUnavailableException("newEngine devolvió null.")
        } catch (ex: InvocationTargetException) {
            throw (ex.targetException ?: ex)
        }

        return ReflectiveGomobileBackend(instance)
    }

    private fun resolveEngineClass(): Class<*>? {
        for (name in candidateClasses) {
            val found = runCatching { Class.forName(name) }.getOrNull()
            if (found != null) return found
        }
        return null
    }

    private fun findStaticFactory(cls: Class<*>): Method? {
        return runCatching {
            cls.getMethod("newEngine", String::class.java)
        }.getOrNull() ?: runCatching {
            cls.getMethod("NewEngine", String::class.java)
        }.getOrNull()
    }
}

private class ReflectiveGomobileBackend(private val instance: Any) : EngineBackend {
    private val cls: Class<*> = instance.javaClass

    private val startMethod = requireMethod("start")
    private val addChannelMethod = requireMethod("addChannel", String::class.java)
    private val updateChannelMethod = requireMethod("updateChannel", String::class.java)
    private val setChannelEnabledMethod = requireMethod("setChannelEnabled", String::class.java, Boolean::class.javaPrimitiveType!!)
    private val startRecordingMethod = requireMethod("startRecording", String::class.java)
    private val stopRecordingMethod = requireMethod("stopRecording", String::class.java)
    private val removeChannelMethod = requireMethod("removeChannel", String::class.java)
    private val getSnapshotMethod = requireMethod("getSnapshotJSON")
    private val drainEventsMethod = requireMethod("drainEventsJSON")
    private val getCompletedFilesMethod = requireMethod("getCompletedFilesJSON")
    private val deleteCompletedFileMethod = requireMethod(
        "deleteCompletedFile",
        String::class.java,
        Long::class.javaPrimitiveType!!,
        Long::class.javaPrimitiveType!!
    )
    private val getRecoveryFilesMethod = requireMethod("getRecoveryFilesJSON")
    private val deleteRecoveryFileMethod = requireMethod(
        "deleteRecoveryFile",
        String::class.java,
        Long::class.javaPrimitiveType!!,
        Long::class.javaPrimitiveType!!
    )
    private val submitBrowserRecoveryMethod: Method? = findOptionalMethod("submitBrowserRecoveryJSON", String::class.java)
    private val updateBrowserSessionsMethod: Method? =
        findOptionalMethod("updateBrowserSessionCookiesJSON", String::class.java)
    private val closeMethod = requireMethod("close")

    override fun start() {
        invokeVoid(startMethod)
    }

    override fun addChannel(channelJson: String) {
        invokeVoid(addChannelMethod, channelJson)
    }

    override fun updateChannel(channelJson: String) {
        invokeVoid(updateChannelMethod, channelJson)
    }

    override fun setChannelEnabled(channelId: String, enabled: Boolean) {
        invokeVoid(setChannelEnabledMethod, channelId, enabled)
    }

    override fun startRecording(channelId: String) {
        invokeVoid(startRecordingMethod, channelId)
    }

    override fun stopRecording(channelId: String) {
        invokeVoid(stopRecordingMethod, channelId)
    }

    override fun removeChannel(channelId: String) {
        invokeVoid(removeChannelMethod, channelId)
    }

    override fun getSnapshotJson(): String {
        return invokeString(getSnapshotMethod)
    }

    override fun drainEventsJson(): String {
        return invokeString(drainEventsMethod)
    }

    override fun getCompletedFilesJson(): String {
        return invokeString(getCompletedFilesMethod)
    }

    override fun deleteCompletedFile(name: String, expectedSize: Long, expectedModifiedAt: Long) {
        invokeVoid(deleteCompletedFileMethod, name, expectedSize, expectedModifiedAt)
    }

    override fun getRecoveryFilesJson(): String {
        return invokeString(getRecoveryFilesMethod)
    }

    override fun deleteRecoveryFile(name: String, expectedSize: Long, expectedModifiedAt: Long) {
        invokeVoid(deleteRecoveryFileMethod, name, expectedSize, expectedModifiedAt)
    }

    override fun supportsBrowserRecovery(): Boolean = submitBrowserRecoveryMethod != null

    override fun submitBrowserRecoveryJson(recoveryJson: String) {
        val method = submitBrowserRecoveryMethod ?: throw UnsupportedOperationException(
            "Este KiwaCaptureEngine.aar no incluye SubmitBrowserRecoveryJSON; recompila el AAR desde el motor actualizado."
        )
        invokeVoid(method, recoveryJson)
    }

    override fun supportsBrowserSessions(): Boolean = updateBrowserSessionsMethod != null

    override fun updateBrowserSessionCookiesJson(sessionsJson: String) {
        val method = updateBrowserSessionsMethod ?: throw UnsupportedOperationException(
            "El KiwaCaptureEngine.aar no incluye UpdateBrowserSessionCookiesJSON."
        )
        invokeVoid(method, sessionsJson)
    }

    override fun close() {
        invokeVoid(closeMethod)
    }

    private fun requireMethod(name: String, vararg params: Class<*>): Method {
        return findOptionalMethod(name, *params)
            ?: throw EngineUnavailableException(
                "Firma inesperada en ${cls.name}: falta el método $name(${params.joinToString { it.simpleName }})."
            )
    }

    private fun findOptionalMethod(name: String, vararg params: Class<*>): Method? {
        val altName = name.replaceFirstChar { it.uppercaseChar() }
        return runCatching { cls.getMethod(name, *params) }.getOrNull()
            ?: runCatching { cls.getMethod(altName, *params) }.getOrNull()
    }

    private fun invokeVoid(method: Method, vararg args: Any) {
        try {
            method.invoke(instance, *args)
        } catch (ex: InvocationTargetException) {
            throw (ex.targetException ?: ex)
        }
    }

    private fun invokeString(method: Method): String {
        return try {
            (method.invoke(instance) as? String).orEmpty()
        } catch (ex: InvocationTargetException) {
            throw (ex.targetException ?: ex)
        }
    }
}
