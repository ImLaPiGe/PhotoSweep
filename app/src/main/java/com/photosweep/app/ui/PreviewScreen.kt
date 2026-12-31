package com.photosweep.app.ui

import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.photosweep.app.data.PhotoEntity
import com.photosweep.app.ml.ThumbLoader
import kotlinx.coroutines.launch

@Composable
fun PreviewScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val list1 by vm.tier1.collectAsState()
    val list2 by vm.tier2.collectAsState()
    val list3 by vm.tier3.collectAsState()
    val selected by vm.selected.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(1) }
    LaunchedEffect(list1, list2) { vm.applyDefaultSelection() }

    val lists = when (tab) {
        1 -> list1
        2 -> list2
        else -> list3
    }
    var pendingIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

    val trashLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode == android.app.Activity.RESULT_OK) {
            val ids = pendingIds
            vm.markTrashed(ids)
            Toast.makeText(context, "已移入系统回收站 ${ids.size} 张（30 天内可恢复）", Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(context, "已取消删除", Toast.LENGTH_SHORT).show()
        }
        pendingIds = emptySet()
    }

    Column(Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = tab - 1) {
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("确定性 ${list1.size}", fontSize = 13.sp) })
            Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("高置信 ${list2.size}", fontSize = 13.sp) })
            Tab(selected = tab == 3, onClick = { tab = 3 }, text = { Text("中置信 ${list3.size}", fontSize = 13.sp) })
        }
        Text(
            hintFor(tab),
            fontSize = 12.sp, lineHeight = 16.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "已选 ${selected.size} 张",
                fontWeight = FontWeight.SemiBold, fontSize = 13.sp,
                modifier = Modifier.padding(start = 6.dp),
            )
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { vm.setSelection(selected + lists.map { it.id }) }) { Text("全选本档") }
            TextButton(onClick = { vm.clearSelection() }) { Text("清空") }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (lists.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(top = 72.dp), contentAlignment = Alignment.Center) {
                        Text(
                            "这一档暂无照片\n请先到「扫描」页跑完一次全量推理",
                            fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            items(lists, key = { it.id }) { p ->
                PhotoCell(p = p, checked = p.id in selected, onToggle = { vm.toggle(p.id) })
            }
        }

        Surface(shadowElevation = 8.dp, color = Color.White) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(
                    "删除 = 移入系统回收站（保留 30 天可恢复）；不改动原文件路径与相册索引；删除前自动导出清单 JSON 留底",
                    fontSize = 11.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        val ids = selected.toList()
                        if (ids.isEmpty()) return@Button
                        scope.launch {
                            runCatching { vm.writeManifest(ids.toSet()) }
                            pendingIds = ids.toSet()
                            val uris: List<Uri> = ids.map {
                                ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it)
                            }
                            try {
                                val pi = MediaStore.createTrashRequest(context.contentResolver, uris, true)
                                trashLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                            } catch (t: Throwable) {
                                Toast.makeText(context, "无法发起回收站请求：${t.message}", Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    enabled = selected.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    Text(if (selected.isEmpty()) "请先勾选照片" else "移入系统回收站（${selected.size} 张）")
                }
            }
        }
    }
}

@Composable
private fun PhotoCell(p: PhotoEntity, checked: Boolean, onToggle: () -> Unit) {
    val context = LocalContext.current
    val dupMember = p.dupLeader > 0 && p.dupLeader != p.id
    val reason = if (dupMember) (p.dupReason ?: "") else (p.reason ?: "")
    Box(
        Modifier.aspectRatio(1f).clip(RoundedCornerShape(10.dp)).background(Color(0xFFE8EDF5)).clickable { onToggle() }
    ) {
        AsyncImage(
            model = ImageRequest.Builder(context).data(ThumbLoader.uriOf(p.id)).crossfade(false).build(),
            contentDescription = p.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Checkbox(
            checked = checked,
            onCheckedChange = { onToggle() },
            modifier = Modifier.align(Alignment.TopStart).padding(2.dp),
            colors = CheckboxDefaults.colors(
                checkedColor = Color(0xFF2E6BE6),
                uncheckedColor = Color.White,
                checkmarkColor = Color.White,
            ),
        )
        if (reason.isNotEmpty()) {
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Color(0xB3000000)).padding(horizontal = 5.dp, vertical = 4.dp)
            ) {
                Text(
                    reason, color = Color.White, fontSize = 10.sp, lineHeight = 12.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun hintFor(tab: Int): String = when (tab) {
    1 -> "确定性：重复组中除组长外的照片 + 强特征命中，默认已全选"
    2 -> "高置信：语义特征明显，默认已全选，建议快速过目"
    else -> "中置信：仅供人工排查，默认不勾选，请逐张确认"
}
