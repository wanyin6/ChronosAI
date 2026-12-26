package com.chronos.ai.ui.components

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chronos.ai.R
import com.chronos.ai.ai.CloudUsageSnapshot
import com.chronos.ai.ai.ContextUsageInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 仿 DeepSeek-Balance-Whale-Widget 的可拖拽小鲸鱼娘悬浮挂件：
 * - 使用原版仓库角色图标 (DSniang1 / DSniang02)
 * - 默认右下角停靠，支持任意拖拽与左右边缘弹性吸附
 * - 吸附到左边缘时角色图标自动水平镜像翻转（数字胶囊保持正向）
 * - QQ 弹弹按压物理缩放 + 呼吸浮沉 + 数字滚动动画
 * - 点击展开悬浮卡片：根据用户配置的 Base URL 获取实时余额、本次消耗金额/Token、缓存命中率、今日累计用量
 */
@Composable
fun WhaleBalanceWidget(
    usageState: CloudUsageSnapshot,
    onRefreshBalance: () -> Unit,
    contextUsage: ContextUsageInfo = ContextUsageInfo(),
    isAiGenerating: Boolean = false,
    onHandoffSession: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val posPrefs = remember { context.getSharedPreferences("chronos_whale_pos", Context.MODE_PRIVATE) }

    var expanded by remember { mutableStateOf(false) }
    var snappedLeft by remember { mutableStateOf(posPrefs.getBoolean("snapped_left", false)) }
    var isDocked by remember { mutableStateOf(posPrefs.getBoolean("is_docked", false)) }
    var useHeterochromiaSkin by remember { mutableStateOf(posPrefs.getBoolean("skin_heterochromia", false)) }
    val savedYRatio = remember { posPrefs.getFloat("offset_y_ratio", 0.72f).coerceIn(0f, 1f) }
    var isPressed by remember { mutableStateOf(false) }
    var quoteSeed by remember { mutableIntStateOf(0) }
    var lastSeenTurnTs by remember { mutableLongStateOf(usageState.lastTurnTimestamp) }
    var turnToastText by remember { mutableStateOf<String?>(null) }

    val infiniteTransition = rememberInfiniteTransition(label = "whale_breathe")
    val breatheOffsetY by infiniteTransition.animateFloat(
        initialValue = -2.5f,
        targetValue = 2.5f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breathe_y"
    )

    val jellyScaleX = remember { Animatable(1f) }
    val jellyScaleY = remember { Animatable(1f) }

    fun triggerJellyBounce() {
        scope.launch {
            isPressed = true
            jellyScaleX.snapTo(1.16f)
            jellyScaleY.snapTo(0.84f)
            launch {
                jellyScaleX.animateTo(
                    1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMedium
                    )
                )
            }
            launch {
                jellyScaleY.animateTo(
                    1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMedium
                    )
                )
            }
            delay(220)
            isPressed = false
        }
    }

    val targetDisplayNum = when {
        usageState.balanceAvailable && usageState.totalBalance != null -> usageState.totalBalance.toFloat()
        else -> usageState.todayTotalCost.toFloat()
    }
    val animatedNum by animateFloatAsState(
        targetValue = targetDisplayNum,
        animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
        label = "rolling_balance"
    )

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val maxWidthPx = with(density) { maxWidth.toPx() }
        val maxHeightPx = with(density) { maxHeight.toPx() }
        val widgetWidthPx = with(density) { 82.dp.toPx() }
        val widgetHeightPx = with(density) { 88.dp.toPx() }
        val edgeMarginPx = with(density) { 10.dp.toPx() }
        val topMarginPx = with(density) { 64.dp.toPx() }
        val bottomMarginPx = with(density) { 96.dp.toPx() }

        val minX = edgeMarginPx
        val maxX = (maxWidthPx - widgetWidthPx - edgeMarginPx).coerceAtLeast(minX)
        val minY = topMarginPx
        val maxY = (maxHeightPx - widgetHeightPx - bottomMarginPx).coerceAtLeast(minY)
        fun resolveTargetX(left: Boolean, docked: Boolean): Float {
            return if (docked) {
                if (left) minX - widgetWidthPx * 0.56f else maxX + widgetWidthPx * 0.56f
            } else {
                if (left) minX else maxX
            }
        }

        val initialX = resolveTargetX(snappedLeft, isDocked)
        val initialY = (minY + (maxY - minY) * savedYRatio).coerceIn(minY, maxY)

        val offsetX = remember { Animatable(initialX) }
        val offsetY = remember { Animatable(initialY) }

        LaunchedEffect(maxX, maxY, isDocked) {
            val targetX = resolveTargetX(snappedLeft, isDocked)
            offsetX.snapTo(targetX)
            offsetY.snapTo(offsetY.value.coerceIn(minY, maxY))
        }

        // 每次云端对话完成时，弹出 3.5 秒迷你消耗泡泡并轻跳一下
        LaunchedEffect(usageState.lastTurnTimestamp) {
            val ts = usageState.lastTurnTimestamp
            if (ts > 0L && ts != lastSeenTurnTs) {
                lastSeenTurnTs = ts
                triggerJellyBounce()
                val hitRate = if (usageState.lastRequestPromptTokens > 0) {
                    (usageState.lastRequestCacheHitTokens * 100.0 / usageState.lastRequestPromptTokens).roundToInt()
                } else 0
                val costStr = if (usageState.lastRequestBalanceDelta != null) {
                    "-${usageState.currencySymbol}${String.format(Locale.US, "%.4f", usageState.lastRequestBalanceDelta)}"
                } else {
                    "约¥${String.format(Locale.US, "%.4f", usageState.lastRequestCost)}"
                }
                val totalTok = usageState.lastRequestPromptTokens + usageState.lastRequestCompletionTokens
                val timePart = if (usageState.lastElapsedMs > 0L) " · ${usageState.lastElapsedMs / 1000.0}s" else ""
                turnToastText = if (hitRate > 0) {
                    "本轮 $costStr · 缓存$hitRate%$timePart"
                } else {
                    "本轮 $costStr · ${totalTok}tok$timePart"
                }
                delay(3500L)
                if (lastSeenTurnTs == ts) {
                    turnToastText = null
                }
            }
        }

        if (expanded) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.25f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { expanded = false }
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.9f, animationSpec = spring(dampingRatio = 0.75f)),
            exit = fadeOut(tween(150)) + scaleOut(targetScale = 0.92f),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp, vertical = 96.dp)
        ) {
            WhaleUsageDetailCard(
                usageState = usageState,
                quoteSeed = quoteSeed,
                contextUsage = contextUsage,
                isAiGenerating = isAiGenerating,
                useHeterochromiaSkin = useHeterochromiaSkin,
                onToggleSkin = {
                    val next = !useHeterochromiaSkin
                    useHeterochromiaSkin = next
                    posPrefs.edit().putBoolean("skin_heterochromia", next).apply()
                },
                onCycleQuote = { quoteSeed += 1 },
                onRefreshBalance = onRefreshBalance,
                onHandoffSession = {
                    onHandoffSession()
                    expanded = false
                },
                onClose = { expanded = false }
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .offset { IntOffset(offsetX.value.roundToInt(), offsetY.value.roundToInt()) }
                .width(82.dp)
                .graphicsLayer {
                    scaleX = jellyScaleX.value
                    scaleY = jellyScaleY.value
                    translationY = breatheOffsetY
                    alpha = if (isDocked && !expanded) 0.48f else 1f
                }
                .pointerInput(maxX, maxY) {
                    detectTapGestures(
                        onTap = {
                            triggerJellyBounce()
                            if (isDocked) {
                                isDocked = false
                                posPrefs.edit().putBoolean("is_docked", false).apply()
                                scope.launch {
                                    offsetX.animateTo(
                                        targetValue = resolveTargetX(snappedLeft, false),
                                        animationSpec = spring(
                                            dampingRatio = Spring.DampingRatioMediumBouncy,
                                            stiffness = Spring.StiffnessMediumLow
                                        )
                                    )
                                }
                            } else {
                                quoteSeed += 1
                                expanded = !expanded
                                if (expanded && !usageState.isRefreshingBalance) {
                                    onRefreshBalance()
                                }
                            }
                        },
                        onLongPress = {
                            triggerJellyBounce()
                            if (expanded) expanded = false
                            val nextDocked = !isDocked
                            isDocked = nextDocked
                            posPrefs.edit().putBoolean("is_docked", nextDocked).apply()
                            scope.launch {
                                offsetX.animateTo(
                                    targetValue = resolveTargetX(snappedLeft, nextDocked),
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioMediumBouncy,
                                        stiffness = Spring.StiffnessMediumLow
                                    )
                                )
                            }
                        }
                    )
                }
                .pointerInput(maxX, maxY) {
                    detectDragGestures(
                        onDragStart = {
                            isPressed = true
                            scope.launch {
                                jellyScaleX.animateTo(1.08f, tween(80))
                                jellyScaleY.animateTo(0.92f, tween(80))
                            }
                        },
                        onDragEnd = {
                            triggerJellyBounce()
                            val centerX = offsetX.value + widgetWidthPx / 2f
                            val snapToLeft = centerX < maxWidthPx / 2f
                            snappedLeft = snapToLeft
                            isDocked = false
                            val yRatio = if (maxY > minY) ((offsetY.value - minY) / (maxY - minY)).coerceIn(0f, 1f) else 0.72f
                            posPrefs.edit()
                                .putBoolean("snapped_left", snapToLeft)
                                .putBoolean("is_docked", false)
                                .putFloat("offset_y_ratio", yRatio)
                                .apply()
                            val targetX = resolveTargetX(snapToLeft, false)
                            scope.launch {
                                offsetX.animateTo(
                                    targetValue = targetX,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioMediumBouncy,
                                        stiffness = Spring.StiffnessMediumLow
                                    )
                                )
                            }
                        },
                        onDragCancel = {
                            triggerJellyBounce()
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            scope.launch {
                                val nextX = (offsetX.value + dragAmount.x).coerceIn(minX, maxX)
                                val nextY = (offsetY.value + dragAmount.y).coerceIn(minY, maxY)
                                offsetX.snapTo(nextX)
                                offsetY.snapTo(nextY)
                            }
                        }
                    )
                }
        ) {
            AnimatedVisibility(
                visible = turnToastText != null && !expanded,
                enter = fadeIn(tween(180)) + slideInVertically { it / 2 },
                exit = fadeOut(tween(220)) + slideOutVertically { it / 2 }
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.inverseSurface,
                    shadowElevation = 4.dp,
                    modifier = Modifier.padding(bottom = 4.dp)
                ) {
                    Text(
                        text = turnToastText.orEmpty(),
                        color = MaterialTheme.colorScheme.inverseOnSurface,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }
            }

            val avatarRes = if (useHeterochromiaSkin) {
                when {
                    isPressed || usageState.isRefreshingBalance -> R.drawable.neko_h_xd
                    isAiGenerating -> R.drawable.neko_h_eat
                    turnToastText != null -> R.drawable.neko_h_grin
                    contextUsage.percent >= 60 -> R.drawable.neko_h_wait
                    else -> R.drawable.neko_h_idle
                }
            } else {
                when {
                    isPressed || usageState.isRefreshingBalance -> R.drawable.neko_xd
                    isAiGenerating -> R.drawable.neko_eat
                    turnToastText != null -> R.drawable.neko_grin
                    contextUsage.percent >= 60 -> R.drawable.neko_wait
                    else -> R.drawable.neko_idle
                }
            }
            Image(
                painter = painterResource(id = avatarRes),
                contentDescription = "猫猫观察挂件",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .size(64.dp)
                    .graphicsLayer {
                        scaleX = if (snappedLeft) -1f else 1f
                    }
            )

            val balancePart = when {
                usageState.balanceAvailable && usageState.totalBalance != null ->
                    "${usageState.currencySymbol}${String.format(Locale.US, "%.2f", animatedNum.coerceAtLeast(0f))}"
                usageState.todayTotalCost > 0.0 ->
                    "¥${String.format(Locale.US, "%.3f", animatedNum.coerceAtLeast(0f))}"
                else -> "云端"
            }
            val badgeText = "$balancePart · ${contextUsage.percent}%"
            val isLowOrFull = (usageState.balanceAvailable && (usageState.totalBalance ?: 999.0) < 5.0) || contextUsage.percent >= 75
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (isLowOrFull) Color(0xFFFFEBEE) else Color(0xFF1E3A5F),
                shadowElevation = 4.dp
            ) {
                Text(
                    text = badgeText,
                    color = if (isLowOrFull) Color(0xFFC62828) else Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                )
            }
        }
    }
}

@Composable
private fun WhaleUsageDetailCard(
    usageState: CloudUsageSnapshot,
    quoteSeed: Int,
    contextUsage: ContextUsageInfo,
    isAiGenerating: Boolean,
    useHeterochromiaSkin: Boolean,
    onToggleSkin: () -> Unit,
    onCycleQuote: () -> Unit,
    onRefreshBalance: () -> Unit,
    onHandoffSession: () -> Unit,
    onClose: () -> Unit
) {
    val quotes = remember(usageState.balanceAvailable, usageState.totalBalance, usageState.lastRequestCacheHitTokens, contextUsage.percent) {
        buildList {
            if (contextUsage.percent >= 70) {
                add("上下文快满啦（${contextUsage.percent}%），点下方「交接新会话」保持 KV 缓存最佳状态~")
            }
            if (usageState.balanceAvailable && (usageState.totalBalance ?: 999.0) < 5.0) {
                add("余额快见底啦，记得给猫猫喂点小鱼干哦~")
            }
            if (usageState.lastRequestCacheHitTokens > 0) {
                add("KV 缓存命中真省钱，本轮又帮你省下一笔！")
            }
            add("长按挂件可贴边半透明缩进，点击随时拉回观察窗~")
            add("戳一戳右上角可切换「经典紫瞳 / 粉金异瞳」双皮肤~")
        }
    }
    val activeQuote = quotes[quoteSeed % quotes.size]
    val darkCardBg = Color(0xFF14161D)
    val darkSurfaceBg = Color(0xFF1D202B)
    val textPrimary = Color(0xFFEDEDED)
    val textMuted = Color(0xFF9CA3AF)
    val accentGreen = Color(0xFF10B981)
    val accentAmber = Color(0xFFF59E0B)
    val accentRed = Color(0xFFEF4444)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(12.dp, RoundedCornerShape(20.dp)),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = darkCardBg)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Image(
                        painter = painterResource(id = if (useHeterochromiaSkin) R.drawable.neko_h_idle else R.drawable.neko_idle),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF282C3A))
                    )
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (isAiGenerating) accentAmber else accentGreen)
                            )
                            Text(
                                text = "Neko Cockpit · 猫猫观察窗",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = textPrimary
                            )
                        }
                        Text(
                            text = usageState.balanceProviderHint,
                            style = MaterialTheme.typography.labelSmall,
                            color = textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = darkSurfaceBg,
                        modifier = Modifier
                            .clickable { onToggleSkin() }
                            .padding(end = 4.dp)
                    ) {
                        Text(
                            text = if (useHeterochromiaSkin) "粉金异瞳" else "经典紫瞳",
                            color = Color(0xFFC4B5FD),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    IconButton(
                        onClick = onRefreshBalance,
                        enabled = !usageState.isRefreshingBalance,
                        modifier = Modifier.size(30.dp)
                    ) {
                        if (usageState.isRefreshingBalance) {
                            CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = textPrimary)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = "刷新余额", tint = textMuted, modifier = Modifier.size(17.dp))
                        }
                    }
                    IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "关闭", tint = textMuted, modifier = Modifier.size(17.dp))
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = darkSurfaceBg,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onCycleQuote() }
            ) {
                Text(
                    text = "“$activeQuote”",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFD1D5DB),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }

            // 上下文窗口卡片（照搬 Neko Cockpit 逻辑）
            val ctxColor = when {
                contextUsage.percent >= 75 -> accentRed
                contextUsage.percent >= 60 -> accentAmber
                else -> accentGreen
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = darkSurfaceBg,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(11.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("上下文窗口", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = textPrimary)
                        Text(
                            text = "${if (contextUsage.isEstimated) "约 " else ""}${formatTokensCompact(contextUsage.usedTokens)} / ${formatTokensCompact(contextUsage.maxTokens)} (${contextUsage.percent}%)",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = ctxColor
                        )
                    }
                    LinearProgressIndicator(
                        progress = { (contextUsage.percent / 100f).coerceIn(0f, 1f) },
                        color = ctxColor,
                        trackColor = Color(0xFF2D3140),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(999.dp))
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "当前活跃 ${contextUsage.activeMessageCount} 条 · 达 75% 自动交接" +
                                if (contextUsage.lastTurnOutputTokens > 0) " · 末轮输出 ${contextUsage.lastTurnOutputTokens} tok" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = textMuted
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF2563EB),
                            modifier = Modifier.clickable { onHandoffSession() }
                        ) {
                            Text(
                                text = "交接新会话",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            // 实时余额卡片（保留小鲸鱼实时余额展示方式）
            if (usageState.balanceAvailable && usageState.totalBalance != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = darkSurfaceBg,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(11.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Bottom
                        ) {
                            Text("当前可用余额（小鲸鱼实时）", style = MaterialTheme.typography.labelMedium, color = textMuted)
                            Text(
                                text = "${usageState.currencySymbol}${String.format(Locale.US, "%.4f", usageState.totalBalance)}",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = if (usageState.totalBalance < 5.0) accentRed else Color(0xFF60A5FA)
                            )
                        }
                        val detailText = usageState.balanceDetailLine.ifBlank {
                            buildString {
                                usageState.toppedUpBalance?.let {
                                    append("充值 ${usageState.currencySymbol}${String.format(Locale.US, "%.2f", it)}")
                                }
                                usageState.grantedBalance?.let {
                                    if (isNotEmpty()) append(" · ")
                                    append("赠金 ${usageState.currencySymbol}${String.format(Locale.US, "%.2f", it)}")
                                }
                            }
                        }
                        if (detailText.isNotBlank()) {
                            Text(
                                text = detailText,
                                style = MaterialTheme.typography.labelSmall,
                                color = textMuted
                            )
                        }
                    }
                }
            }

            val hitRatePct = if (usageState.lastRequestPromptTokens > 0) {
                (usageState.lastRequestCacheHitTokens * 100.0 / usageState.lastRequestPromptTokens).roundToInt()
            } else 0
            val lastCostLabel = when {
                usageState.lastRequestBalanceDelta != null ->
                    "实扣 ${usageState.currencySymbol}${String.format(Locale.US, "%.5f", usageState.lastRequestBalanceDelta)}"
                else ->
                    "约 ¥${String.format(Locale.US, "%.5f", usageState.lastRequestCost)}"
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DarkMetricChip(label = "本轮实扣", value = lastCostLabel, modifier = Modifier.weight(1f))
                DarkMetricChip(
                    label = "KV 缓存命中",
                    value = "${usageState.lastRequestCacheHitTokens} ($hitRatePct%)",
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DarkMetricChip(
                    label = if (usageState.lastElapsedMs > 0) "累计输入 / 输出 · 耗时" else "累计输入 / 输出",
                    value = "${usageState.lastRequestPromptTokens} / ${usageState.lastRequestCompletionTokens}" +
                        if (usageState.lastElapsedMs > 0) " · ${usageState.lastElapsedMs / 1000.0}s" else "",
                    modifier = Modifier.weight(1f)
                )
                DarkMetricChip(
                    label = "使用模型",
                    value = usageState.lastModelName.ifBlank { "未发起" },
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "今日累计：${usageState.todayRequestCount} 次 · ${usageState.todayTotalTokens} tok · 约 ¥${String.format(Locale.US, "%.4f", usageState.todayTotalCost)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = textMuted,
                    modifier = Modifier.weight(1f)
                )
                if (usageState.lastUpdatedTime.isNotBlank()) {
                    Text(
                        text = usageState.lastUpdatedTime,
                        style = MaterialTheme.typography.labelSmall,
                        color = textMuted
                    )
                }
            }
        }
    }
}

private fun formatTokensCompact(tokens: Int): String {
    return when {
        tokens >= 1_000_000 -> String.format(Locale.US, "%.1fM", tokens / 1_000_000f)
        tokens >= 1_000 -> String.format(Locale.US, "%.1fk", tokens / 1_000f)
        else -> "$tokens"
    }
}

@Composable
private fun DarkMetricChip(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = Color(0xFF1D202B),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF9CA3AF)
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFFEDEDED),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
