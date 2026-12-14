package com.chronos.ai.system.root

import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Root 权限管理器（基于 libsu）
 * 用于执行系统级 Doze 白名单与后台保活优化；无 Root 时优雅降级为普通权限。
 */
class RootManager {

    /**
     * 安全检测当前设备是否授予了 Root 权限
     */
    suspend fun checkRootAccess(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            Shell.getShell().isRoot
        }.getOrDefault(false)
    }

    /**
     * 执行系统级保活优化：
     * 1. 加入 Doze 电池优化白名单
     * 2. 允许后台运行 (RUN_IN_BACKGROUND / RUN_ANY_IN_BACKGROUND)
     */
    suspend fun applyKeepAliveOptimizations(packageName: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val shell = Shell.getShell()
            if (!shell.isRoot) {
                return@runCatching "当前设备无 Root 权限，已自动降级为普通权限模式（建议在系统电池设置中手动设为“无限制”）。"
            }

            require(packageName == "com.chronos.ai")
            val commands = arrayOf(
                "am set-inactive $packageName false",
                "dumpsys deviceidle whitelist +$packageName",
                "cmd appops set $packageName RUN_IN_BACKGROUND allow",
                "cmd appops set $packageName RUN_ANY_IN_BACKGROUND allow"
            )
            val result = commands.map { Shell.cmd(it).exec() }.firstOrNull { !it.isSuccess }
            if (result == null) {
                "Root 保活优化已生效（已加入 Doze 白名单并解除后台限制）。"
            } else {
                val err = result.err.joinToString("\n").ifBlank { "exitCode=${result.code}" }
                "Root 命令部分执行失败：$err"
            }
        }
    }
}
