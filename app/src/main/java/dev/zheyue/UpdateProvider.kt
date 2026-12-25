package dev.zheyue

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.core.net.toUri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import dev.zheyue.data.AppRelease
import java.io.File

/** 独立的安装包共享入口，限定在 apk-updates 缓存目录。 */
class UpdateProvider : FileProvider()

/** APK 下载后与当前安装的应用逐项比对，只允许相同签名覆盖升级。 */
internal object UpdateInstaller {
    /** 老系统使用签名数组，新系统只比较当前实际签名者。 */
    @Suppress("DEPRECATION")
    private fun signers(info:PackageInfo) =
        if (Build.VERSION.SDK_INT>=28) info.signingInfo?.apkContentsSigners.orEmpty().toSet()
        else info.signatures.orEmpty().toSet()

    /** 系统解析的包名、版本号、签名必须与本机和清单一致。 */
    @Suppress("DEPRECATION")
    fun verify(context:Context,file:File,release:AppRelease) {
        val manager=context.packageManager
        val flags=if (Build.VERSION.SDK_INT>=28) PackageManager.GET_SIGNING_CERTIFICATES
                  else PackageManager.GET_SIGNATURES
        val installed=manager.getPackageInfo(context.packageName,flags)
        val apk=requireNotNull(manager.getPackageArchiveInfo(file.absolutePath,flags))
        val code=if (Build.VERSION.SDK_INT>=28) apk.longVersionCode else apk.versionCode.toLong()
        require(apk.packageName==context.packageName && apk.versionName==release.version && code==release.code.toLong())
        val localCode=if (Build.VERSION.SDK_INT>=28) installed.longVersionCode else installed.versionCode.toLong()
        require(code>localCode && dev.zheyue.data.newerAppVersion(release.version,installed.versionName.orEmpty()))
        val expected=signers(installed)
        require(expected.isNotEmpty() && signers(apk)==expected)
    }

    /** 首次安装权限由系统和用户决定，禁止静默安装。 */
    fun permission(context:Context)=Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
        "package:${context.packageName}".toUri())

    /** 只向系统安装界面临时授予单个已验证文件的只读访问权。 */
    fun install(context:Context,file:File):Intent {
        require(file.isFile)
        val uri=FileProvider.getUriForFile(context,"${context.packageName}.updates",file)
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
