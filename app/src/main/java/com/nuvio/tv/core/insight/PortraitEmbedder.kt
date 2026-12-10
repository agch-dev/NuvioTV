package com.nuvio.tv.core.insight

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/**
 * Turns a portrait into the face embedding Actor Recognition matches against: decode, find the
 * largest face, align, embed. Null when the portrait has no usable face. Implemented by the
 * recognition pipeline (SFace); [modelId] tells cached embeddings of different models apart.
 */
interface PortraitEmbedder {
    val modelId: String
    suspend fun embed(portrait: ByteArray): FloatArray?
}

/**
 * A [PortraitEmbedder] over a face pipeline that works on bitmaps, e.g. YuNet + SFace's "embed
 * the largest face" (null when there's none). The decoded portrait is recycled after use.
 */
fun bitmapPortraitEmbedder(modelId: String, embedLargestFace: (Bitmap) -> FloatArray?): PortraitEmbedder =
    object : PortraitEmbedder {
        override val modelId = modelId
        override suspend fun embed(portrait: ByteArray): FloatArray? {
            val bitmap = BitmapFactory.decodeByteArray(portrait, 0, portrait.size) ?: return null
            return try {
                embedLargestFace(bitmap)
            } finally {
                bitmap.recycle()
            }
        }
    }
