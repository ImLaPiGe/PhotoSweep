package com.photosweep.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.photosweep.app.pipeline.Phase
import com.photosweep.app.pipeline.PipelineState
import com.photosweep.app.service.EmbedService

@Composable
fun HomeScreen(vm: AppViewModel, onOpenPreview: () -> Unit) {
    val context = LocalContext.current
    val state by vm.pipeline.collectAsState()
    val stats by vm.stats.collectAsState()
    val readPerm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
    else Manifest.permission.READ_EXTERNAL_STORAGE

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val readOk = if (result.containsKey(readPerm)) result[readPerm] == true
        else ContextCompat.checkSelfPermission(context, readPerm) == PackageManager.PERMISSION_GRANTED
        if (readOk) EmbedService.start(context) else Toast.makeText(context, "需要相册读取权限才能建立索引", Toast.LENGTH_LONG).show()
    }

    fun startWithPermission() {
        val need = ArrayList<String>()
        if (ContextCompat.checkSelfPermission(context, readPerm) != PackageManager.PERMISSION_GRANTED) need.add(readPerm)
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (need.isEmpty()) EmbedService.start(context) else permLauncher.launch(need.toTypedArray())
    }

    val candidates = (stats?.t1 ?: 0) + (stats?.t2 ?: 0)
    val remaining = ((stats?.total ?: 0) - (stats?.embedded ?: 0)).coerceAtLeast(0)

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("相册清扫", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text(
            "全量本地推理 · 不联网 · 不移动原文件",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(phaseLabel(state.phase), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Spacer(Modifier.weight(1f))
                    if (state.phase == Phase.RUNNING && state.etaSeconds >= 0) {
                        Text(
                            "剩余 ${formatEta(state.etaSeconds)}",
                            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                LinearProgressIndicator(
                    progress = { state.progress },
                    modifier = Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(6.dp)),
                )
                Text(
                    "已推理 ${stats?.embedded ?: state.done} / ${stats?.total ?: state.total} 张" +
                        if (state.phase == Phase.RUNNING && state.speedPerSec > 0)
                            " · ${"%.1f".format(state.speedPerSec)} 张/秒" else "",
                    fontSize = 14.sp,
                )
                if (!state.message.isNullOrEmpty()) {
                    Text(state.message, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if ((stats?.failed ?: 0) > 0) {
                    Text("解码/推理失败 ${stats?.failed} 张（已跳过，不影响其余）", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TierCard("确定性", stats?.t1 ?: 0, Color(0xFFE5484D), Modifier.weight(1f))
            TierCard("高置信", stats?.t2 ?: 0, Color(0xFFF5A524), Modifier.weight(1f))
            TierCard("中置信", stats?.t3 ?: 0, Color(0xFF8A94A6), Modifier.weight(1f))
        }

        when (state.phase) {
            Phase.RUNNING -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { EmbedService.pause(context) }, modifier = Modifier.weight(1f).height(48.dp)) { Text("暂停") }
                OutlinedButton(onClick = { EmbedService.stop(context) }, modifier = Modifier.weight(1f).height(48.dp)) { Text("停止") }
            }
            Phase.PAUSED -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { EmbedService.start(context) }, modifier = Modifier.weight(1f).height(48.dp)) { Text("继续") }
                OutlinedButton(onClick = { EmbedService.stop(context) }, modifier = Modifier.weight(1f).height(48.dp)) { Text("停止") }
            }
            Phase.ANALYZING -> Button(onClick = {}, enabled = false, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("正在聚类重复照片…") }
            Phase.STOPPED -> Button(onClick = { startWithPermission() }, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                Text(if (remaining > 0) "继续处理（剩余 $remaining 张）" else "继续")
            }
            else -> Button(onClick = { startWithPermission() }, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                Text(
                    when {
                        state.phase == Phase.DONE -> "扫描新增照片（增量补跑）"
                        remaining > 0 && stats != null -> "继续处理（剩余 $remaining 张）"
                        else -> "开始全量推理"
                    }
                )
            }
        }

        if (candidates > 0) {
            OutlinedButton(onClick = onOpenPreview, modifier = Modifier.fillMaxWidth().height(46.dp)) {
                Text("查看待删候选（$candidates 张）→")
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFEDF1F7))) {
            Text(
                "模型：SigLIP-base-patch16-224（int8，89.7 MB 随包内置，768 维向量），ONNX Runtime 本地推理。\n" +
                    "每张照片都走同一条流水线：缩略图 → 图像塔 → 向量入库 → 文本原型打分 → 阈值分档；无预筛、无抽样。\n" +
                    "首次推理会把模型解包到应用私有目录；全程不申请网络权限，原图路径与文件不做任何移动。",
                fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(12.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun TierCard(name: String, count: Int, dot: Color, modifier: Modifier = Modifier) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = Color.White)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
                Spacer(Modifier.width(6.dp))
                Text(name, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(count.toString(), fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
    }
}

private fun phaseLabel(p: Phase): String = when (p) {
    Phase.IDLE -> "就绪"
    Phase.RUNNING -> "全量推理中"
    Phase.PAUSED -> "已暂停"
    Phase.STOPPED -> "已停止"
    Phase.ANALYZING -> "聚类重复照片"
    Phase.DONE -> "已完成"
    Phase.ERROR -> "出错"
}

private fun formatEta(sec: Long): String {
    if (sec < 0) return "—"
    val m = sec / 60
    val s = sec % 60
    return if (m > 0) "${m} 分 ${s} 秒" else "${s} 秒"
}
