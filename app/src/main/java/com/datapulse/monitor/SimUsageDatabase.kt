package com.datapulse.monitor

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class SimUsageSummary(
    val slotIndex: Int,
    val carrierName: String,
    val rxBytes: Long,
    val txBytes: Long
) {
    val totalBytes: Long get() = rxBytes + txBytes
}

class SimUsageDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "datapulse_sim_usage.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE sim_usage_log (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                timestamp_ms INTEGER NOT NULL,
                slot_index INTEGER NOT NULL,
                sub_id INTEGER NOT NULL,
                carrier_name TEXT NOT NULL,
                rx_bytes INTEGER NOT NULL,
                tx_bytes INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_sim_usage_ts ON sim_usage_log(timestamp_ms)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS sim_usage_log")
        onCreate(db)
    }

    fun insertDelta(
        timestampMs: Long,
        slotIndex: Int,
        subId: Int,
        carrierName: String,
        rxBytes: Long,
        txBytes: Long
    ) {
        if (rxBytes <= 0L && txBytes <= 0L) return
        val values = ContentValues().apply {
            put("timestamp_ms", timestampMs)
            put("slot_index", slotIndex)
            put("sub_id", subId)
            put("carrier_name", carrierName)
            put("rx_bytes", rxBytes)
            put("tx_bytes", txBytes)
        }
        writableDatabase.insert("sim_usage_log", null, values)
    }

    fun queryByRange(startMs: Long, endMs: Long): Map<Int, SimUsageSummary> {
        val result = mutableMapOf<Int, SimUsageSummary>()
        val sql = """
            SELECT slot_index,
                   MAX(carrier_name) AS carrier_name,
                   SUM(rx_bytes) AS sum_rx,
                   SUM(tx_bytes) AS sum_tx
            FROM sim_usage_log
            WHERE timestamp_ms >= ? AND timestamp_ms <= ?
            GROUP BY slot_index
        """.trimIndent()
        readableDatabase.rawQuery(sql, arrayOf(startMs.toString(), endMs.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                val slot = cursor.getInt(0)
                val carrier = cursor.getString(1) ?: "SIM ${slot + 1}"
                val rx = cursor.getLong(2)
                val tx = cursor.getLong(3)
                result[slot] = SimUsageSummary(
                    slotIndex = slot,
                    carrierName = carrier,
                    rxBytes = rx,
                    txBytes = tx
                )
            }
        }
        return result
    }

    companion object {
        @Volatile
        private var instance: SimUsageDatabase? = null

        fun getInstance(context: Context): SimUsageDatabase {
            return instance ?: synchronized(this) {
                instance ?: SimUsageDatabase(context).also { instance = it }
            }
        }
    }
}
