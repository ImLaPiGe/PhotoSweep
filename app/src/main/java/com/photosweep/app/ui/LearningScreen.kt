package com.photosweep.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.photosweep.app.core.Taste
import com.photosweep.app.data.FeedbackEntity
import com.photosweep.app.data.StatsRow
import com.photosweep.app.ml.ThumbLoader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LearningScreen(vm: AppViewModel) {
    val feedback by vm.feedback.collectAsState()
    val busy by vm.learnBusy.collectAsState()
    val review by vm.review.collectAsState()
    val stats by vm.stats.collectAsState()
    if (review.active) {
        ActiveReviewPane(vm, review, busy)
    } else {
        LearningOverview(vm, feedback, busy, stats)
    }
}

@Composable
private fun LearningOverview(
    vm: AppViewModel,
    feedback: List<FeedbackEntity>,
    busy: Boolean,
    stats: StatsRow?,
) {
    val context = LocalContext.current
    val keepCount = feedback.count { it.label == Taste.KEEP }
    val deleteCount = feedback.count { it.label == Taste.DELETE }
    val embedded = stats?.embedded ?: 0
    var confirmClear by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("反馈学习", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text(
            "你的每一次「保留 / 可删」只保存在本机，用来调整相似照片的判定",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    LearnStat("已学保留", keepCount, Color(0xFF2E9E5B), Modifier.weight(1f))
                    LearnStat("已学可删", deleteCount, Color(0xFFD14343), Modifier.weight(1f))
                }
                if (busy) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("正在用缓存向量重算全库判定…", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    Text(
                        "共 ${feedback.size} 条偏好 · 改动后无需重新跑模型，几秒内重排全部候选",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Button(
            onClick = { vm.startReview() },
            enabled = embedded > 0 && !busy,
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) {
            Text(if (feedback.isEmpty()) "开始主动复查（挑最拿不准的）" else "继续主动复查（挑最拿不准的）")
        }
        if (embedded <= 0) {
            Text(
                "先到「扫描」页完成一次全量推理，才能开始主动复查。",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.error,
            )
        }

        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFEDF1F7))) {
            Text(
                "工作方式：\n" +
                    "· 标记「保留」：与它相似的壁纸/插画/人像会被降权，不再被推荐删除；\n" +
                    "· 标记「可删」：与它相似的截图/票据/废片会被加权，更容易进入高置信；\n" +
                    "· 主动复查：系统优先挑 margin 最接近阈值、最拿不准的照片请你确认，每答一张就更新一次；\n" +
                    "· 所有向量和偏好都在手机本地，不联网、不上传；可随时撤销或清空。",
                fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(12.dp),
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("最近反馈", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Spacer(Modifier.weight(1f))
            if (feedback.isNotEmpty()) {
                Text("${feedback.size} 条", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
            if (feedback.isEmpty()) {
                Text(
                    "还没有反馈。\n到「待删预览」点缩略图右上角 ★ 标记「保留 / 可删」，或点上面的按钮开始主动复查。",
                    fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(14.dp),
                )
            } else {
                Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                    feedback.take(40).forEach { f -> FeedbackRow(f, enabled = !busy, onRemove = { vm.removeFeedback(f.photoId) }) }
                    if (feedback.size > 40) {
                        Text(
                            "仅显示最近 40 条，全部 ${feedback.size} 条都参与计算",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(6.dp),
                        )
                    }
                }
            }
        }
        if (feedback.isNotEmpty()) {
            OutlinedButton(
                onClick = { confirmClear = true },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().height(44.dp),
            ) { Text("清空全部偏好（恢复默认判定）") }
        }
        Spacer(Modifier.height(8.dp))
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空全部偏好？") },
            text = { Text("会删除本机保存的 ${feedback.size} 条反馈，并用缓存的原始分数恢复默认判定；此操作不可撤销。") },
            confirmButton = {
                TextButton(onClick = { confirmClear = false; vm.clearFeedback() }) { Text("清空", color = Color(0xFFD14343)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun LearnStat(name: String, count: Int, dot: Color, modifier: Modifier = Modifier) {
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(dot))
            Spacer(Modifier.width(6.dp))
            Text(name, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(count.toString(), fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun FeedbackRow(f: FeedbackEntity, enabled: Boolean, onRemove: () -> Unit) {
    val context = LocalContext.current
    val keep = f.label == Taste.KEEP
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(42.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFFE8EDF5))
        ) {
            AsyncImage(
                model = ImageRequest.Builder(context).data(ThumbLoader.uriOf(f.photoId)).crossfade(false).build(),
                contentDescription = f.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.clip(RoundedCornerShape(4.dp))
                        .background(if (keep) Color(0xFF2E9E5B) else Color(0xFFD14343))
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                ) {
                    Text(if (keep) "保留" else "可删", color = Color.White, fontSize = 10.sp)
                }
                Spacer(Modifier.width(6.dp))
                Text(f.name, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(
                SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(f.createdAt)),
                fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onRemove, enabled = enabled) { Text("撤销") }
    }
}

@Composable
private fun ActiveReviewPane(vm: AppViewModel, review: ReviewState, busy: Boolean) {
    val context = LocalContext.current
    val current = review.current
    Column(
        Modifier.fillMaxSize().padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (review.items.isEmpty()) "主动复查" else "主动复查 ${review.index + 1}/${review.items.size}",
                fontWeight = FontWeight.Bold, fontSize = 18.sp,
            )
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { vm.exitReview() }, enabled = !busy) { Text("退出") }
        }
        if (busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth().height(6.dp))
            Text("正在记住你的选择，并重排全库判定…", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (review.lastAction != null) {
            Text(review.lastAction, fontSize = 12.sp, color = Color(0xFF2E6BE6))
        }

        if (current == null) {
            Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(if (review.items.isEmpty()) "暂时没有需要复查的照片" else "本轮复查完成", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    Text(
                        if (review.items.isEmpty()) "所有已推理照片要么已有你的反馈，要么离判定边界很远。先去「待删预览」点缩略图右上角 ★ 标记几张也可以。"
                        else "你的选择已保存在本机并生效，相似照片的三档判定已经更新。",
                        fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(onClick = { vm.nextReview() }, enabled = !busy, modifier = Modifier.fillMaxWidth().height(46.dp)) { Text("再推荐一组") }
                    OutlinedButton(onClick = { vm.exitReview() }, enabled = !busy, modifier = Modifier.fillMaxWidth().height(44.dp)) { Text("返回") }
                }
            }
            return@Column
        }

        Box(
            Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(14.dp)).background(Color(0xFF101418)),
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = ImageRequest.Builder(context).data(ThumbLoader.uriOf(current.id)).crossfade(false).build(),
                contentDescription = current.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Text(current.name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
        Text(
            current.reason ?: "当前没有被标为可删（在阈值边界附近，想听听你的意见）",
            fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "这张最接近判定边界，你的选择最能教会模型你的口味；只保存在本机。",
            fontSize = 11.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = { vm.labelCurrent(Taste.KEEP) }, enabled = !busy,
                modifier = Modifier.weight(1f).height(46.dp),
            ) { Text("✓ 保留") }
            Button(
                onClick = { vm.labelCurrent(Taste.DELETE) }, enabled = !busy,
                modifier = Modifier.weight(1f).height(46.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD14343)),
            ) { Text("✕ 可删") }
        }
        TextButton(
            onClick = { vm.skipCurrent() }, enabled = !busy,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        ) { Text("跳过这张") }
    }
}
