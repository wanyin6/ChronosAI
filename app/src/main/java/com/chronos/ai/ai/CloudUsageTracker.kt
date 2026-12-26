package com.chronos.ai.ai

import android.content.Context
import com.chronos.ai.data.local.datastore.AppPreferences
import com.chronos.ai.data.remote.OpenAiApiService
import com.chronos.ai.data.remote.OpenAiClientFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

data class CloudUsageSnapshot(
    val balanceAvailable: Boolean = false,
    val currencySymbol: String = "¥",
    val totalBalance: Double? = null,
    val grantedBalance: Double? = null,
    val toppedUpBalance: Double? = null,
    val balanceDetailLine: String = "",
    val balanceProviderHint: String = "点击刷新余额",
    val isRefreshingBalance: Boolean = false,
    val lastRequestPromptTokens: Int = 0,
    val lastRequestCompletionTokens: Int = 0,
    val lastRequestCacheHitTokens: Int = 0,
    val lastRequestCost: Double = 0.0,
    val lastRequestBalanceDelta: Double? = null,
    val todayTotalTokens: Long = 0L,
    val todayTotalCost: Double = 0.0,
    val todayRequestCount: Int = 0,
    val lastModelName: String = "",
    val lastContextInputTokens: Int = 0,
    val lastContextOutputTokens: Int = 0,
    val lastElapsedMs: Long = 0L,
    val lastUpdatedTime: String = "",
    val lastTurnTimestamp: Long = 0L
)

/**
 * 云端模型余额查询与 Token 消耗追踪器（仅云端 BYOK 模式生效，不影响本地离线模型）。
 * 兼容 DeepSeek 官方 (/user/balance)、SiliconFlow (/v1/user/info) 与 One-API/New-API 中转站。
 */
class CloudUsageTracker(
    context: Context,
    private val apiService: OpenAiApiService,
    private val appPreferences: AppPreferences
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = OpenAiClientFactory.json
    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val balanceRefreshLock = Mutex()
    @Volatile private var lastKnownBalanceBefore: Double? = null
    @Volatile private var pendingBalanceRefresh = false

    private val _state = MutableStateFlow(loadDailySnapshot())
    val state: StateFlow<CloudUsageSnapshot> = _state.asStateFlow()

    companion object {
        private const val PREFS_NAME = "chronos_cloud_usage_daily"
        private const val KEY_DATE = "date_iso"
        private const val KEY_TODAY_TOKENS = "today_tokens"
        private const val KEY_TODAY_COST = "today_cost_str"
        private const val KEY_TODAY_COUNT = "today_count"
        private const val BALANCE_PROBE_TIMEOUT_MS = 8_000L
    }

    private fun loadDailySnapshot(): CloudUsageSnapshot {
        val today = LocalDate.now().toString()
        val savedDate = prefs.getString(KEY_DATE, null)
        if (savedDate != today) {
            prefs.edit()
                .putString(KEY_DATE, today)
                .putLong(KEY_TODAY_TOKENS, 0L)
                .putString(KEY_TODAY_COST, "0.0")
                .putInt(KEY_TODAY_COUNT, 0)
                .apply()
            return CloudUsageSnapshot()
        }
        return CloudUsageSnapshot(
            todayTotalTokens = prefs.getLong(KEY_TODAY_TOKENS, 0L),
            todayTotalCost = prefs.getString(KEY_TODAY_COST, "0.0")?.toDoubleOrNull() ?: 0.0,
            todayRequestCount = prefs.getInt(KEY_TODAY_COUNT, 0)
        )
    }

    private fun ensureCurrentDayReset() {
        val today = LocalDate.now().toString()
        if (prefs.getString(KEY_DATE, null) != today) {
            prefs.edit()
                .putString(KEY_DATE, today)
                .putLong(KEY_TODAY_TOKENS, 0L)
                .putString(KEY_TODAY_COST, "0.0")
                .putInt(KEY_TODAY_COUNT, 0)
                .apply()
            _state.update {
                it.copy(
                    todayTotalTokens = 0L,
                    todayTotalCost = 0.0,
                    todayRequestCount = 0
                )
            }
        }
    }

    suspend fun refreshBalance(): Result<Double> = withContext(Dispatchers.IO) {
        balanceRefreshLock.withLock {
        val config = appPreferences.getConfig()
        if (config.useLocalModel || config.apiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("当前未启用云端 API Key"))
        }

        val safeBaseUrl = try {
            requireSecureCloudUrl(config.apiBaseUrl)
        } catch (e: IllegalArgumentException) {
            return@withContext Result.failure(e)
        }

        _state.update { it.copy(isRefreshingBalance = true) }

        val origin = OpenAiClientFactory.resolveApiOrigin(safeBaseUrl)
        val hostLabel = origin.removePrefix("https://").removePrefix("http://").substringBefore("/")
        val auth = "Bearer ${config.apiKey.trim()}"
        val nowStr = LocalTime.now().format(timeFormatter)

        // Probe known providers concurrently and stop at the first successful
        // answer. Each endpoint has its own deadline and the sibling requests are
        // cancelled, so an unsupported/slow endpoint cannot keep the balance
        // panel spinning.
        val parsed = supervisorScope {
            val probes = listOf<suspend () -> ParsedBalance?>(
                { fetchSub2ApiUsage(origin, auth, hostLabel, "/api/v1/usage") },
                { fetchSub2ApiUsage(origin, auth, hostLabel, "/v1/usage") },
                { fetchDeepSeekBalance(origin, auth, hostLabel) },
                { fetchKimiBalance(origin, auth, hostLabel) },
                { fetchOneApiBalance(origin, auth, hostLabel) },
                { fetchSiliconFlowBalance(origin, auth, hostLabel) }
            )
            val pending: List<Deferred<ParsedBalance?>> = probes.map { probe ->
                async {
                    withTimeoutOrNull(BALANCE_PROBE_TIMEOUT_MS) { probe() }
                }
            }
            var found: ParsedBalance? = null
            val remaining = pending.toMutableList()
            while (remaining.isNotEmpty()) {
                val candidate = select<ParsedBalance?> {
                    remaining.forEach { deferred ->
                        deferred.onAwait { it }
                    }
                }
                remaining.removeAll { it.isCompleted }
                if (candidate != null && found == null) {
                    found = candidate
                    pending.forEach { it.cancel() }
                    break
                }
            }
            found
        }
        if (parsed != null) {
            val before = lastKnownBalanceBefore
            val realDelta = if (pendingBalanceRefresh && before != null) {
                (before - parsed.totalBalance).takeIf { it > 0.00001 }
            } else null
            pendingBalanceRefresh = false
            lastKnownBalanceBefore = null
            _state.update {
                it.copy(
                    balanceAvailable = true,
                    currencySymbol = parsed.currencySymbol,
                    totalBalance = parsed.totalBalance,
                    grantedBalance = parsed.grantedBalance,
                    toppedUpBalance = parsed.toppedUpBalance,
                    balanceDetailLine = parsed.detailLine.orEmpty(),
                    balanceProviderHint = parsed.providerHint,
                    isRefreshingBalance = false,
                    lastRequestBalanceDelta = realDelta ?: it.lastRequestBalanceDelta,
                    lastUpdatedTime = nowStr
                )
            }
            return@withContext Result.success(parsed.totalBalance)
        }

        _state.update {
            it.copy(
                balanceAvailable = false,
                balanceDetailLine = "",
                balanceProviderHint = "$hostLabel 暂不支持查余额，已启用用量估算",
                isRefreshingBalance = false,
                lastUpdatedTime = nowStr
            )
        }
        Result.failure(IllegalStateException("当前服务商不支持标准余额查询接口"))
        }
    }

    /** Refresh after a turn when the user opens the balance panel. */
    suspend fun refreshAfterTurnIfPending() {
        if (pendingBalanceRefresh) refreshBalance()
    }

    suspend fun recordTurnUsage(
        modelName: String,
        promptTokens: Int,
        completionTokens: Int,
        cacheHitTokens: Int,
        balanceBefore: Double?,
        contextInputTokens: Int = promptTokens,
        contextOutputTokens: Int = completionTokens,
        elapsedMs: Long = 0L
    ) {
        ensureCurrentDayReset()

        val estimatedCost = estimateCostCny(
            modelName = modelName,
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            cacheHitTokens = cacheHitTokens
        )
        val turnTokens = (promptTokens + completionTokens).toLong()
        val nowStr = LocalTime.now().format(timeFormatter)

        val current = _state.value
        val newTodayTokens = current.todayTotalTokens + turnTokens
        val newTodayCost = current.todayTotalCost + estimatedCost
        val newTodayCount = current.todayRequestCount + 1

        prefs.edit()
            .putString(KEY_DATE, LocalDate.now().toString())
            .putLong(KEY_TODAY_TOKENS, newTodayTokens)
            .putString(KEY_TODAY_COST, newTodayCost.toString())
            .putInt(KEY_TODAY_COUNT, newTodayCount)
            .apply()

        val nowTs = System.currentTimeMillis()
        _state.update {
            it.copy(
                lastRequestPromptTokens = promptTokens,
                lastRequestCompletionTokens = completionTokens,
                lastRequestCacheHitTokens = cacheHitTokens,
                lastRequestCost = estimatedCost,
                lastRequestBalanceDelta = null,
                todayTotalTokens = newTodayTokens,
                todayTotalCost = newTodayCost,
                todayRequestCount = newTodayCount,
                lastModelName = modelName,
                lastContextInputTokens = contextInputTokens,
                lastContextOutputTokens = contextOutputTokens,
                lastElapsedMs = elapsedMs,
                lastUpdatedTime = nowStr,
                lastTurnTimestamp = nowTs
            )
        }

        // A slow provider balance endpoint must never keep the chat in "sending" state.
        if (balanceBefore != null) {
            lastKnownBalanceBefore = balanceBefore
            pendingBalanceRefresh = true
        }
    }

    private data class ParsedBalance(
        val currencySymbol: String,
        val totalBalance: Double,
        val grantedBalance: Double? = null,
        val toppedUpBalance: Double? = null,
        val detailLine: String? = null,
        val providerHint: String
    )

    private suspend fun fetchSub2ApiUsage(
        origin: String,
        auth: String,
        hostLabel: String,
        path: String
    ): ParsedBalance? {
        val raw = safeGetJson("$origin$path", auth) ?: return null
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        val obj = root["data"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: root
        val quotaObj = obj["quota"]?.let { runCatching { it.jsonObject }.getOrNull() }
        val usageObj = obj["usage"]?.let { runCatching { it.jsonObject }.getOrNull() }

        val remaining = obj.doubleValue("remaining")
            ?: quotaObj?.doubleValue("remaining")
            ?: obj.doubleValue("balance")
            ?: obj.doubleValue("total_balance")
            ?: return null

        val unitRaw = obj.stringValue("unit")
            ?: quotaObj?.stringValue("unit")
            ?: obj.stringValue("currency")
            ?: "USD"
        val symbol = if (unitRaw.equals("CNY", ignoreCase = true) || unitRaw.equals("RMB", ignoreCase = true)) {
            "¥"
        } else {
            "$"
        }
        val quotaTotal = quotaObj?.doubleValue("total") ?: obj.doubleValue("total")
        val quotaUsed = quotaObj?.doubleValue("used") ?: usageObj?.doubleValue("actual_cost")
        val detail = buildString {
            quotaTotal?.let { append("总额 $symbol${String.format(java.util.Locale.US, "%.2f", it)}") }
            quotaUsed?.let {
                if (isNotEmpty()) append(" · ")
                append("已用 $symbol${String.format(java.util.Locale.US, "%.4f", it)}")
            }
        }.takeIf { it.isNotBlank() }

        return ParsedBalance(
            currencySymbol = symbol,
            totalBalance = remaining,
            detailLine = detail,
            providerHint = "$hostLabel 实时余额"
        )
    }

    private suspend fun fetchDeepSeekBalance(
        origin: String,
        auth: String,
        hostLabel: String
    ): ParsedBalance? {
        val raw = safeGetJson("$origin/user/balance", auth) ?: return null
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        val infos = root["balance_infos"]?.let { runCatching { it.jsonArray }.getOrNull() } ?: return null
        val firstObj = infos.firstOrNull()?.let { runCatching { it.jsonObject }.getOrNull() } ?: return null
        val total = firstObj.doubleValue("total_balance") ?: return null
        val currency = firstObj.stringValue("currency") ?: "CNY"
        val symbol = if (currency.equals("USD", ignoreCase = true)) "$" else "¥"
        return ParsedBalance(
            currencySymbol = symbol,
            totalBalance = total,
            grantedBalance = firstObj.doubleValue("granted_balance"),
            toppedUpBalance = firstObj.doubleValue("topped_up_balance"),
            providerHint = "$hostLabel 实时余额"
        )
    }

    private suspend fun fetchKimiBalance(
        origin: String,
        auth: String,
        hostLabel: String
    ): ParsedBalance? {
        val raw = safeGetJson("$origin/v1/users/me/balance", auth) ?: return null
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        val data = root["data"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: root
        val available = data.doubleValue("available_balance") ?: return null
        return ParsedBalance(
            currencySymbol = "¥",
            totalBalance = available,
            providerHint = "$hostLabel 实时余额"
        )
    }

    private suspend fun fetchSiliconFlowBalance(
        origin: String,
        auth: String,
        hostLabel: String
    ): ParsedBalance? {
        val raw = safeGetJson("$origin/v1/user/info", auth) ?: return null
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        val data = root["data"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: root
        val total = data.doubleValue("totalBalance") ?: data.doubleValue("balance") ?: return null
        return ParsedBalance(
            currencySymbol = "¥",
            totalBalance = total,
            grantedBalance = data.doubleValue("balance"),
            toppedUpBalance = data.doubleValue("chargeBalance"),
            providerHint = "$hostLabel 实时余额"
        )
    }

    private suspend fun fetchOneApiBalance(
        origin: String,
        auth: String,
        hostLabel: String
    ): ParsedBalance? {
        val subRaw = safeGetJson("$origin/v1/dashboard/billing/subscription", auth) ?: return null
        val subObj = runCatching { json.parseToJsonElement(subRaw).jsonObject }.getOrNull() ?: return null
        val hardLimit = subObj.doubleValue("hard_limit_usd") ?: return null
        val hasPayment = (subObj["has_payment_method"] as? JsonPrimitive)?.booleanOrNull ?: true
        if (hardLimit <= 0.0 && !hasPayment) return null

        val today = LocalDate.now()
        val start = today.minusDays(90).toString()
        val end = today.plusDays(1).toString()
        val usageRaw = safeGetJson("$origin/v1/dashboard/billing/usage?start_date=$start&end_date=$end", auth)
        val totalUsageCents = usageRaw?.let { raw ->
            runCatching { json.parseToJsonElement(raw).jsonObject.doubleValue("total_usage") }.getOrNull()
        } ?: 0.0
        val remaining = (hardLimit - totalUsageCents / 100.0).coerceAtLeast(0.0)
        return ParsedBalance(
            currencySymbol = "$",
            totalBalance = remaining,
            detailLine = "总额 \$${String.format(java.util.Locale.US, "%.2f", hardLimit)} · 已用 \$${String.format(java.util.Locale.US, "%.2f", totalUsageCents / 100.0)}",
            providerHint = "$hostLabel 实时余额"
        )
    }

    private suspend fun safeGetJson(url: String, auth: String): String? {
        return try {
            val resp = apiService.getRawJson(fullUrl = url, authorization = auth)
            if (resp.isSuccessful) resp.body()?.string() else null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun estimateCostCny(
        modelName: String,
        promptTokens: Int,
        completionTokens: Int,
        cacheHitTokens: Int
    ): Double {
        val lower = modelName.lowercase()
        val safeHit = cacheHitTokens.coerceIn(0, promptTokens)
        val missTokens = (promptTokens - safeHit).coerceAtLeast(0)

        // 单价单位：元 / 百万 Token
        val (hitPerM, missPerM, outPerM) = when {
            lower.contains("reasoner") || lower.contains("r1") -> Triple(0.5, 4.0, 16.0)
            lower.contains("deepseek") -> Triple(0.5, 2.0, 8.0)
            lower.contains("gpt-4o-mini") -> Triple(0.55, 1.1, 4.4)
            lower.contains("gpt-4o") -> Triple(9.0, 18.0, 72.0)
            lower.contains("claude") -> Triple(2.2, 22.0, 108.0)
            lower.contains("gemini") -> Triple(0.25, 1.0, 4.0)
            lower.contains("qwen") -> Triple(0.4, 1.0, 3.0)
            else -> Triple(1.0, 2.0, 6.0)
        }

        return (safeHit * hitPerM + missTokens * missPerM + completionTokens * outPerM) / 1_000_000.0
    }

    private fun JsonObject.stringValue(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()

    private fun JsonObject.doubleValue(key: String): Double? {
        val p = this[key] as? JsonPrimitive ?: return null
        return p.doubleOrNull ?: p.contentOrNull?.trim()?.toDoubleOrNull()
    }
}
