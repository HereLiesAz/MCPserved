package com.hereliesaz.mcpserved.ui

import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** An app's launcher icon, loaded off the main thread and cached. Blank until it arrives. */
@Composable
fun AppIcon(pkg: String, size: Dp = 48.dp, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val icon by produceState<ImageBitmap?>(initialValue = IconCache.get(pkg), pkg) {
        if (value == null) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    val d: Drawable = context.packageManager.getApplicationIcon(pkg)
                    d.toBitmap(width = 96, height = 96).asImageBitmap()
                }.getOrNull()
            }?.also { IconCache.put(pkg, it) }
        }
    }
    icon?.let { Image(bitmap = it, contentDescription = null, modifier = modifier.size(size)) }
        ?: androidx.compose.foundation.layout.Spacer(modifier.size(size))
}

private object IconCache {
    private val map = object : LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>) = size > 200
    }

    @Synchronized fun get(pkg: String): ImageBitmap? = map[pkg]
    @Synchronized fun put(pkg: String, bmp: ImageBitmap) { map[pkg] = bmp }
}
