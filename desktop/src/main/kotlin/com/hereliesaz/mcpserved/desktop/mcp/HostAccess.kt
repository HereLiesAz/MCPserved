package com.hereliesaz.mcpserved.desktop.mcp

import com.hereliesaz.mcpserved.grant.SessionLog
import com.hereliesaz.mcpserved.service.Session
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Local authority for exactly one authenticated listener. File reads and
 * account-wide shell access are distinct grants, not application sandboxes.
 * All session transitions are serialized around the shared Android primitives.
 */
internal class HostAccess(
    initialScopes: Set<Scope>,
    private val nanoTime: () -> Long = System::nanoTime,
) : AutoCloseable {
    enum class Scope { OBSERVE, SHELL }

    private val session = Session()
    private val log = SessionLog()
    val state = session.state
    val entries = log.entries
    private val scopes = initialScopes.toMutableSet()
    private val startedAt = nanoTime()
    private var closed = false
    private var worker: Thread? = null
    private val reaper = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "mcpserved-host-session-reaper").apply { isDaemon = true }
    }.also { it.scheduleWithFixedDelay({ synchronized(this) { expireLocked() } }, 1, 1, TimeUnit.SECONDS) }

    /** Drop expired grants; interrupt the admitted worker when its session ends. */
    private fun expireLocked() {
        if (nanoTime() - startedAt >= TimeUnit.HOURS.toNanos(1)) {
            scopes.clear()
            session.end()
        }
        if (!session.reap()) worker?.takeIf { it != Thread.currentThread() }?.interrupt()
    }

    /** Open a bounded session only when the local operator has granted authority. */
    @Synchronized
    fun begin(ttl: Int): Session.State {
        expireLocked()
        if (closed || scopes.isEmpty() || worker != null || session.isActive) {
            log.record("session_begin", "This computer", denied = true, ok = false)
            error("No available local grant or a session is already active.")
        }
        return session.begin(ttl).also {
            log.record("session_begin", "This computer", denied = false, ok = true)
        }
    }

    /** End the session and interrupt its worker, without renewing grants. */
    @Synchronized
    fun end() {
        session.end()
        worker?.takeIf { it != Thread.currentThread() }?.interrupt()
        log.record("session_end", "This computer", denied = false, ok = true)
    }

    /** Revoke this listener's grants; only a fresh local start can grant again. */
    @Synchronized
    fun revoke() {
        scopes.clear()
        end()
        log.record("revoke_all", "This computer", denied = false, ok = true)
    }

    /**
     * Admit one operation at a time. A revoked or expired operation cannot renew
     * its session or return a successful result. Completed OS effects cannot be
     * undone. Only operation names and outcomes are recorded, never arguments.
     */
    fun execute(name: String, scope: Scope, action: () -> JsonObject): JsonObject {
        val id = synchronized(this) {
            expireLocked()
            val current = session.state.value
            if (closed || scope !in scopes || current == null || !session.isActive || worker != null) {
                log.record(name, "This computer", denied = true, ok = false)
                error("An active session and local $scope grant are required.")
            }
            worker = Thread.currentThread()
            current.id
        }
        try {
            check(!Thread.currentThread().isInterrupted) { "Local session was interrupted." }
            val result = action()
            return synchronized(this) {
                expireLocked()
                check(!closed && scope in scopes && session.state.value?.id == id && session.isActive) {
                    "The local session ended or the grant was revoked."
                }
                val ok = (result["isError"] as? JsonPrimitive)?.booleanOrNull == false
                if (ok) session.touch()
                log.record(name, "This computer", denied = false, ok = ok)
                result
            }
        } catch (e: Exception) {
            synchronized(this) { log.record(name, "This computer", denied = false, ok = false) }
            throw e
        } finally {
            synchronized(this) { worker = null }
        }
    }

    /** Stop the expiry worker and invalidate grants when the listener closes. */
    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        revoke()
        reaper.shutdownNow()
    }

    companion object {
        /** Unknown CLI scopes are rejected rather than widened. */
        fun parseScopes(raw: String?): Set<Scope> = raw.orEmpty().split(',')
            .map(String::trim).filter(String::isNotEmpty).map { Scope.valueOf(it) }.toSet()
    }
}
