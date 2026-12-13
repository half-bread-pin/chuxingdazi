package com.visualzyzy.chuxingdazi.data.appfunctions.common

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 确认 token 绑定的内容：函数、目标实体 id、规范化参数摘要、参与判断的版本号。
 *
 * 版本号用 `Map<String, Long>`（如 `trip` 聚合版本 + 单段 schedule 版本），
 * 由调用方在预览和确认时按当前状态分别读取后传入；任一版本变化都会让 token 不匹配。
 */
@Serializable
data class ConfirmationBinding(
    val functionName: String,
    val targetId: String,
    val paramsDigest: String,
    val versions: Map<String, Long> = emptyMap(),
)

/** 单次确认的校验结果。 */
enum class ConfirmationResult {
    /** 校验通过，token 已作废。 */
    CONSUMED,

    /** token 存在但已超过 2 分钟；已清除。 */
    EXPIRED,

    /** token 存在但绑定内容不一致（参数/目标/版本被改动），token 保留给原请求。 */
    MISMATCH,

    /** 没有该 token（已用过、被清理、来自已死亡的进程或其它安装）。 */
    NOT_FOUND,
}

@Serializable
private data class StoredConfirmationToken(
    val token: String,
    val binding: ConfirmationBinding,
    val expiresAt: Long,
    val processNonce: String,
    /** 写入该 token 的安装身份；换机恢复后与当前安装不一致。 */
    val installId: String = "",
    /** 以上内容的 HMAC-SHA256；本地改写/伪造无法通过校验。 */
    val mac: String = "",
)

@Serializable
private data class ConfirmationFile(
    val version: Int = 1,
    val tokens: List<StoredConfirmationToken> = emptyList(),
)

/**
 * 两阶段确认的 token 存储。
 *
 * 机制：
 * - token 为 32 字节安全随机数的十六进制串；
 * - 与应用私有 JSON 文件一起工作：进程内 [Mutex] 串行化，写临时文件后原子替换；
 * - 文件读写（含落盘 `fd.sync()`）都切到 IO 调度器，不占用调用方线程——函数入口运行在
 *   应用主线程，同步读写文件会卡住界面；
 * - 2 分钟一次性有效：`consume` 成功后立即删除；过期条目在读写时清除；
 * - 每个进程启动生成一个 nonce 并写进 token：进程死亡后旧 token 全部失效，
 *   只能重新预览，不会因文件残留而跳过确认；
 * - 每条 token 用 [InstallIdentity] 的密钥签名并记录 `installId`：换机恢复或本地
 *   伪造的条目校验失败，按「无 token」处理，必须重新预览；
 * - 文件损坏/不可读按「无 token」处理（重新预览），不抛错、不放行。
 */
class ConfirmationStore(
    private val file: File,
    private val identity: InstallIdentity,
    private val now: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {

    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** 本进程身份；旧进程写入的 token 读入时一律丢弃。 */
    private val processNonce: String = randomToken()

    /** 预览阶段签发 token；返回给调用方的短时凭证。 */
    suspend fun issue(binding: ConfirmationBinding): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = now()
            val token = randomToken()
            val issued = StoredConfirmationToken(
                token = token,
                binding = binding,
                expiresAt = current + ttlMs,
                processNonce = processNonce,
                installId = identity.installId,
                mac = "",
            )
            val entry = issued.copy(mac = identity.macOf(macFields(issued)))
            val retained = readFile().tokens.filter { isUsable(it, current) }
            writeFile(ConfirmationFile(tokens = retained + entry))
            token
        }
    }

    /** 校验并一次性作废。绑定不一致时不作废，便于原请求继续使用。 */
    suspend fun consume(token: String, binding: ConfirmationBinding): ConfirmationResult =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val current = now()
                val state = readFile()
                val entry = state.tokens.firstOrNull {
                    it.token == token && isBoundToThisInstall(it)
                } ?: return@withLock ConfirmationResult.NOT_FOUND

                if (entry.expiresAt <= current) {
                    writeFile(clean(state, current))
                    return@withLock ConfirmationResult.EXPIRED
                }
                if (entry.binding != binding) {
                    return@withLock ConfirmationResult.MISMATCH
                }
                writeFile(clean(state, current).let { cleaned ->
                    cleaned.copy(tokens = cleaned.tokens.filterNot { it.token == token })
                })
                ConfirmationResult.CONSUMED
            }
        }

    /** 当前进程内仍有效（未过期）的 token 数，测试与诊断用。 */
    suspend fun activeCount(): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = now()
            readFile().tokens.count { isUsable(it, current) }
        }
    }

    /** S13 清空数据：删除 token 文件；后续调用需要重新预览。 */
    suspend fun clear() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (file.exists() && !file.delete()) {
                throw IOException("无法删除确认 token 文件")
            }
            val tmp = tempFile()
            if (tmp.exists()) tmp.delete()
        }
    }

    /** 清掉过期条目、其它进程与其它安装的残留，只保留本进程本安装未过期的 token。 */
    private fun clean(state: ConfirmationFile, current: Long): ConfirmationFile =
        state.copy(tokens = state.tokens.filter { isUsable(it, current) })

    /** 条目属于本进程本安装且签名有效（不看过期时间）。 */
    private fun isBoundToThisInstall(entry: StoredConfirmationToken): Boolean =
        entry.processNonce == processNonce &&
            entry.installId == identity.installId &&
            identity.verify(entry.mac, macFields(entry))

    /** 条目可用：属于本进程本安装、签名有效且未过期。 */
    private fun isUsable(entry: StoredConfirmationToken, current: Long): Boolean =
        entry.expiresAt > current && isBoundToThisInstall(entry)

    private fun macFields(entry: StoredConfirmationToken): List<String> {
        val versions = entry.binding.versions.toSortedMap()
            .entries
            .joinToString("&") { "${it.key}=${it.value}" }
        return listOf(
            MAC_VERSION.toString(),
            identity.installId,
            entry.token,
            entry.binding.functionName,
            entry.binding.targetId,
            entry.binding.paramsDigest,
            versions,
            entry.expiresAt.toString(),
            entry.processNonce,
        )
    }

    private fun readFile(): ConfirmationFile {
        if (!file.exists()) return ConfirmationFile()
        return try {
            json.decodeFromString<ConfirmationFile>(file.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            // 损坏文件等同无 token：只导致重新预览，不导致跳过确认。
            ConfirmationFile()
        }
    }

    private fun writeFile(state: ConfirmationFile) {
        val dir = file.parentFile ?: throw IOException("确认 token 路径缺少父目录")
        if (!dir.exists() && !dir.mkdirs()) throw IOException("无法创建确认 token 目录")
        val tmp = tempFile()
        FileOutputStream(tmp).use { out ->
            out.write(json.encodeToString(state).toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
        }
        // POSIX 上 rename 原子覆盖；Windows 上目标存在时 rename 失败，退化为删除后重命名。
        if (!tmp.renameTo(file)) {
            if (file.exists() && !file.delete()) {
                tmp.delete()
                throw IOException("无法替换确认 token 文件")
            }
            if (!tmp.renameTo(file)) {
                tmp.delete()
                throw IOException("无法写入确认 token 文件")
            }
        }
    }

    private fun tempFile(): File = File(file.parentFile, file.name + ".tmp")

    private fun randomToken(): String {
        val bytes = ByteArray(32)
        SECURE_RANDOM.nextBytes(bytes)
        return buildString(bytes.size * 2) {
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                append(HEX[v ushr 4])
                append(HEX[v and 0x0F])
            }
        }
    }

    companion object {
        /** token 有效窗口：2 分钟。 */
        const val DEFAULT_TTL_MS: Long = 2L * 60L * 1000L

        /** 签名域的版本号；字段顺序变化时递增，旧条目随之失效。 */
        private const val MAC_VERSION = 1

        private val SECURE_RANDOM = SecureRandom()
        private val HEX = "0123456789abcdef".toCharArray()
    }
}
