package fr.monsolaire.app

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import fr.monsolaire.core.GridSlot
import fr.monsolaire.core.Sample

/** Historique conservé sur le téléphone : relevés périodiques et créneaux relus dans le Pro 3EM. */
class HistoryStore(context: Context) : SQLiteOpenHelper(context, "history.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE sample(time INTEGER PRIMARY KEY, grid REAL, solar REAL, counter REAL, storage REAL)")
        db.execSQL("CREATE TABLE slot(time INTEGER PRIMARY KEY, net REAL NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun add(s: Sample) {
        writableDatabase.insertWithOnConflict("sample", null, ContentValues().apply {
            put("time", s.timeMs)
            put("grid", s.gridW)
            put("solar", s.solarW)
            put("counter", s.solarCounterWh)
            put("storage", s.storageW)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun addSlots(slots: List<GridSlot>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            slots.forEach {
                db.insertWithOnConflict("slot", null, ContentValues().apply {
                    put("time", it.startSec)
                    put("net", it.netWh)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun lastSlot(): Long? = readableDatabase.rawQuery("SELECT MAX(time) FROM slot", null)
        .use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }

    fun firstTimeMs(): Long? = readableDatabase.rawQuery(
        "SELECT MIN(t) FROM (SELECT MIN(time) AS t FROM sample UNION ALL SELECT MIN(time) * 1000 FROM slot)", null,
    ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }

    fun lastCounterMs(): Long? = readableDatabase.rawQuery("SELECT time FROM sample WHERE counter IS NOT NULL ORDER BY time DESC LIMIT 1", null)
        .use { c -> if (c.moveToFirst()) c.getLong(0) else null }

    /**
     * Relevés de la période, plus de quoi raccorder les bords : le relevé voisin, et la lecture voisine
     * du compteur de production, cherchée jusqu'à 30 jours plus loin.
     */
    fun samples(fromMs: Long, toMs: Long): List<Sample> = readableDatabase.rawQuery(
        """SELECT time, grid, solar, counter, storage FROM sample
           WHERE time >= COALESCE(
                   (SELECT MAX(time) FROM sample WHERE time < ?1 AND time > ?1 - $REACH_MS AND counter IS NOT NULL),
                   (SELECT MAX(time) FROM sample WHERE time < ?1), ?1)
             AND time <= COALESCE(
                   (SELECT MIN(time) FROM sample WHERE time >= ?2 AND time < ?2 + $REACH_MS AND counter IS NOT NULL),
                   (SELECT MIN(time) FROM sample WHERE time >= ?2), ?2)
           ORDER BY time""",
        arrayOf("$fromMs", "$toMs"),
    ).use { c ->
        buildList { while (c.moveToNext()) add(Sample(c.getLong(0), c.real(1), c.real(2), c.real(3), c.real(4))) }
    }

    fun slots(fromMs: Long, toMs: Long): List<GridSlot> = readableDatabase.rawQuery(
        "SELECT time, net FROM slot WHERE time >= ?1 AND time < ?2 ORDER BY time",
        arrayOf("${fromMs / 1000}", "${toMs / 1000}"),
    ).use { c -> buildList { while (c.moveToNext()) add(GridSlot(c.getLong(0), c.getDouble(1))) } }

    private companion object { const val REACH_MS = 30L * 86_400_000 }

    private fun Cursor.real(i: Int) = if (isNull(i)) null else getDouble(i)
}
