package com.dlna.tvplayer.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build

/**
 * Android 17（API 37）起的本地网络访问授权。
 *
 * 低版本系统没有该权限，视为已授予，避免发现流程被无关授权阻塞。
 */
object LocalNetworkAccess {

    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

    /** Android 17 对应的平台 API 等级。 */
    private const val REQUIRED_API = 37

    fun isRequired(): Boolean = Build.VERSION.SDK_INT >= REQUIRED_API

    fun isGranted(activity: Activity): Boolean {
        if (!isRequired()) return true
        return activity.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
    }

    fun request(activity: Activity, requestCode: Int) {
        if (!isRequired()) return
        activity.requestPermissions(arrayOf(PERMISSION), requestCode)
    }

    /** 兼容旧系统的权限名常量，避免直接引用未定义的框架常量。 */
    fun permissionName(): String = if (isRequired()) PERMISSION else Manifest.permission.INTERNET
}
