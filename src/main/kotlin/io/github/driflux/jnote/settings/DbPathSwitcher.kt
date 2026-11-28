package io.github.driflux.jnote.settings

import io.github.driflux.jnote.db.Database
import io.github.driflux.jnote.db.DatabaseCopier
import io.github.driflux.jnote.db.DatabaseService
import java.nio.file.Path
import java.util.concurrent.ExecutionException

object DbPathSwitcher {
    class UnusableTarget(val target: Path, cause: Throwable) : Exception(cause.message, cause)

    class OldDatabaseNotClosed(val target: Path, override val cause: Throwable) : Exception(cause.message, cause)

    fun execute(
        plan: DbPathChange.Plan,
        service: DatabaseService,
        settings: DbPathSettings,
        checkCancelled: () -> Unit,
    ) {
        val (target: Path, retired: Database?) = when (plan) {
            is DbPathChange.Plan.CopyThenSwitch -> plan.target to swap(service) { current ->
                DatabaseCopier.copy(current.path, plan.target, current.database, checkCancelled) {
                    service.replace(current, plan.target)
                }
            }
            is DbPathChange.Plan.SwitchToExisting -> plan.target to swap(service) { current ->
                // 내보내기의 대상 확인과 이동이 같은 DB 스레드 작업이라, 대상 파일 확인과 전환도 그 스레드에서 한 작업으로 묶는다
                onDatabaseThread(current.database) {
                    requireUsable(plan.target)
                    checkCancelled()
                    service.replace(current, plan.target)
                }
            }
            DbPathChange.Plan.NoChange, is DbPathChange.Plan.Invalid ->
                throw IllegalArgumentException("nothing to execute for $plan")
        }
        settings.store(target)
        try {
            retired?.close()
        } catch (e: Exception) {
            throw OldDatabaseNotClosed(target, e)
        }
    }

    private fun requireUsable(target: Path) {
        DbPathChange.existingFileProblem(target)?.let { throw UnusableTarget(target, IllegalStateException("not a JNote database: $it")) }
        val probe = Database(target)
        try {
            probe.submit { }.get()
        } catch (e: ExecutionException) {
            throw UnusableTarget(target, e.cause ?: e)
        } finally {
            probe.close()
        }
    }

    private fun <T> onDatabaseThread(database: Database?, block: () -> T): T {
        if (database == null) return block()
        try {
            return database.submit { block() }.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    private tailrec fun swap(service: DatabaseService, attempt: (DatabaseService.Current) -> Boolean): Database? {
        val current = service.current()
        return if (attempt(current)) current.database else swap(service, attempt)
    }
}
