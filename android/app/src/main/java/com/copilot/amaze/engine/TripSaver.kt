package com.copilot.amaze.engine

import com.copilot.amaze.core.TripBook
import com.copilot.amaze.core.TripRow

/**
 * Keeps the real car's trips safe on the disk and in the phone's queue.
 *
 * The running trip lives in its own small file (the trip book), saved every 15 s, at each stop
 * and the moment data is lost. `trips.csv` is rewritten only when the engine goes off or a trip
 * ends, and always before the book forgets that trip, so a power cut at any point loses neither.
 *
 * Not thread-safe: call from one thread (the engine worker).
 */
class TripSaver(
    private val store: Store,
    private val book: TripBook,
    private val lifetimeKm: () -> Double?,
    private val toPhone: (TripRow) -> Unit
) {
    /** Newest first, with the running trip. */
    var history: List<TripRow> = emptyList()
        private set

    private var lastRow: TripRow? = null
    private var lastAt = Long.MIN_VALUE / 2
    private var tripEnded = false

    /** At app start. A trip that a power cut kept out of trips.csv is put there now. */
    fun load() {
        store.read(store.tripBookFile)?.let { book.load(it) }
        history = store.trips()
        val open = book.current()?.takeIf { it.km >= MIN_KM } ?: return
        val saved = history.firstOrNull { it.key == open.key }
        val row = open.copy(totalKm = open.totalKm ?: saved?.totalKm)
        if (saved == null || Store.tripLine(saved) != Store.tripLine(row)) put(row, toDisk = true) else lastRow = row
    }

    /** Call often: saves the running trip every 15 s, or at once when the car has just [stopped]. */
    fun tick(now: Long, stopped: Boolean = false) {
        if (tripEnded) saveBook()
        if (!stopped && now - lastAt < EVERY_MS) return
        lastAt = now
        if (book.dirty) saveBook()
        update(toDisk = false)
    }

    /** Data was lost, USB closed or the engine went off: the power may be next. */
    fun flush() {
        saveBook()
        update(toDisk = true)
    }

    /** The book closed a trip and starts the next one. Returns the row as saved. */
    fun finished(row: TripRow): TripRow {
        val r = row.copy(totalKm = row.totalKm ?: lifetimeKm())
        put(r, toDisk = true)
        lastRow = null
        tripEnded = true
        return r
    }

    private fun update(toDisk: Boolean) {
        val row = book.current()?.takeIf { it.km >= MIN_KM } ?: return
        val r = row.copy(totalKm = row.totalKm ?: lifetimeKm())
        if (r != lastRow) put(r, toDisk) else if (toDisk) store.putTrip(r, toDisk = true)
    }

    private fun put(r: TripRow, toDisk: Boolean) {
        lastRow = r
        // After a power cut the book can be a few seconds behind what trips.csv already has.
        if (history.any { it.key == r.key && it.km > r.km + 0.01 }) return
        store.putTrip(r, toDisk)
        history = store.trips()
        toPhone(r)
    }

    private fun saveBook() {
        tripEnded = false
        store.save(store.tripBookFile, book.toJson())
    }

    companion object {
        const val EVERY_MS = 15_000L
        /** Shorter ones are not trips. */
        private const val MIN_KM = 0.1
    }
}
