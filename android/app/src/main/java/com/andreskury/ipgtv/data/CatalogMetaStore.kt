package com.andreskury.ipgtv.data

import com.andreskury.ipgtv.data.sync.CatalogMeta
import kotlinx.serialization.json.Json
import java.io.File

/** Category / country display names, kept as a tiny JSON file next to the database. */
object CatalogMetaStore {
    private lateinit var file: File
    private val json = Json { ignoreUnknownKeys = true }

    fun init(dir: File) { file = File(dir, "catalog_meta.json") }

    fun read(): CatalogMeta = runCatching { json.decodeFromString(CatalogMeta.serializer(), file.readText()) }.getOrDefault(CatalogMeta())

    fun write(meta: CatalogMeta) { file.writeText(json.encodeToString(CatalogMeta.serializer(), meta)) }
}
