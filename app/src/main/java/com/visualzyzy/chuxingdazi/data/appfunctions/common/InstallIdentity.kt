package com.visualzyzy.chuxingdazi.data.appfunctions.common

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 每次安装的随机身份与签名密钥。
 *
 * 机制：
 * - 密钥文件由调用方放在 `Context.noBackupFilesDir` 下：该目录由系统排除在自动备份
 *   与整机备份之外，换机恢复不会带回旧密钥（用户数据库仍按正常备份策略保留）；
 * - 文件内容只有一枚 32 字节安全随机数，`installId` 是它的 SHA-256 十六进制串；
 * - 确认 token 与请求账本行都用 [macOf] 绑定本安装：换机恢复或本地伪造的数据校验失败，
 *   一律视为不存在（token 需重新预览；账本行允许重新执行），不必把业务数据库排除出备份；
 * - 文件缺失或损坏时重新生成；重新生成后旧 token 与旧账本行全部失效。
 */
class InstallIdentity private constructor(
    /** 本安装的身份标识（64 位小写十六进制），公开可读，不参与保密。 */
    val installId: String,
    private val secret: ByteArray,
) {

    /**
     * 对一组字段做 HMAC-SHA256（小写十六进制）。
     *
     * 每个字段前写入 4 字节长度，避免字段拼接产生歧义。
     */
    fun macOf(fields: List<String>): String {
        val mac = Mac.getInstance(MAC_ALGORITHM)
        mac.init(SecretKeySpec(secret, MAC_ALGORITHM))
        fields.forEach { field ->
            val bytes = field.toByteArray(Charsets.UTF_8)
            mac.update(
                byteArrayOf(
                    (bytes.size ushr 24).toByte(),
                    (bytes.size ushr 16).toByte(),
                    (bytes.size ushr 8).toByte(),
                    bytes.size.toByte(),
                ),
            )
            mac.update(bytes)
        }
        return hex(mac.doFinal())
    }

    /** 常量时间比较：格式非法或为空一律视为不匹配。 */
    fun verify(expectedMac: String, fields: List<String>): Boolean {
        if (!isHexDigest(expectedMac)) return false
        val actual = macOf(fields)
        return java.security.MessageDigest.isEqual(hexToBytes(expectedMac), hexToBytes(actual))
    }

    companion object {
        private const val FILE_VERSION = 1
        private const val SECRET_BYTES = 32
        private const val MAC_ALGORITHM = "HmacSHA256"

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        private val ephemeralIdentities = HashMap<String, InstallIdentity>()

        @Serializable
        private data class StoredIdentityFile(
            val version: Int = FILE_VERSION,
            val secret: String,
        )

        /**
         * 读取或创建安装身份。文件不存在、内容损坏、版本不符或密钥非法时重新生成并落盘；
         * 已存在文件读取失败时抛出 [IOException]，不覆盖原文件。
         *
         * 同一进程内串行化，避免并发首次调用各自生成一份密钥。
         */
        @Synchronized
        fun load(file: File): InstallIdentity {
            val existingSecret = readSecret(file)
            if (existingSecret != null) return fromSecret(hexToBytes(existingSecret))

            val secret = ByteArray(SECRET_BYTES)
            SecureRandom().nextBytes(secret)
            val identity = fromSecret(secret)
            writeSecret(file, identity)
            return identity
        }

        /**
         * 启动边界读取身份：磁盘读取/写入失败时回调 [onError]，返回进程内临时身份。
         *
         * 临时身份只存在于内存、不落盘也不覆盖原文件；同一文件路径在进程内重复失败时复用
         * 同一临时身份，避免同一次启动里各处拿到不同的身份。旧身份签名不通过的数据按安全
         * 失败处理，不会因此生成持久新密钥。
         */
        @Synchronized
        internal fun loadOrEphemeral(
            file: File,
            onError: (IOException) -> Unit = {},
        ): InstallIdentity {
            return try {
                val identity = load(file)
                ephemeralIdentities.remove(file.absolutePath)
                identity
            } catch (io: IOException) {
                onError(io)
                ephemeralIdentities.getOrPut(file.absolutePath) { randomIdentity() }
            }
        }

        private fun randomIdentity(): InstallIdentity {
            val secret = ByteArray(SECRET_BYTES)
            SecureRandom().nextBytes(secret)
            return fromSecret(secret)
        }

        private fun fromSecret(secret: ByteArray): InstallIdentity =
            InstallIdentity(installId = hex(sha256(secret)), secret = secret)

        private fun readSecret(file: File): String? {
            if (!file.exists()) return null
            val text = try {
                file.readText(Charsets.UTF_8)
            } catch (io: IOException) {
                // 已存在文件读失败（而非内容损坏）：传播错误，避免把有效身份静默轮换。
                throw io
            }
            val parsed = try {
                json.decodeFromString<StoredIdentityFile>(text)
            } catch (_: SerializationException) {
                // 损坏/格式不符按「无身份」处理：重新生成会让旧 token 与账本行失效（失败方向安全）。
                return null
            } catch (_: IllegalArgumentException) {
                return null
            }
            if (parsed.version != FILE_VERSION || !isHexDigest(parsed.secret)) return null
            return parsed.secret.lowercase()
        }

        private fun writeSecret(file: File, identity: InstallIdentity) {
            val dir = file.parentFile ?: throw IOException("安装身份路径缺少父目录")
            if (!dir.exists() && !dir.mkdirs()) throw IOException("无法创建安装身份目录")
            val tmp = File(dir, file.name + ".tmp")
            FileOutputStream(tmp).use { out ->
                out.write(
                    json.encodeToString(
                        StoredIdentityFile(secret = hex(identity.secret)),
                    ).toByteArray(Charsets.UTF_8),
                )
                out.flush()
                out.fd.sync()
            }
            // POSIX 上 rename 原子覆盖；Windows 上目标存在时 rename 失败，退化为删除后重命名。
            if (!tmp.renameTo(file)) {
                if (file.exists() && !file.delete()) {
                    tmp.delete()
                    throw IOException("无法替换安装身份文件")
                }
                if (!tmp.renameTo(file)) {
                    tmp.delete()
                    throw IOException("无法写入安装身份文件")
                }
            }
        }

        private fun sha256(bytes: ByteArray): ByteArray =
            java.security.MessageDigest.getInstance("SHA-256").digest(bytes)

        private fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                append(HEX[v ushr 4])
                append(HEX[v and 0x0F])
            }
        }

        private fun hexToBytes(text: String): ByteArray =
            ByteArray(text.length / 2) { index ->
                val hi = Character.digit(text[index * 2], 16)
                val lo = Character.digit(text[index * 2 + 1], 16)
                ((hi shl 4) or lo).toByte()
            }

        private fun isHexDigest(text: String): Boolean =
            text.length == 64 && text.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

        private val HEX = "0123456789abcdef".toCharArray()
    }
}
