package com.example.telegramplayer

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * Locks the display after a sleep timer, matching the behavior of a dedicated
 * sleep-timer app. Android requires the user to explicitly enable device-admin
 * access before an app can request an immediate lock.
 */
object StreamioScreenLocker {
    const val REQUEST_ADMIN = 7301

    fun isAdminEnabled(context: Context): Boolean {
        val manager = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return manager.isAdminActive(ComponentName(context, ScreenLockAdminReceiver::class.java))
    }

    fun requestAdmin(activity: Activity) {
        if (isAdminEnabled(activity)) return
        val component = ComponentName(activity, ScreenLockAdminReceiver::class.java)
        val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
            putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, component)
            putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "Streamio needs this permission only to lock the screen when the sleep timer finishes."
            )
        }
        activity.startActivityForResult(intent, REQUEST_ADMIN)
    }

    fun lockNow(context: Context): Boolean {
        val manager = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val component = ComponentName(context, ScreenLockAdminReceiver::class.java)
        if (!manager.isAdminActive(component)) return false
        manager.lockNow()
        return true
    }
}
