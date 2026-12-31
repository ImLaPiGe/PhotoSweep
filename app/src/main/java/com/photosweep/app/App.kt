package com.photosweep.app

import android.app.Application
import com.photosweep.app.data.AppDatabase

class App : Application() {
    val db: AppDatabase by lazy { AppDatabase.get(this) }
}
