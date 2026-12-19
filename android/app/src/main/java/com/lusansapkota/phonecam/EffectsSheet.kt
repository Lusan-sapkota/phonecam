package com.lusansapkota.phonecam

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EffectsSheet(
    effects: Effects,
    onChange: (Effects) -> Unit,
    customVersion: Int,
    onPickPhoto: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            val inset = Modifier.padding(horizontal = 24.dp)
            // warm below, blue above, so every filter shows a visible change
            val sample = remember {
                drawBackdrop(Backdrop(R.string.filter, 0xFF4F7BA8.toInt(), 0xFFE0A47A.toInt(), 0x66FFE3A0), 160, 160).asImageBitmap()
            }
            Text(stringResource(R.string.effects), inset, style = MaterialTheme.typography.titleLarge)

            val modes = listOf(R.string.effect_off, R.string.effect_blur, R.string.effect_background)
            SingleChoiceSegmentedButtonRow(inset.fillMaxWidth()) {
                EffectMode.entries.forEachIndexed { i, mode ->
                    SegmentedButton(
                        selected = effects.mode == mode,
                        onClick = { onChange(effects.copy(mode = mode)) },
                        shape = SegmentedButtonDefaults.itemShape(i, EffectMode.entries.size),
                    ) { Text(stringResource(modes[i])) }
                }
            }

            when (effects.mode) {
                EffectMode.Blur -> Row(inset, verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.blur_strength),
                        Modifier.padding(end = 16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Slider(effects.blur, { onChange(effects.copy(blur = it)) }, Modifier.weight(1f))
                }
                EffectMode.Background -> Backgrounds(effects, onChange, customVersion, onPickPhoto)
                EffectMode.Off -> {}
            }

            Text(
                stringResource(R.string.filter),
                inset,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LazyRow(
                contentPadding = PaddingValues(horizontal = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                itemsIndexed(FILTERS) { i, f ->
                    FilterSwatch(sample, f, effects.filter == i) { onChange(effects.copy(filter = i)) }
                }
            }
        }
    }
}

@Composable
private fun Backgrounds(effects: Effects, onChange: (Effects) -> Unit, customVersion: Int, onPickPhoto: () -> Unit) {
    val context = LocalContext.current
    val thumbs = remember { BACKGROUNDS.map { drawBackdrop(it, 224, 128).asImageBitmap() } }
    val custom = remember(customVersion) {
        val file = File(context.filesDir, "background.jpg")
        if (!file.exists()) null
        else BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = 8 })?.asImageBitmap()
    }
    LazyRow(
        contentPadding = PaddingValues(horizontal = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(BACKGROUNDS.indices.toList()) { i ->
            Thumb(thumbs[i], stringResource(BACKGROUNDS[i].name), effects.background == i) {
                onChange(effects.copy(background = i))
            }
        }
        if (custom != null) {
            item {
                Thumb(custom, stringResource(R.string.bg_your_photo), effects.background == CUSTOM_BACKGROUND) {
                    onChange(effects.copy(background = CUSTOM_BACKGROUND))
                }
            }
        }
        item {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier
                        .size(112.dp, 64.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .clickable(onClick = onPickPhoto),
                    Alignment.Center,
                ) {
                    Icon(painterResource(R.drawable.ic_add), stringResource(R.string.bg_pick_photo))
                }
                Text(
                    stringResource(R.string.bg_pick_photo),
                    Modifier.padding(top = 6.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun FilterSwatch(sample: ImageBitmap, filter: Filter, selected: Boolean, onClick: () -> Unit) {
    val m = filter.matrix
    val o = filter.offset
    val colorFilter = remember(filter) {
        ColorFilter.colorMatrix(
            ColorMatrix(
                floatArrayOf(
                    m[0], m[1], m[2], 0f, o[0] * 255,
                    m[3], m[4], m[5], 0f, o[1] * 255,
                    m[6], m[7], m[8], 0f, o[2] * 255,
                    0f, 0f, 0f, 1f, 0f,
                )
            )
        )
    }
    val name = stringResource(filter.name)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Image(
            sample,
            contentDescription = name,
            colorFilter = colorFilter,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(64.dp)
                .then(
                    if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, CircleShape).padding(5.dp)
                    else Modifier
                )
                .clip(CircleShape)
                .clickable(onClick = onClick),
        )
        Text(
            name,
            Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Thumb(image: ImageBitmap, label: String, selected: Boolean, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        val shape = RoundedCornerShape(16.dp)
        Image(
            image,
            contentDescription = label,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(112.dp, 64.dp)
                .clip(shape)
                .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
                .clickable(onClick = onClick),
        )
        Text(
            label,
            Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
