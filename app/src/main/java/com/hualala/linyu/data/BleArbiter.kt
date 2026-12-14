package com.hualala.linyu.data

import com.hualala.linyu.utils.AppLogger

/** 服务与界面位于同一进程。开阀、恢复、手动停止与到期停止不能同时占用蓝牙通道。 */
object BleArbiter {

    /** 占用超时（毫秒）。超过这个时间视为上一次操作已失效，允许后来者接管 */
    private const val TIMEOUT_MS = 120_000L

    private var holder: String? = null
    private var holderTag: String = ""
    private var since: Long = 0L

    /**
     * 申请占用某台设备的蓝牙通道。
     *
     * @param snCode 设备标识
     * @param owner  占用方，只用于日志
     * @return true = 拿到，可以继续；false = 已被别人占着，应放弃本次操作
     */
    @Synchronized
    fun begin(snCode: String, owner: String): Boolean {
        val now = System.currentTimeMillis()
        val h = holder
        if (h != null && now - since < TIMEOUT_MS) {
            AppLogger.w("蓝牙操作被拒：$h 正被 $holderTag 占用，本次 $owner 请求 $snCode")
            return false
        }
        holder = snCode
        holderTag = owner
        since = now
        return true
    }

    /** 释放占用（只在自己仍持有的时候才清，避免误放掉别人的） */
    @Synchronized
    fun end(snCode: String) {
        if (holder == snCode) {
            holder = null
            holderTag = ""
            since = 0L
        }
    }

    /** 当前是否有人占着（未超时）；返回被占的设备 snCode */
    @Synchronized
    fun busySnCode(): String? =
        holder?.takeIf { System.currentTimeMillis() - since < TIMEOUT_MS }
}
