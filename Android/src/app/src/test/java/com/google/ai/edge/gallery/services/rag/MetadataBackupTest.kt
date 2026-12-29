package com.google.ai.edge.gallery.services.rag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MetadataBackupTest {
  @Test
  fun parseBackup_readsEntriesAndIgnoresUnknownFields() {
    val text =
      """
      {
        "schema": 1,
        "createdAtMs": 42,
        "futureField": "ignored",
        "entries": [
          {
            "id": "content://media/1",
            "contentHash": "abc",
            "title": "IMG_1.jpg",
            "kind": "PHOTO",
            "sizeBytes": 123,
            "tags": ["dog", "grass"],
            "description": "black terrier",
            "updatedMs": 7,
            "unknown": true
          }
        ]
      }
      """
        .trimIndent()
    val payload = MetadataBackup.parseBackup(text)
    assertEquals(1, payload.schema)
    assertEquals(42L, payload.createdAtMs)
    assertEquals(1, payload.entries.size)
    val entry = payload.entries[0]
    assertEquals("abc", entry.contentHash)
    assertEquals("IMG_1.jpg", entry.title)
    assertEquals(listOf("dog", "grass"), entry.tags)
    assertEquals("black terrier", entry.description)
  }

  @Test
  fun parseBackup_acceptsSchema2WithPeople() {
    val text =
      """
      {
        "schema": 2,
        "entries": [],
        "facePeople": [
          {"name": "Mom", "locked": true, "hidden": false, "centroid": [0.5, 0.5]}
        ]
      }
      """
        .trimIndent()
    val payload = MetadataBackup.parseBackup(text)
    assertEquals(2, payload.schema)
    assertEquals(1, payload.facePeople.size)
    assertEquals("Mom", payload.facePeople[0].name)
    assertEquals(listOf(0.5f, 0.5f), payload.facePeople[0].centroid)
  }

  @Test
  fun parseBackup_rejectsUnsupportedSchema() {
    val text = """{"schema": 3, "entries": []}"""
    assertThrows(IllegalArgumentException::class.java) { MetadataBackup.parseBackup(text) }
  }

  @Test
  fun parseBackup_rejectsZeroSchema() {
    val text = """{"schema": 0, "entries": []}"""
    assertThrows(IllegalArgumentException::class.java) { MetadataBackup.parseBackup(text) }
  }

  @Test
  fun mergeTags_trimsDeduplicatesAndKeepsExistingFirst() {
    val merged = MetadataBackup.mergeTags(listOf("dog", "cat"), listOf(" cat ", "grass", ""))
    assertEquals(listOf("dog", "cat", "grass"), merged)
  }

  @Test
  fun mergeTags_emptyInputsYieldEmptyList() {
    assertEquals(emptyList<String>(), MetadataBackup.mergeTags(emptyList(), emptyList()))
  }
}
