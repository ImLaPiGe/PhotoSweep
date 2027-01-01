package com.photosweep.app

import android.app.Application
import com.photosweep.app.core.PrototypeModel
import com.photosweep.app.data.AppDatabase
import com.photosweep.app.pipeline.TasteRescorer

class App : Application() {
    val db: AppDatabase by lazy { AppDatabase.get(this) }

    /** 文本原型打分器（assets/prototypes.json，237 KB），首次访问在后台线程加载 */
    val proto: PrototypeModel by lazy {
        val text = assets.open("prototypes.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        PrototypeModel.parse(text)
    }

    /** 反馈偏好重算器（同一进程内共享互斥锁，避免 UI 与服务并发重算打架） */
    val rescorer: TasteRescorer by lazy { TasteRescorer(db, proto) }
}
