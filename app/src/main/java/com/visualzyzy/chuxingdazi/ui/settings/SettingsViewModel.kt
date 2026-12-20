package com.visualzyzy.chuxingdazi.ui.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.content.pm.Signature
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.visualzyzy.chuxingdazi.data.backup.BackupManager
import com.visualzyzy.chuxingdazi.data.backup.ExportResult
import com.visualzyzy.chuxingdazi.data.backup.ImportPreview
import com.visualzyzy.chuxingdazi.data.backup.ImportReport
import com.visualzyzy.chuxingdazi.data.prefs.Prefs
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.security.MessageDigest
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** S13 设置。 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val backupManager: BackupManager,
    private val placeRepository: PlaceRepository,
    /** 省-市行政区划（「更新行政区划数据」按钮 + 进度弹窗）。 */
    val districtRepository: com.visualzyzy.chuxingdazi.data.region.DistrictRepository,
) : ViewModel() {

    enum class LocPerm { OK_FOREGROUND, OK_ALWAYS, ONESHOT, DENIED, SERVICE_OFF }

    val akConfigured = MutableStateFlow(false)
    val locPerm = MutableStateFlow(LocPerm.DENIED)
    val noticeEnabled = MutableStateFlow(true)
    val naviVoiceSystem = MutableStateFlow(true)
    // 允许其他 AI 应用经 AppFunctions 调用本应用功能（默认关闭；S13「AI 控制」卡片）
    val aiControlEnabled = MutableStateFlow(false)
    // AI 控制开关写盘期间为 true：界面禁用开关并忽略重复点击，避免按旧状态重复提交
    val aiControlBusy = MutableStateFlow(false)
    // 导航说明开关写盘期间为 true：界面禁用开关并忽略重复点击，避免快速连点丢失取反
    val noticeBusy = MutableStateFlow(false)
    // 软件显示配色（Prefs.THEME_SYSTEM / THEME_LIGHT / THEME_DARK）
    val themeMode = MutableStateFlow(Prefs.THEME_SYSTEM)
    // 「标记管理」行的点位总数角标
    val placeCount = placeRepository.observeAll()
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val busy = MutableStateFlow(false)
    val exportDone = MutableStateFlow<ExportResult?>(null)
    val importDone = MutableStateFlow<ImportReport?>(null)
    val message = MutableStateFlow<String?>(null)

    /** 设置读取与写入共用的串行锁：refresh 与各开关写入不会交错覆盖状态。 */
    private val settingsMutex = Mutex()

    /** 单测可注入的 AI 控制读写边界，默认直接访问 Prefs。 */
    internal var aiControlReader: suspend (Context) -> Boolean = { ctx ->
        Prefs.aiControlEnabled(ctx).firstOrNull() ?: false
    }
    internal var aiControlWriter: suspend (Context, Boolean) -> Unit = { ctx, enabled ->
        Prefs.setAiControlEnabled(ctx, enabled)
    }

    /** 单测可注入的导航说明开关读写边界，默认直接访问 Prefs。 */
    internal var noticeWriter: suspend (Context, Boolean) -> Unit = { ctx, enabled ->
        Prefs.setS20NoticeSeen(ctx, !enabled)
    }

    /** 「更新行政区划数据」状态机：0 空闲 → 1 确认框 → 2 更新中 → 3 完成（2 秒自关）。 */
    val districtDialogStep = MutableStateFlow(0)
    val districtProgress = districtRepository.progress
    val districtFinished = districtRepository.justFinished
    val districtError = districtRepository.lastError

    fun showDistrictConfirm() {
        districtError.value = null
        districtDialogStep.value = 1
    }

    fun dismissDistrictDialogs() {
        districtDialogStep.value = 0
    }

    /** 点「确认」：弹「更新中...」进度框并开始刷新（repository 内部串行、重复调用直接忽略）。 */
    fun confirmDistrictUpdate() {
        districtDialogStep.value = 2
        viewModelScope.launch {
            val ok = districtRepository.refresh()
            if (ok) {
                districtDialogStep.value = 3 // 「更新完成」弹窗，UI 2 秒后关
            } else {
                districtDialogStep.value = 0
                message.value = "行政区划更新失败：${districtError.value ?: "网络异常"}"
            }
        }
    }

    /** 「更新完成」弹窗关闭（2 秒超时或用户操作后）。 */
    fun finishDistrictFlow() {
        districtRepository.acknowledgeFinished()
        districtDialogStep.value = 0
    }

    fun refresh(context: Context) {
        val app = context.applicationContext
        locPerm.value = readLocPerm(app)
        viewModelScope.launch {
            settingsMutex.withLock {
                val key = Prefs.sdkKey(app).firstOrNull()
                akConfigured.value = !key.isNullOrBlank()
                noticeEnabled.value = !(Prefs.s20NoticeSeen(app).firstOrNull() ?: false)
                naviVoiceSystem.value = Prefs.naviVoiceSystem(app).firstOrNull() ?: true
                themeMode.value = Prefs.appThemeMode(app).firstOrNull() ?: Prefs.THEME_SYSTEM
                aiControlEnabled.value = aiControlReader(app)
            }
        }
    }

    fun readLocPerm(context: Context): LocPerm {
        val app = context.applicationContext
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(
            app, Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED ||
            androidx.core.content.ContextCompat.checkSelfPermission(
                app, Manifest.permission.ACCESS_COARSE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return LocPerm.DENIED
        // isProviderEnabled 在 LineageOS 等 ROM 上 location_mode=0 时
        // NETWORK_PROVIDER 仍返回 true → SERVICE_OFF 判不出来，因此用 LOCATION_MODE 判断（跨 ROM 一致）。
        val locationMode = try {
            android.provider.Settings.Secure.getInt(
                app.contentResolver, android.provider.Settings.Secure.LOCATION_MODE,
            )
        } catch (e: Exception) {
            android.provider.Settings.Secure.LOCATION_MODE_OFF
        }
        if (locationMode == android.provider.Settings.Secure.LOCATION_MODE_OFF) return LocPerm.SERVICE_OFF
        // v1 无法稳定区分「始终」与「仅使用期间」（Q+ 后台定位是另一权限），两者都视为正常
        return LocPerm.OK_FOREGROUND
    }

    fun setNotice(context: Context, enabled: Boolean) {
        if (noticeBusy.value) return
        noticeBusy.value = true
        viewModelScope.launch {
            try {
                settingsMutex.withLock {
                    persistThenCommit(
                        write = { noticeWriter(context.applicationContext, enabled) },
                        commit = { noticeEnabled.value = enabled },
                        onFailure = { message.value = "设置失败，请重试" },
                    )
                }
            } finally {
                noticeBusy.value = false
            }
        }
    }

    /**
     * 「启用 AI 控制」：先写 DataStore，写成功才更新界面上的开关；写失败时开关保持原位并提示。
     * AppFunctions 入口每次调用都重新读 DataStore，界面显示「开」而存储里是「关」会让 AI 调用
     * 一直被拒，所以不能先改界面再补写。
     */
    fun setAiControl(context: Context, enabled: Boolean) {
        if (aiControlBusy.value) return
        aiControlBusy.value = true
        viewModelScope.launch {
            try {
                settingsMutex.withLock {
                    persistThenCommit(
                        write = { aiControlWriter(context.applicationContext, enabled) },
                        commit = { aiControlEnabled.value = enabled },
                        onFailure = { message.value = "设置失败，请重试" },
                    )
                }
            } finally {
                aiControlBusy.value = false
            }
        }
    }

    /** 软件显示配色（system/light/dark）。 */
    fun setThemeMode(context: Context, mode: String) {
        viewModelScope.launch {
            settingsMutex.withLock {
                persistThenCommit(
                    write = { Prefs.saveAppThemeMode(context.applicationContext, mode) },
                    commit = { themeMode.value = mode },
                    onFailure = { message.value = "设置失败，请重试" },
                )
            }
        }
    }

    fun export(context: Context) {
        if (busy.value || importState.value != null) return
        busy.value = true
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { backupManager.export() }
                exportDone.value = result
            } catch (e: Exception) {
                message.value = "备份失败：${e.message ?: "未知错误"}"
            }
            busy.value = false
        }
    }

    internal sealed interface ImportState {
        val requestId: Long

        data class Loading(override val requestId: Long) : ImportState
        data class Preview(override val requestId: Long, val summary: ImportPreview) : ImportState
    }

    private val mutableImportState = MutableStateFlow<ImportState?>(null)
    internal val importState = mutableImportState.asStateFlow()
    private var nextImportRequest = 0L
    private var importLoadJob: Job? = null
    private var pendingImportText: String? = null

    internal var loadImportPreview: suspend (Context, Uri) -> Pair<String, ImportPreview> = { context, uri ->
        withContext(Dispatchers.IO) {
            val text = context.contentResolver.openInputStream(uri)?.use {
                it.readBytes().toString(Charsets.UTF_8)
            } ?: throw IllegalStateException("读取文件失败")
            text to backupManager.previewImport(text)
        }
    }
    internal var persistImport: suspend (String, Boolean) -> ImportReport = { text, keepBoth ->
        withContext(Dispatchers.IO) { backupManager.import(text, keepBoth) }
    }

    fun prepareImport(context: Context, uri: Uri) {
        if (busy.value || importState.value != null) return
        val request = ImportState.Loading(++nextImportRequest)
        mutableImportState.value = request
        importLoadJob = viewModelScope.launch {
            try {
                val (text, preview) = loadImportPreview(context, uri)
                if (importState.value != request) return@launch
                pendingImportText = text
                mutableImportState.value = ImportState.Preview(request.requestId, preview)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (importState.value == request) message.value = "无法读取备份，请检查文件格式后重试"
            } finally {
                if (importState.value == request) mutableImportState.value = null
            }
        }
    }

    fun confirmImport(requestId: Long, keepBoth: Boolean) {
        if (busy.value) return
        val preview = importState.value as? ImportState.Preview ?: return
        if (preview.requestId != requestId) return
        val text = pendingImportText ?: return
        busy.value = true
        pendingImportText = null
        mutableImportState.value = null
        viewModelScope.launch {
            try {
                importDone.value = persistImport(text, keepBoth)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                message.value = "导入失败，请检查备份后重试"
            } finally {
                busy.value = false
            }
        }
    }

    fun cancelImport(requestId: Long) {
        if (importState.value?.requestId != requestId) return
        pendingImportText = null
        mutableImportState.value = null
        importLoadJob?.cancel()
        importLoadJob = null
    }

    /** Download 里的历史备份（设置页直接列，绕开系统选择器）。 */
    fun listBackups(): List<Pair<android.net.Uri, String>> = backupManager.listBackups()

    fun clearAll() {
        if (busy.value || importState.value != null) return
        busy.value = true
        viewModelScope.launch {
            try {
                backupManager.clearAll()
                message.value = "已清空所有点位、清单与行程"
            } catch (e: Exception) {
                message.value = "清空失败：${e.message ?: "未知错误"}"
            }
            busy.value = false
        }
    }

    fun consumeMessage() {
        message.value = null
    }

    fun consumeExport() {
        exportDone.value = null
    }

    fun consumeImport() {
        importDone.value = null
    }

    companion object {
        /**
         * 当前签名证书 SHA1（S13「包名/SHA1」展示用）。
         * 注意：这是读取证书指纹用于百度 AK 绑定信息的展示/复制，非加密用途。
         */
        fun certSha1(context: Context): String? = runCatching {
            val pkg = context.packageName
            @Suppress("DEPRECATION")
            val signatures: Array<Signature> = if (android.os.Build.VERSION.SDK_INT >= 28) {
                val info = context.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
                info.signingInfo?.apkContentsSigners ?: return null
            } else {
                @Suppress("DEPRECATION")
                // signatures 在 API 37 stubs 标为 @Nullable，与其他分支一致按 null 返回。
                context.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures ?: return null
            }
            val md = MessageDigest.getInstance("SHA1")
            val digest = md.digest(signatures.first().toByteArray())
            digest.joinToString(":") { "%02X".format(it) }
        }.getOrNull()
    }
}

/**
 * 设置项落盘的固定顺序：先写入持久化，成功后才更新界面状态；写入失败时界面保持原值并回报失败。
 *
 * 顺序不能反：读取方每次都从持久化取值，先改界面而写入失败会出现「界面显示已改、实际没改」。
 * 协程取消不是写入失败，照常上抛。
 */
internal suspend fun persistThenCommit(
    write: suspend () -> Unit,
    commit: () -> Unit,
    onFailure: (Exception) -> Unit,
) {
    try {
        write()
        commit()
    } catch (cancel: kotlinx.coroutines.CancellationException) {
        throw cancel
    } catch (error: Exception) {
        onFailure(error)
    }
}
