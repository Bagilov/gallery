/*
 * Copyright 2026 Google LLC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.google.ai.edge.gallery.ui.people

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.ai.edge.gallery.services.face.FaceBox
import com.google.ai.edge.gallery.services.face.FaceRow
import com.google.ai.edge.gallery.services.face.PersonCollection
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** UI checks for selecting individual faces and picking a move destination. */
@RunWith(AndroidJUnit4::class)
class PeopleMoveUiTest {
  @get:Rule val composeRule = createComposeRule()

  private fun face(id: String, mediaId: String): FaceRow =
    FaceRow(
      id = id,
      mediaId = mediaId,
      uri = "content://media/external/images/media/$mediaId",
      title = "Photo $mediaId",
      dateMs = 1000L,
      bucket = "",
      box = FaceBox(0f, 0f, 1f, 1f),
      detScore = 0.9f,
      collectionId = 1L,
    )

  @Test
  fun faceGrid_togglesSelectedFace() {
    var selected by mutableStateOf(setOf("f1"))
    var toggled = ""
    composeRule.setContent {
      PersonFaceGrid(
        faces = listOf(face("f1", "1"), face("f2", "2")),
        selectedIds = selected,
        onToggle = {
          toggled = it
          selected = if (it in selected) selected - it else selected + it
        },
      )
    }
    val nodes = composeRule.onAllNodes(isToggleable())
    nodes[0].assertIsOn()
    nodes[1].assertIsOff()
    nodes[0].performClick()
    composeRule.waitForIdle()
    assertEquals("f1", toggled)
    nodes[0].assertIsOff()
  }

  @Test
  fun moveDialog_picksExistingOrNewPerson() {
    var pickedTarget = 0L
    var pickedNew = false
    composeRule.setContent {
      MoveFacesDialog(
        targets = listOf(PersonCollection(7L, "Bob", 3, locked = false, hidden = false)),
        onDismiss = {},
        onMoveTo = { pickedTarget = it },
        onMoveToNew = { pickedNew = true },
      )
    }
    composeRule.onNodeWithText("New person").assertIsDisplayed().performClick()
    assertEquals(true, pickedNew)
    composeRule.onNodeWithText("Bob (3)").assertIsDisplayed().performClick()
    assertEquals(7L, pickedTarget)
  }
}
