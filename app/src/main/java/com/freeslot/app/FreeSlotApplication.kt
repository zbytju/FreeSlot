package com.freeslot.app

import android.app.Application
import com.freeslot.app.data.FreeSlotDatabase
import com.freeslot.app.data.FreeSlotPrefs
import com.freeslot.app.sync.ScheduleSyncRepository
import com.freeslot.app.sync.SystemCalendarReader

class FreeSlotApplication : Application() {
    lateinit var database: FreeSlotDatabase
        private set
    lateinit var prefs: FreeSlotPrefs
        private set
    lateinit var calendarReader: SystemCalendarReader
        private set
    lateinit var repository: ScheduleSyncRepository
        private set

    override fun onCreate() {
        super.onCreate()
        database = FreeSlotDatabase.getInstance(this)
        prefs = FreeSlotPrefs(this)
        calendarReader = SystemCalendarReader(this)
        repository = ScheduleSyncRepository(this, database, prefs, calendarReader)
    }
}
