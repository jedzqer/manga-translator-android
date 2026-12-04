package com.manga.translate.model

import android.content.Context
import com.manga.translate.platform.PromptAssetResolver
import com.manga.translate.R

enum class BubbleLayoutMode(val labelRes: Int) {
    AUTO(R.string.folder_bubble_layout_auto),
    VERTICAL(R.string.folder_bubble_layout_vertical),
    HORIZONTAL(R.string.folder_bubble_layout_horizontal);

    companion object {
        fun allowsDirectionPreference(context: Context) =
            PromptAssetResolver.translationTargetKey(context) in setOf("zh_hans", "zh_hant")

        fun fromPreference(context: Context, value: String?): BubbleLayoutMode =
            if (allowsDirectionPreference(context)) entries.firstOrNull { it.name == value } ?: AUTO else AUTO

        fun fromHorizontal(horizontal: Boolean) = if (horizontal) HORIZONTAL else VERTICAL
    }
}
