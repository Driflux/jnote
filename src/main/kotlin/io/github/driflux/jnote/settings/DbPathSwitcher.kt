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
                // 내보내기의 확인과 이동이 새 파일을 덮어쓰거나 그 사이에 끼지 않도록, 옮기기부터 전환까지 경로 잠금 안에서 한다
                DatabaseCopier.copy(current.path, plan.target, current.database, checkCancelled, { block -> service.withActivePath { block() } }) {
                    service.replace(current, plan.target)
                }
            }
            is DbPathChange.Plan.SwitchToExisting -> plan.target to swap(service) { current ->
                // 내보내기는 활성 경로 확인부터 파일 이동까지 이 잠금 안에서 하므로, 대상 확인과 전환도 잠금 안에서 한다
                service.withActivePath {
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

    private tailrec fun swap(service: DatabaseService, attempt: (DatabaseService.Current) -> Boolean): Database? {
        val current = service.current()
        return if (attempt(current)) current.database else swap(service, attempt)
    }
}
