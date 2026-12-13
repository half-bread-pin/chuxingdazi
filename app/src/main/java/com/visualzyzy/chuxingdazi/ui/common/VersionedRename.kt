package com.visualzyzy.chuxingdazi.ui.common

import com.visualzyzy.chuxingdazi.data.repo.ListNotFoundException
import com.visualzyzy.chuxingdazi.data.repo.NameConflictException
import com.visualzyzy.chuxingdazi.data.repo.TripNotFoundException
import com.visualzyzy.chuxingdazi.data.repo.VersionConflictException
import kotlinx.coroutines.CancellationException

internal sealed interface RenameResult {
    data object Success : RenameResult
    data object NotFound : RenameResult
    data object DuplicateName : RenameResult
    data class NameChanged(val latestName: String) : RenameResult {
        val message: String
            get() = "当前名称为「$latestName」。草稿尚未保存，请关闭后重新打开改名。"
    }
    data object VersionConflict : RenameResult
    data object Failed : RenameResult
}

internal suspend fun renameFromBaseline(
    originalName: String,
    originalUpdatedAt: Long,
    readCurrent: suspend () -> Pair<String, Long>?,
    write: suspend (expectedUpdatedAt: Long) -> Unit,
): RenameResult {
    var expectedUpdatedAt = originalUpdatedAt
    return try {
        repeat(2) {
            try {
                write(expectedUpdatedAt)
                return RenameResult.Success
            } catch (_: VersionConflictException) {
                val (latestName, latestUpdatedAt) = readCurrent() ?: return RenameResult.NotFound
                if (latestName != originalName) return RenameResult.NameChanged(latestName)
                // 原名称仍一致时，允许将改名合并到其他字段的更新上。
                expectedUpdatedAt = latestUpdatedAt
            }
        }
        RenameResult.VersionConflict
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: ListNotFoundException) {
        RenameResult.NotFound
    } catch (_: TripNotFoundException) {
        RenameResult.NotFound
    } catch (_: NameConflictException) {
        RenameResult.DuplicateName
    } catch (_: Exception) {
        RenameResult.Failed
    }
}
