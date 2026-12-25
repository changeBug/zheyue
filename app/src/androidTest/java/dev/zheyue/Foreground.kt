package dev.zheyue

import android.os.ParcelFileDescriptor
import android.view.WindowManager
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage

/** MIUI 不允许后台进程直接拉起界面，使用测试框架的标准前台启动，再获取已恢复的 Activity。 */
fun foreground(): MainActivity {
    val instr = InstrumentationRegistry.getInstrumentation()
    check(instr.targetContext.packageName == "dev.zheyue.lab")
    val launch = instr.uiAutomation.executeShellCommand("am start -W -n dev.zheyue.lab/dev.zheyue.MainActivity")
    ParcelFileDescriptor.AutoCloseInputStream(launch).use { it.readBytes() }
    var screen: MainActivity? = null
    repeat(60) {
        instr.runOnMainSync {
            screen = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<MainActivity>().firstOrNull()
            screen?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        screen?.let { return it }
        Thread.sleep(100)
    }
    error("折跃测试窗口未到前台")
}

/** 由测试工具独立启动第二个测试包，避免要求普通 app 发起跨应用跳转。 */
fun launchProbe(remote: Boolean, overseas: Boolean = false, ipv6: Boolean = false) {
    val command = "am start -W -n dev.zheyue.lab.test/dev.zheyue.ProbeActivity --ez remote $remote --ez overseas $overseas --ez ipv6 $ipv6"
    ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command))
        .use { it.readBytes() }
}
