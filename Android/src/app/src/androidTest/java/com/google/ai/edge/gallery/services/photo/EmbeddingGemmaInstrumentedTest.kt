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

package com.google.ai.edge.gallery.services.photo

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.gallery.data.Accelerator
import com.google.ai.edge.gallery.services.semanticretrieval.GemmaEmbeddingModelStore
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented check of the on-device EmbeddingGemma image embedding step used by
 * [PhotoDescriptionService]: loads the downloaded EmbeddingGemma-2 model and embeds a small image.
 */
@RunWith(AndroidJUnit4::class)
class EmbeddingGemmaInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  @Test
  fun embeds_image_with_embeddinggemma_on_cpu() = runBlocking {
    val modelFile =
      File(
        context.getExternalFilesDir(null),
        "EmbeddingGemma_2/86b903a293f96d042bb92e1b7af333d94114458f/embeddinggemma-2-740m.litertlm",
      )
    assumeTrue("EmbeddingGemma-2 model not on device: ${modelFile.path}", modelFile.exists())

    val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
    for (x in 0 until 64) for (y in 0 until 64) {
      bitmap.setPixel(x, y, if (x < 32) Color.RED else Color.BLUE)
    }
    val bytes =
      ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()

    val embedder =
      GemmaEmbeddingModelStore.getOrCreateEmbedder(
        modelPath = modelFile.path,
        accelerator = Accelerator.CPU,
        context = context,
        visionAccelerator = Accelerator.CPU,
      )
    val embedding = embedder.generateImageEmbedding(bytes)
    assertNotNull("generateImageEmbedding returned null", embedding)
    assertTrue("embedding is empty", embedding!!.isNotEmpty())
    println("EmbeddingGemma image embedding: ${PhotoDescriptionService.embeddingSummary(embedding)}")
  }
}
