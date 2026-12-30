package dev.zheyue.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.core.content.edit
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 订阅、节点、收藏统一加密和原子替换。密钥由 Android Keystore 管理。 */
class Storage(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir,"profiles.v1"))
    private val preferences = context.getSharedPreferences("appearance",Context.MODE_PRIVATE)

    /** 首次写入才生成密钥。已有数据缺少密钥时保留原文件。 */
    private fun key(create: Boolean): SecretKey {
        val alias = "zheyue.profiles.1"
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias,null) as? SecretKey)?.let { return it }
        check(create)
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }

    /** 完整验证后才把订阅发布到内存中。 */
    fun read(): Vault {
        val data = try { file.readFully() } catch (_: java.io.FileNotFoundException) { return Vault() }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(false),GCMParameterSpec(128,data.copyOfRange(0,12)))
        return decodeVault(cipher.doFinal(data,12,data.size-12))
    }

    /** 每次写入由系统选择全新随机 IV，异常时回滚。 */
    fun write(vault: Vault) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key(true))
        val data = cipher.doFinal(vault.encode())
        val out = file.startWrite()
        try {
            out.write(cipher.iv)
            out.write(data)
            file.finishWrite(out)
        } catch (e: Throwable) {
            file.failWrite(out)
            throw e
        }
    }

    /** 普通偏好不含任何订阅地址或节点凭据。 */
    fun settings() = preferences.run {
        Prefs(Appearance.entries.getOrElse(getInt("theme",2)) { Appearance.System },
            Mode.entries.getOrElse(getInt("mode",0)) { Mode.Rule },getBoolean("haptic",true),
            getBoolean("reduced",false),getBoolean("undo",true),getBoolean("reconnect",true),
            getString("dns","").orEmpty(),getBoolean("fakeIp",true),
            AppRouting.decode(getString("appRouting.v1",null),getStringSet("excluded",null).orEmpty()),
            getBoolean("protectIp",false),getBoolean("showIdle",true),getBoolean("plainNotification",false),
            getBoolean("showControls",true),getBoolean("appReminder",true),
            getBoolean("autoProbe",true),getBoolean("probeOnReturn",false),
            getBoolean("recordDiagnostics",true),getBoolean("ipv4Compatibility",Prefs().ipv4Compatibility))
    }

    /** 偏好写入批量提交，旋转屏幕时读取内存值。 */
    fun save(p: Prefs) {
        preferences.edit {
            putInt("theme",p.theme.ordinal)
            putInt("mode",p.mode.ordinal)
            putBoolean("haptic",p.haptic)
            putBoolean("reduced",p.reduced)
            putBoolean("undo",p.undo)
            putBoolean("reconnect",p.reconnect)
            putString("dns",p.dns)
            putBoolean("fakeIp",p.fakeIp)
            putBoolean("ipv4Compatibility",p.ipv4Compatibility)
            putString("appRouting.v1",p.appRouting.encode())
            remove("excluded")
            putBoolean("protectIp",p.protectIp)
            putBoolean("showIdle",p.showIdle)
            putBoolean("plainNotification",p.plainNotification)
            putBoolean("showControls",p.showControls)
            remove("kernelReminder")
            putBoolean("appReminder",p.appReminder)
            putBoolean("autoProbe",p.autoProbe)
            putBoolean("probeOnReturn",p.probeOnReturn)
            putBoolean("recordDiagnostics",p.recordDiagnostics)
        }
    }
}
