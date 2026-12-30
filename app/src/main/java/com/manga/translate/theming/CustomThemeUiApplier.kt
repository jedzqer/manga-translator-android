package com.manga.translate.theming

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CompoundButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.widget.SwitchCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.tabs.TabLayout
import com.google.android.material.textfield.TextInputLayout
import com.manga.translate.R

object CustomThemeUiApplier {
    fun applyToActivity(activity: ComponentActivity) {
        val palette = ThemePaletteRuntime.customPalette ?: return
        activity.enableEdgeToEdge(
            statusBarStyle = if (palette.lightStatusBar) {
                SystemBarStyle.light(palette.background, palette.background)
            } else {
                SystemBarStyle.dark(palette.background)
            },
            navigationBarStyle = if (palette.isDark) {
                SystemBarStyle.dark(palette.surface)
            } else {
                SystemBarStyle.light(palette.surface, palette.surface)
            }
        )
        apply(activity.window.decorView, palette, SemanticColors(activity))
        activity.window.decorView.setBackgroundColor(palette.background)
    }

    fun apply(root: View) {
        val palette = ThemePaletteRuntime.customPalette ?: return
        apply(root, palette, SemanticColors(root.context))
    }

    private fun apply(view: View, palette: ThemePalette, semantic: SemanticColors) {
        when (view) {
            is BottomNavigationView -> {
                view.backgroundTintList = ColorStateList.valueOf(palette.surface)
                view.itemActiveIndicatorColor = ColorStateList.valueOf(palette.heroStart)
                view.itemIconTintList = checkedColors(palette.heroText, palette.mutedForeground)
                view.itemTextColor = checkedColors(palette.accentContent, palette.mutedForeground)
                return // Material manages the icon and label state lists on its children.
            }
            is MaterialButton -> {
                val fill = view.backgroundTintList?.defaultColor
                val primary = fill == semantic.accent
                if (primary || fill == semantic.buttonFill) {
                    view.backgroundTintList = enabledColors(
                        if (primary) palette.accent else palette.buttonFill, palette.surfaceAlt
                    )
                }
                val label = if (primary) palette.onAccent else when (view.textColors.defaultColor) {
                    semantic.accent -> palette.accentContent
                    semantic.dialogText -> palette.foreground
                    else -> palette.buttonText
                }
                view.setTextColor(enabledColors(label, palette.mutedForeground))
                when (view.iconTint?.defaultColor) {
                    semantic.muted -> view.iconTint = ColorStateList.valueOf(palette.mutedForeground)
                    semantic.accent, semantic.buttonText -> view.iconTint = view.textColors
                }
                return
            }
            is Button -> view.setTextColor(enabledColors(
                if (view is CompoundButton) palette.foreground else palette.buttonText, palette.mutedForeground
            ))
            is TextView -> {
                val current = view.textColors.defaultColor
                val target = when (current) {
                    semantic.accent -> palette.accentContent
                    semantic.muted, semantic.dialogHint -> palette.mutedForeground
                    semantic.buttonText -> palette.buttonText
                    semantic.dialogText -> palette.foreground
                    else -> null
                }
                if (target != null) view.setTextColor(target)
                if (view.hintTextColors?.defaultColor == semantic.dialogHint) {
                    view.setHintTextColor(palette.mutedForeground)
                }
            }
        }
        if (view is TextView && view.compoundDrawableTintList?.defaultColor == semantic.muted) {
            view.compoundDrawableTintList = ColorStateList.valueOf(palette.mutedForeground)
        }
        when (view) {
            is TabLayout -> {
                view.setTabTextColors(palette.mutedForeground, palette.accentContent)
                view.setSelectedTabIndicatorColor(palette.accentContent)
            }
            is FloatingActionButton -> {
                view.backgroundTintList = ColorStateList.valueOf(palette.buttonFill)
                view.imageTintList = ColorStateList.valueOf(palette.buttonText)
            }
            is MaterialToolbar -> view.setNavigationIconTint(palette.foreground)
            is SwitchCompat -> {
                view.thumbTintList = checkedColors(palette.accent, palette.mutedForeground)
                view.trackTintList = switchTrackColors(palette)
            }
            is CompoundButton -> view.buttonTintList = checkedColors(palette.accent, palette.mutedForeground)
            is SeekBar -> {
                view.thumbTintList = ColorStateList.valueOf(palette.accent)
                view.progressTintList = ColorStateList.valueOf(palette.accent)
            }
            is ProgressBar -> view.indeterminateTintList = ColorStateList.valueOf(palette.accent)
            is TextInputLayout -> {
                view.boxStrokeColor = palette.accentContent
                view.defaultHintTextColor = ColorStateList.valueOf(palette.mutedForeground)
                view.hintTextColor = ColorStateList.valueOf(palette.accentContent)
            }
            is ImageView -> recolorImageTint(view, semantic, palette)
        }
        recolorBackground(view, palette, semantic)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) apply(view.getChildAt(index), palette, semantic)
        }
    }

    private fun recolorBackground(view: View, palette: ThemePalette, semantic: SemanticColors) {
        val background = view.background?.mutate() ?: return
        if (background is ColorDrawable) {
            replacementFor(background.color, palette, semantic)?.let(view::setBackgroundColor)
            return
        }
        recolorDrawable(background, palette, semantic)
    }

    private fun recolorDrawable(drawable: Drawable, palette: ThemePalette, semantic: SemanticColors) {
        when (drawable) {
            is GradientDrawable -> drawable.color?.defaultColor?.let { original ->
                replacementFor(original, palette, semantic)?.let { drawable.setColor(it) }
            }
            is LayerDrawable -> repeat(drawable.numberOfLayers) {
                recolorDrawable(drawable.getDrawable(it), palette, semantic)
            }
        }
    }

    private fun replacementFor(
        color: Int,
        palette: ThemePalette,
        semantic: SemanticColors
    ): Int? = when (color) {
        semantic.surface -> palette.surface
        semantic.surfaceAlt -> palette.surfaceAlt
        semantic.accent -> palette.accentContent
        semantic.outline -> palette.outline
        semantic.buttonFill -> palette.buttonFill
        semantic.buttonPressed -> palette.buttonPressed
        semantic.heroStart -> palette.heroStart
        semantic.heroEnd -> palette.heroEnd
        else -> null
    }

    private fun recolorImageTint(view: ImageView, semantic: SemanticColors, palette: ThemePalette) {
        val tint = view.imageTintList ?: return
        val color = tint.defaultColor
        val replacement = when (color) {
            semantic.accent, semantic.dialogText -> palette.accentContent
            semantic.muted, semantic.dialogHint -> palette.mutedForeground
            else -> null
        }
        if (replacement != null) view.imageTintList = ColorStateList.valueOf(replacement)
    }

    private fun enabledColors(enabled: Int, disabled: Int) = ColorStateList(
        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
        intArrayOf(disabled, enabled)
    )

    private fun checkedColors(checked: Int, unchecked: Int) = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
        intArrayOf(checked, unchecked)
    )

    private fun switchTrackColors(palette: ThemePalette) = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
        intArrayOf(withAlpha(palette.accent, 0x66), withAlpha(palette.mutedForeground, 0x4D))
    )

    private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)

    private class SemanticColors(context: Context) {
        val accent = resolve(context, androidx.appcompat.R.attr.colorAccent)
        val muted = resolve(context, R.attr.mutedTextColor)
        val buttonText = resolve(context, R.attr.buttonTextColor)
        val dialogText = resolve(context, R.attr.dialogTextColor)
        val dialogHint = resolve(context, R.attr.dialogHintTextColor)
        val outline = resolve(context, R.attr.outlineColor)
        val surface = resolve(context, R.attr.surfaceColor)
        val surfaceAlt = resolve(context, R.attr.surfaceAltColor)
        val buttonFill = resolve(context, R.attr.buttonFillColor)
        val buttonPressed = resolve(context, R.attr.buttonFillPressedColor)
        val heroStart = resolve(context, R.attr.heroStartColor)
        val heroEnd = resolve(context, R.attr.heroEndColor)

        private fun resolve(context: Context, attr: Int): Int {
            val value = TypedValue()
            context.theme.resolveAttribute(attr, value, true)
            return if (value.resourceId != 0) context.getColor(value.resourceId) else value.data
        }
    }
}
