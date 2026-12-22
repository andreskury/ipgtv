package com.andreskury.ipgtv.search

import android.app.SearchManager
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.BaseColumns
import com.andreskury.ipgtv.graph
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Channel suggestions for the system search (Android TV global search and the search dialog).
 * Picking one opens ipgtv://channel/<id>, which plays it.
 */
class SearchProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val query = (selectionArgs?.firstOrNull() ?: uri.lastPathSegment)
            ?.takeUnless { it == SearchManager.SUGGEST_URI_PATH_QUERY }.orEmpty().trim()
        val limit = uri.getQueryParameter(SearchManager.SUGGEST_PARAMETER_LIMIT)?.toIntOrNull()?.coerceIn(1, 50) ?: 20
        val cursor = MatrixCursor(COLUMNS)
        if (query.length < 2) return cursor
        val g = context?.graph ?: return cursor
        // A cold start loads the catalog from the database first.
        runBlocking { withTimeoutOrNull(3_000) { g.repo.catalog.first { it.all.isNotEmpty() } } } ?: return cursor
        g.repo.search(query, limit).ifEmpty { g.repo.search(query, limit, includeFiltered = true) }.forEachIndexed { i, ch ->
            cursor.addRow(
                arrayOf<Any?>(
                    i, ch.name,
                    listOfNotNull(ch.country, ch.categories.firstOrNull()?.replaceFirstChar { it.uppercase() }, ch.bestQuality).joinToString(" · "),
                    ch.logo, "ipgtv://channel/${Uri.encode(ch.id)}", ch.id,
                    // Android TV search extras: a live channel, not a film.
                    1, "video/*",
                ),
            )
        }
        return cursor
    }

    override fun getType(uri: Uri): String = SearchManager.SUGGEST_MIME_TYPE
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        private val COLUMNS = arrayOf(
            BaseColumns._ID,
            SearchManager.SUGGEST_COLUMN_TEXT_1,
            SearchManager.SUGGEST_COLUMN_TEXT_2,
            SearchManager.SUGGEST_COLUMN_RESULT_CARD_IMAGE,
            SearchManager.SUGGEST_COLUMN_INTENT_DATA,
            SearchManager.SUGGEST_COLUMN_INTENT_DATA_ID,
            SearchManager.SUGGEST_COLUMN_IS_LIVE,
            SearchManager.SUGGEST_COLUMN_CONTENT_TYPE,
        )
    }
}
