package com.aggapp.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import com.aggapp.app.ui.theme.Brand
import com.aggapp.core.model.ExpressDetail
import com.aggapp.core.model.ExpressItem
import com.aggapp.core.model.ExpressStatus
import com.aggapp.core.model.TrackPoint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 快递页（第一期仅顺丰）：顶部渐变头部 + 运单号查询卡 + 驿站分组包裹列表
 */
@OptIn(ExperimentalMaterial3Api::class) // ModalBottomSheet（详情弹窗）
@Composable
fun ExpressScreen(viewModel: ExpressViewModel = hiltViewModel()) {
    val ui by viewModel.ui.collectAsState()
    var waybillInput by remember { mutableStateOf("") }
    var suffixInput by remember { mutableStateOf("") }

    // 每次进入本页自动刷新（VM 内 30s 节流 + 静默合并，不闪 loading）
    LaunchedEffect(Unit) { viewModel.refresh() }

    // 点击页面空白处清除查询结果展示（结果单号已加入跟踪列表）
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .clickable(interaction, indication = null) { viewModel.clearSearchResult() },
    ) {
        // ===== 简洁头部（surface 底，与身份码页/底部导航同风格）=====
        Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
            Row(
                Modifier.statusBarsPadding().padding(horizontal = 20.dp, vertical = 14.dp).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "快递",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "包裹动态与取件码查询",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                    )
                }
                // 手动刷新（force=true 绕过 30s 自动刷新节流）
                IconButton(onClick = { viewModel.refresh(force = true) }, enabled = !ui.loading) {
                    if (ui.loading) {
                        CircularProgressIndicator(
                            Modifier.size(20.dp),
                            color = MaterialTheme.colorScheme.primary,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            Icons.Filled.Refresh, "刷新",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp)
                // 尾号验证引导弹出时，点空白处收回（卡片内控件自行消费点击，不受影响）
                .clickable(enabled = ui.needSuffixFor != null) { viewModel.dismissSuffix() },
        ) {
            Spacer(Modifier.height(16.dp))

            // ============ 运单号查询卡 ============
            Card(
                Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                elevation = CardDefaults.cardElevation(defaultElevation = 3.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = waybillInput,
                            onValueChange = { waybillInput = it },
                            modifier = Modifier.weight(1f),
                            label = { Text("运单号") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Button(
                            onClick = { viewModel.lookupByTrackingNo(waybillInput) },
                            enabled = waybillInput.isNotBlank() && !ui.searching,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Brand.Primary),
                        ) {
                            if (ui.searching) {
                                CircularProgressIndicator(
                                    Modifier.size(18.dp),
                                    color = Color.White,
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                Icon(Icons.Filled.Search, null, Modifier.size(18.dp))
                            }
                            Spacer(Modifier.width(4.dp))
                            Text("查询")
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            viewModel.addManualWaybill(waybillInput)
                            if (ManualWaybills.normalize(waybillInput) != null) waybillInput = ""
                        },
                        enabled = waybillInput.isNotBlank() && !ui.manualAdding,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        if (ui.manualAdding) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(4.dp))
                        Text("添加到列表（自动查码并持续跟踪）")
                    }

                    ui.searchResult?.let { code ->
                        val norm = PickupCodeNormalizer.normalize(code.code, code.expressId)
                        Spacer(Modifier.height(12.dp))
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp))
                                .padding(12.dp),
                        ) {
                            Column {
                                Text(
                                    listOfNotNull("取件码", norm?.hint).joinToString(" · "),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                                Text(
                                    norm?.code ?: code.code,
                                    fontSize = 30.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    color = Brand.Primary,
                                )
                            }
                        }
                    }
                    ui.searchNotice?.let { notice ->
                        Spacer(Modifier.height(12.dp))
                        Text(
                            notice,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // 手机后4位验证（单号不在列表/详情无码时；可点关闭或空白处收回）
            ui.needSuffixFor?.let { no ->
                Spacer(Modifier.height(10.dp))
                Card(
                    Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                ) {
                    Column(Modifier.padding(start = 14.dp, top = 4.dp, end = 4.dp, bottom = 14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "验证收件手机后 4 位查询 $no",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = viewModel::dismissSuffix) {
                                Icon(Icons.Filled.Close, "收回", Modifier.size(18.dp))
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = suffixInput,
                                onValueChange = { if (it.length <= 4 && it.all { c -> c.isDigit() }) suffixInput = it },
                                modifier = Modifier.weight(1f),
                                label = { Text("手机后4位") },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Button(
                                onClick = { viewModel.lookupWithSuffix(suffixInput) },
                                enabled = suffixInput.length == 4 && !ui.searching,
                                shape = RoundedCornerShape(12.dp),
                            ) { Text("验证查询") }
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            // ============ 包裹列表（按驿站分组） ============
            when {
                ui.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Brand.Primary)
                }

                ui.error != null -> Column(
                    Modifier.fillMaxWidth().padding(top = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(ui.error ?: "未知错误", color = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { viewModel.refresh(force = true) }, shape = RoundedCornerShape(12.dp)) { Text("重试") }
                }

                ui.stations.isEmpty() -> Text(
                    "暂无待取件包裹",
                    Modifier.fillMaxWidth().padding(top = 32.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                else -> LazyColumn {
                    ui.stations.forEach { group ->
                        item(key = "header_${group.stationName}") {
                            Row(
                                Modifier.padding(top = 16.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Filled.LocationOn,
                                    null,
                                    Modifier.size(18.dp),
                                    tint = Brand.Primary,
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    group.stationName,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                        items(group.items, key = { "pkg_${group.stationName}_${it.id}" }) { item ->
                            val no = item.trackingNo
                            ExpressItemRow(
                                item,
                                showLoginHint = PickupCodeNormalizer
                                    .normalize(item.pickupCode, item.trackingNo)?.hint != null &&
                                    !ui.loggedInPlatforms.contains(com.aggapp.core.model.Platform.TAOBAO),
                                onRemove = if (no != null && no in ui.manualNos) {
                                    { viewModel.removeManualWaybill(no) }
                                } else {
                                    null
                                },
                                onClick = { viewModel.loadDetail(item) },
                            )
                        }
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        }

        // ============ 详情弹窗（上游 v1.0.10：点击卡片懒加载 fetchDetail） ============
        val detailItem = ui.detailFor
        if (detailItem != null) {
            ModalBottomSheet(onDismissRequest = viewModel::dismissDetail) {
                ExpressDetailSheet(
                    item = detailItem,
                    detail = ui.detail,
                    loading = ui.detailLoading,
                    error = ui.detailError,
                    onRetry = { viewModel.loadDetail(detailItem) },
                )
            }
        }
    }
}

/**
 * 包裹卡片：取件码优先展示——有真取件码（含归一化后的出示后N位码）时大号为主视觉，
 * 运单号缩为次行小字；无码时主视觉回退运单号并标注（刷新时 backfill 会自动经淘宝菜鸟补码）。
 */
@Composable
private fun ExpressItemRow(
    item: com.aggapp.core.model.ExpressItem,
    showLoginHint: Boolean = false,
    onRemove: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    // 归一化：描述文本提取纯码（出示后N位），运单号回填视为无码
    val norm = PickupCodeNormalizer.normalize(item.pickupCode, item.trackingNo)
    Card(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp)
            .clickable(enabled = onClick != null) { onClick?.invoke() },
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    ) {
        Column(Modifier.padding(14.dp)) {
            // 顶行：状态胶囊（右对齐）
            Row(
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    Modifier
                        .background(
                            if (item.status == ExpressStatus.WAIT_PICKUP) Brand.Primary.copy(alpha = 0.12f)
                            else MaterialTheme.colorScheme.surfaceVariant,
                            RoundedCornerShape(50),
                        )
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                ) {
                    Text(
                        when (item.status) {
                            ExpressStatus.WAIT_PICKUP -> "待取件"
                            ExpressStatus.IN_TRANSIT -> "运输中"
                            ExpressStatus.PICKED -> "已取出"
                            ExpressStatus.TIMEOUT -> "超时"
                            ExpressStatus.UNKNOWN -> "未知"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (item.status == ExpressStatus.WAIT_PICKUP) Brand.Primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (onRemove != null) {
                    IconButton(onClick = onRemove, modifier = Modifier.size(28.dp)) {
                        Icon(
                            Icons.Filled.Delete, "删除手动添加",
                            Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            item.summary?.trim()?.takeIf { it.isNotEmpty() }?.let { name ->
                Text(
                    "物品：$name",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(4.dp))
            }
            if (norm != null) {
                // 有码：取件码大字主视觉，右侧入仓时间
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column {
                        Text(
                            norm.code,
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = Brand.Primary,
                        )
                        // 出示方式（如「出示单号后5位」）与来源渠道（如「来自淘宝」）
                        listOfNotNull(
                            norm.hint,
                            item.pickupCodeSource?.let { "来自${it.label}" },
                            norm.hint?.let { if (showLoginHint) "登录淘宝可查完整码" else null },
                        ).takeIf { it.isNotEmpty() }
                            ?.let {
                                Text(
                                    it.joinToString(" · "),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                    }
                    Text(
                        item.arrivedAt?.let { "入仓 " + fmtTime(it) } ?: "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(4.dp))
                // 运单号退居次行
                Text(
                    item.trackingNo.orEmpty(),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                // 无码：主视觉回退运单号，等待补码成功后自动替换为取件码
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        item.trackingNo.orEmpty(),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                    )
                    Text(
                        item.arrivedAt?.let { "入仓 " + fmtTime(it) } ?: "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "取件码暂未取出，已显示运单号",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private val timeFmt = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
private fun fmtTime(ms: Long): String = timeFmt.format(Date(ms))

/**
 * 详情弹窗内容（上游 v1.0.10 移植）：商品图/平台色图标 + 商品名 + 单号（点击复制）+ 状态 +
 * 收寄信息 + 轨迹时间线；加载中骨架屏，结果 120ms 淡入。
 */
@Composable
private fun ExpressDetailSheet(
    item: ExpressItem,
    detail: ExpressDetail?,
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val accent = Brand.PlatformColor[item.platform] ?: Brand.Primary
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
    ) {
        // ===== 头部：商品图（无则平台色图标降级）+ 商品名 + 单号 + 状态 =====
        Row(verticalAlignment = Alignment.CenterVertically) {
            val img = detail?.goodsImage
            if (img != null) {
                AsyncImage(
                    model = img,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(accent.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        item.platform.label.first().toString(),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    detail?.goodsName ?: item.summary ?: item.station,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                item.trackingNo?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        it,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable {
                            clipboard.setText(AnnotatedString(it))
                        },
                    )
                }
            }
            detail?.statusDesc?.takeIf { it.isNotBlank() }?.let {
                Box(
                    Modifier
                        .background(accent.copy(alpha = 0.12f), RoundedCornerShape(50))
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                ) {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = accent)
                }
            }
        }
        // ===== 收寄信息行（含快递公司） =====
        val extra = listOfNotNull(
            detail?.courier?.takeIf { it.isNotBlank() }?.let { "快递 $it" },
            detail?.fromTo,
            detail?.sender?.let { "寄 $it" },
            detail?.receiver?.let { "收 $it" },
        ).joinToString("  ·  ")
        if (extra.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                extra,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(12.dp))
        HorizontalDivider()
        Spacer(Modifier.height(12.dp))
        when {
            loading -> DetailSkeleton()
            detail != null -> {
                // 结果 120ms 淡入（弹窗内轻动效，不引入重组风暴）
                val alpha = remember(detail) { Animatable(0f) }
                LaunchedEffect(detail) { alpha.animateTo(1f, tween(120)) }
                Column(Modifier.graphicsLayer { this.alpha = alpha.value }) {
                    TrackTimeline(detail.tracks)
                }
            }
            else -> Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    error ?: "暂无物流详情",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onRetry, shape = RoundedCornerShape(12.dp)) { Text("重试") }
            }
        }
    }
}

/** 加载中骨架屏（轨迹区占位） */
@Composable
private fun DetailSkeleton() {
    Column {
        repeat(4) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(16.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
            Spacer(Modifier.height(14.dp))
        }
    }
}

/** 物流轨迹时间线：首节点高亮，圆点 + 竖线连接，右侧节点名 + 时间 + 描述 */
@Composable
private fun TrackTimeline(tracks: List<TrackPoint>) {
    if (tracks.isEmpty()) {
        Text(
            "暂无物流轨迹",
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Column {
        tracks.forEachIndexed { index, t ->
            Row(Modifier.height(IntrinsicSize.Min)) {
                Column(Modifier.fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(
                                if (index == 0) Brand.Primary
                                else MaterialTheme.colorScheme.surfaceVariant,
                            ),
                    )
                    if (index != tracks.lastIndex) {
                        Box(
                            Modifier
                                .width(2.dp)
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f).padding(bottom = if (index == tracks.lastIndex) 0.dp else 12.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            t.opName?.takeIf { it.isNotBlank() } ?: "物流更新",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (index == 0) FontWeight.Bold else FontWeight.Normal,
                            color = if (index == 0) MaterialTheme.colorScheme.onSurface
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        t.opTime?.takeIf { it.isNotBlank() }?.let {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                it,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    t.description?.takeIf { it.isNotBlank() }?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
