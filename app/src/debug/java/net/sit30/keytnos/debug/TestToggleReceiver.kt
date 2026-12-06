package net.sit30.keytnos.debug

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * Только отладочная сборка: включает и выключает TestAutofillService и TestLoginActivity (в манифесте они выключены,
 * а shell на новых Android менять состояние чужих компонентов не может):
 *   adb shell am broadcast -n net.sit30.keytnos/.debug.TestToggleReceiver --ez on true
 */
class TestToggleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val state = if (intent.getBooleanExtra("on", false)) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        for (cls in listOf(TestAutofillService::class.java, TestLoginActivity::class.java)) {
            context.packageManager.setComponentEnabledSetting(ComponentName(context, cls), state, PackageManager.DONT_KILL_APP)
        }
    }
}
