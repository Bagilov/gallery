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

package com.google.ai.edge.gallery.ui.aigallery

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Layout checks for the Duplicates screen (Material 3 compact composition): header controls are
 * inside the screen, do not overlap each other, have 48dp touch targets, and the contextual trash
 * bar is hidden while nothing is selected.
 */
@RunWith(AndroidJUnit4::class)
class DuplicatesScreenLayoutTest {
  @get:Rule val composeRule = createComposeRule()

  @Test
  fun header_controls_are_sized_inset_and_do_not_overlap() {
    composeRule.setContent { DuplicatesScreen(navigateUp = {}) }
    composeRule.waitForIdle()

    val root = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
    val back =
      composeRule.onNodeWithTag("dupes-back").assertIsDisplayed()
        .fetchSemanticsNode().boundsInRoot
    val more =
      composeRule.onNodeWithTag("dupes-overflow").assertIsDisplayed()
        .fetchSemanticsNode().boundsInRoot
    val title =
      composeRule.onNodeWithText("Duplicates").assertIsDisplayed()
        .fetchSemanticsNode().boundsInRoot

    // Touch targets are >= 48dp.
    val minTouchPx = with(composeRule.density) { 48.dp.toPx() }
    for ((name, b) in listOf("back" to back, "overflow" to more)) {
      assertTrue("$name touch width ${b.width} < $minTouchPx", b.width >= minTouchPx)
      assertTrue("$name touch height ${b.height} < $minTouchPx", b.height >= minTouchPx)
    }

    for (b in listOf(back, more, title)) {
      assertTrue("element outside screen: $b (root $root)", b.left >= root.left)
      assertTrue("element outside screen: $b (root $root)", b.right <= root.right)
      assertTrue("element outside screen: $b (root $root)", b.top >= root.top)
      assertTrue("element outside screen: $b (root $root)", b.bottom <= root.bottom)
    }
    assertFalse("back overlaps overflow", back.overlaps(more))
    assertFalse("back overlaps title", back.overlaps(title))
    assertFalse("overflow overlaps title", more.overlaps(title))

    // No selection -> contextual bottom bar (and its trash action) is hidden.
    composeRule.onAllNodesWithText("To trash", substring = true).assertCountEquals(0)
    composeRule.onNodeWithText("AI recommendation").assertIsDisplayed()
    composeRule.onNodeWithText("Similarity threshold", substring = true).assertIsDisplayed()
    composeRule.onNodeWithText("Protect favorites").assertIsDisplayed()
  }

  @Test
  fun controls_collapse_into_a_handle_and_expand_again() {
    composeRule.setContent { DuplicatesScreen(navigateUp = {}) }
    composeRule.waitForIdle()

    composeRule.onNodeWithTag("dupes-controls-toggle").assertIsDisplayed().performClick()
    composeRule.waitForIdle()

    composeRule.onAllNodesWithText("Protect favorites").assertCountEquals(0)
    composeRule.onAllNodesWithText("AI recommendation").assertCountEquals(0)
    composeRule.onNodeWithText("Similarity threshold", substring = true).assertIsDisplayed()

    composeRule.onNodeWithTag("dupes-controls-toggle").performClick()
    composeRule.waitForIdle()

    composeRule.onNodeWithText("Protect favorites").assertIsDisplayed()
    composeRule.onNodeWithText("AI recommendation").assertIsDisplayed()
  }
}
