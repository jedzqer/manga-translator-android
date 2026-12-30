package com.manga.translate.settings.ui.dialogs

import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.manga.translate.R
import com.manga.translate.databinding.DialogAiProviderBinding
import com.manga.translate.databinding.DialogLlmParamsBinding
import com.manga.translate.databinding.DialogModelContextBinding
import com.manga.translate.model.ApiFormat
import com.manga.translate.model.ThinkingLength
import com.manga.translate.network.RequestProtocolCapabilities
import com.manga.translate.network.LlmClient
import com.manga.translate.network.LlmRequestException
import com.manga.translate.settings.*
import com.manga.translate.settings.ui.SettingsFragment
import com.manga.translate.settings.ui.SettingsSetupDialogs
import com.manga.translate.settings.ui.showTextFallbackSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun SettingsFragment.saveSecurely(save: () -> Unit): Boolean = try {
    save()
    true
} catch (_: Exception) {
    Toast.makeText(requireContext(), R.string.setup_unavailable, Toast.LENGTH_LONG).show()
    false
}

internal class AiModelDialogs(
    private val fragment: SettingsFragment,
    private val settings: SettingsStore,
    private val client: LlmClient,
    private val setupDialogs: SettingsSetupDialogs
) {
    private val context get() = fragment.requireContext()
    private val store get() = settings.aiCatalog
    private fun string(id: Int) = fragment.getString(id)
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density + 0.5f).toInt()
    private fun column(padded: Boolean = true) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        if (padded) setPadding(dp(20), dp(8), dp(20), dp(8))
    }
    private fun row() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun LinearLayout.flex(v: View) = addView(v, LinearLayout.LayoutParams(0, -2, 1f))
    private fun scroll(v: View) = ScrollView(context).apply { clipToPadding = false; addView(v) }
    private fun button(label: String, action: () -> Unit) = MaterialButton(context).apply {
        text = label
        isAllCaps = false
        setOnClickListener { action() }
    }
    private fun choices(title: Int, labels: List<String>, select: (Int) -> Unit) {
        AlertDialog.Builder(context).setTitle(title).setItems(labels.toTypedArray()) { _, i -> select(i) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    fun showCatalog() {
        var active = store.load().let { it.model(it.main)?.provider ?: it.providers.firstOrNull()?.id }
        val body = column()
        val providerRow = row()
        val inputRow = row()
        val input = EditText(context).apply { setSingleLine(); setHint(R.string.model_name_hint) }
        val list = column(false)
        body.addView(providerRow)
        body.addView(inputRow)
        inputRow.flex(input)
        val dialog = AlertDialog.Builder(context).setTitle(R.string.ai_catalog_button).setView(body)
            .setNegativeButton(android.R.string.cancel, null).create()
        var job: Job? = null
        lateinit var refresh: () -> Unit
        fun edit(provider: AiProvider?) = editProvider(provider) { id -> active = id; refresh() }
        fun add(p: AiProvider, raw: String) {
            val existing = store.load().models.find { it.provider == p.id && it.name == raw }
            if (existing != null) { editModel(existing, false, refresh); return }
            job?.cancel()
            job = fragment.viewLifecycleOwner.lifecycleScope.launch {
                val progress = AlertDialog.Builder(context).setMessage(R.string.ai_lookup).create()
                progress.setOnCancelListener { job?.cancel() }
                progress.show()
                val info = try { client.modelDirectory.lookup(p.url, raw) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { null }
                    finally { progress.dismiss() }
                editModel(SavedAiModel(p.id, raw, capabilities = info ?: ModelCapabilities()), info == null) {
                    input.text.clear()
                    refresh()
                }
            }
        }

        val providerButton = button("") { edit(store.load().provider(active)) }
        providerRow.flex(providerButton)
        providerRow.addView(button("▾") {
            val providers = store.load().providers
            choices(R.string.ai_switch_provider, providers.map { it.domain } + string(R.string.ai_new_provider)) { i ->
                active = providers.getOrNull(i)?.id
                refresh()
                if (active == null) edit(null)
            }
        }.apply { contentDescription = string(R.string.ai_switch_provider) })
        inputRow.addView(button(string(R.string.folder_tag_add)) {
            val p = store.load().provider(active)
            val raw = input.text.toString().trim()
            if (p == null) edit(null)
            else if (raw.isBlank()) input.error = string(R.string.model_name_hint)
            else add(p, raw)
        })
        body.addView(button(string(R.string.fetch_models)) {
            val p = store.load().provider(active)
            if (p == null) edit(null) else {
                job?.cancel()
                job = fragment.viewLifecycleOwner.lifecycleScope.launch {
                    val progress = AlertDialog.Builder(context).setMessage(R.string.fetch_models_loading).create()
                    progress.setOnCancelListener { job?.cancel() }
                    progress.show()
                    try {
                        val names = client.fetchModelList(p.url, p.key, p.format, p.timeout * 1000, p.retries)
                        if (names.isEmpty()) Toast.makeText(context, R.string.api_request_error_empty_response, Toast.LENGTH_LONG).show()
                        else choices(R.string.fetch_models_title, names) { add(p, names[it]) }
                    } catch (e: CancellationException) { throw e }
                    catch (e: LlmRequestException) { ModelSelectionDialog(fragment).showFetchError(e.errorCode, e.responseBody) }
                    catch (e: Exception) { ModelSelectionDialog(fragment).showFetchError(e.javaClass.simpleName) }
                    finally { progress.dismiss() }
                }
            }
        })
        body.addView(scroll(list))
        refresh = {
            val catalog = store.load()
            providerButton.text = catalog.provider(active)?.domain ?: string(R.string.ai_new_provider)
            list.removeAllViews()
            catalog.models.forEach { model ->
                val tile = row().apply {
                    setBackgroundResource(R.drawable.bg_action_tile)
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    minimumHeight = dp(48)
                    isFocusable = true
                    setOnClickListener { editModel(model, false, refresh) }
                }
                fun icon(drawable: Int, label: Int, supported: Boolean?) {
                    tile.addView(ImageView(context).apply {
                        setImageResource(drawable)
                        setColorFilter(fragment.resolveColorAttr(android.R.attr.textColorPrimary))
                        alpha = if (supported == true) 1f else 0.35f
                        contentDescription = string(label) + " · " + status(supported)
                    }, dp(24), dp(24))
                    if (supported == null) tile.addView(TextView(context).apply { text = "?" })
                }
                icon(R.drawable.ic_ai_vision, R.string.ai_vision, model.capabilities.vision)
                icon(R.drawable.ic_ai_reasoning, R.string.ai_reasoning, model.capabilities.reasoning)
                tile.flex(TextView(context).apply { text = catalog.label(model); setPadding(dp(8), 0, 0, 0) })
                list.addView(tile, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            }
        }
        refresh()
        dialog.setOnDismissListener { job?.cancel() }
        dialog.show()
    }

    private fun editProvider(existing: AiProvider?, updated: (String?) -> Unit) {
        val p = existing ?: AiProvider()
        val b = DialogAiProviderBinding.inflate(fragment.layoutInflater)
        b.apiUrlInput.setText(p.url)
        b.apiKeyInput.setText(p.key)
        b.apiKeyInput.isSaveEnabled = false
        b.apiUrlInput.doAfterTextChanged { value ->
            if (value.toString().trim() != p.url && b.apiKeyInput.text.toString() == p.key && p.key.isNotBlank()) {
                b.apiKeyInput.text?.clear()
                b.apiKeyInput.error = string(R.string.setup_reenter)
            }
        }
        b.apiTimeoutInput.setText(p.timeout.toString())
        b.apiRetryCountInput.setText(p.retries.toString())
        var format = p.format
        b.apiFormatButton.setText(format.labelRes)
        b.apiFormatButton.setOnClickListener {
            choices(R.string.api_format_button, ApiFormat.entries.map { string(it.labelRes) }) {
                format = ApiFormat.entries[it]
                b.apiFormatButton.setText(format.labelRes)
            }
        }
        val builder = AlertDialog.Builder(context).setTitle(R.string.ai_provider_profiles_button).setView(b.root)
            .setPositiveButton(android.R.string.ok, null).setNegativeButton(android.R.string.cancel, null)
        if (existing != null) builder.setNeutralButton(R.string.folder_delete, null)
        val dialog = builder.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val url = b.apiUrlInput.text.toString().trim()
            val timeout = b.apiTimeoutInput.text.toString().toIntOrNull()
            val retries = b.apiRetryCountInput.text.toString().toIntOrNull()
            when {
                url.toHttpUrlOrNull() == null -> b.apiUrlInput.error = string(R.string.ai_invalid_value)
                timeout == null || timeout !in SettingsStore.MIN_API_TIMEOUT_SECONDS..SettingsStore.MAX_API_TIMEOUT_SECONDS ->
                    b.apiTimeoutInput.error = string(R.string.ai_invalid_value)
                retries == null || retries !in SettingsStore.MIN_API_RETRY_COUNT..SettingsStore.MAX_API_RETRY_COUNT ->
                    b.apiRetryCountInput.error = string(R.string.ai_invalid_value)
                else -> {
                    val saved = p.withConnection(url, b.apiKeyInput.text.toString().trim(), format, timeout, retries)
                    try {
                        store.update { it.saveProvider(p.id, saved) }
                    } catch (_: Exception) {
                        b.apiKeyInput.error = string(R.string.setup_unavailable)
                        return@setOnClickListener
                    }
                    updated(saved.id)
                    dialog.dismiss()
                }
            }
        }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
            val count = store.load().models.count { it.provider == p.id }
            confirmDelete(fragment.getString(R.string.ai_delete_provider, p.domain, count)) {
                if (!fragment.saveSecurely {
                    store.update { c -> c.remove(c.models.filter { it.provider == p.id }.map { it.id }.toSet())
                        .copy(providers = c.providers.filterNot { it.id == p.id }) }
                }) return@confirmDelete
                updated(store.load().providers.firstOrNull()?.id)
                dialog.dismiss()
            }
        }
    }

    private fun confirmDelete(message: String, delete: () -> Unit) {
        AlertDialog.Builder(context).setMessage(message).setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.folder_delete) { _, _ -> delete() }.show()
    }
    private fun status(value: Boolean?) = string(when (value) {
        true -> R.string.ai_supported
        false -> R.string.ai_unsupported
        null -> R.string.memory_size_unknown
    })
    private fun <T> selector(body: LinearLayout, title: Int, values: List<T>, initial: T,
        label: (T) -> String, changed: (T) -> Unit): Button {
        val control = button("") {}
        fun update(value: T) { control.text = string(title) + " · " + label(value) }
        update(initial)
        control.setOnClickListener { choices(title, values.map(label)) { i -> update(values[i]); changed(values[i]) } }
        body.addView(control)
        return control
    }

    private fun editModel(model: SavedAiModel, missing: Boolean, updated: () -> Unit) {
        var cap = model.capabilities
        var params = model.parameters
        val body = column()
        if (missing) body.addView(TextView(context).apply { setText(R.string.ai_missing_metadata) })
        val flags = listOf(null, true, false)
        selector(body, R.string.ai_vision, flags, cap.vision, ::status) { cap = cap.copy(vision = it) }
        val efforts = (listOf("minimal", "low", "medium", "high", "xhigh", "max") + cap.efforts).distinct()
        val effortButton = button("") {}
        fun refreshEfforts() {
            effortButton.isEnabled = cap.reasoning == true
            effortButton.text = listOf(string(R.string.ai_efforts), cap.efforts.joinToString()).filter(String::isNotBlank).joinToString(" · ")
        }
        selector(body, R.string.ai_reasoning, flags, cap.reasoning, ::status) {
            cap = cap.copy(reasoning = it)
            refreshEfforts()
        }
        refreshEfforts()
        body.addView(effortButton)
        effortButton.setOnClickListener {
            val checked = efforts.map { it in cap.efforts }.toBooleanArray()
            AlertDialog.Builder(context).setTitle(R.string.ai_efforts)
                .setMultiChoiceItems(efforts.toTypedArray(), checked) { _, i, on -> checked[i] = on }
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    cap = cap.copy(efforts = efforts.filterIndexed { i, _ -> checked[i] })
                    refreshEfforts()
                }.setNegativeButton(android.R.string.cancel, null).show()
        }
        body.addView(button(string(R.string.model_context_title)) { editLimits(model, cap.limits) { cap = cap.copy(limits = it) } })
        body.addView(button(string(R.string.llm_params_title)) { editGeneration(params) { params = it } })
        lateinit var dialog: AlertDialog
        fun save(test: Boolean) {
            if (!fragment.saveSecurely { store.update { it.save(model.withEdits(cap, params)) } }) return
            dialog.dismiss()
            updated()
            if (test) setupDialogs.confirmTranslation(store.load().api(model.id))
        }
        body.addView(button(string(R.string.setup_save_test)) { save(test = true) })
        val builder = AlertDialog.Builder(context).setTitle(model.name).setView(scroll(body))
            .setPositiveButton(android.R.string.ok, null).setNegativeButton(android.R.string.cancel, null)
        if (store.load().model(model.id) != null) builder.setNeutralButton(R.string.folder_delete, null)
        dialog = builder.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { save(test = false) }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
            confirmDelete(fragment.getString(R.string.ai_provider_profiles_delete_confirm, model.name)) {
                if (!fragment.saveSecurely { store.update { it.remove(setOf(model.id)) } }) return@confirmDelete
                dialog.dismiss()
                updated()
            }
        }
    }

    private fun editLimits(model: SavedAiModel, limits: ModelContextLimits, save: (ModelContextLimits) -> Unit) {
        val b = DialogModelContextBinding.inflate(fragment.layoutInflater)
        b.modelContextScope.text = model.name
        val fields = listOf(b.contextInputLayout to b.contextInputInput, b.contextOutputLayout to b.contextOutputInput,
            b.contextTotalLayout to b.contextTotalInput)
        fields.zip(listOf(limits.maxInputTokens, limits.maxOutputTokens, limits.contextWindowTokens)).forEach { (field, v) ->
            field.first.hint = string(R.string.model_context_unknown)
            field.second.setText(v?.toString())
        }
        val dialog = AlertDialog.Builder(context).setTitle(R.string.model_context_title).setView(b.root)
            .setPositiveButton(android.R.string.ok, null).setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.model_context_clear, null).show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { fields.forEach { it.second.text?.clear(); it.first.error = null } }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val values = fields.map { (layout, input) ->
                val raw = input.text.toString().trim()
                val value = raw.toIntOrNull()?.takeIf { it > 0 }
                layout.error = if (raw.isNotEmpty() && value == null) string(R.string.model_context_invalid) else null
                value
            }
            if (fields.all { it.first.error == null }) { save(ModelContextLimits(values[0], values[1], values[2])); dialog.dismiss() }
        }
    }

    private fun editGeneration(params: LlmParameterSettings, save: (LlmParameterSettings) -> Unit) {
        val b = DialogLlmParamsBinding.inflate(fragment.layoutInflater)
        val fields = listOf(b.temperatureInput, b.topPInput, b.topKInput, b.maxOutputTokensInput, b.frequencyPenaltyInput, b.presencePenaltyInput)
        val values = listOf(params.temperature, params.topP, params.topK, params.maxOutputTokens, params.frequencyPenalty, params.presencePenalty)
        fields.zip(values).forEach { (field, value) -> field.setText(value?.toString()) }
        val dialog = AlertDialog.Builder(context).setTitle(R.string.llm_params_title).setView(b.root)
            .setPositiveButton(android.R.string.ok, null).setNegativeButton(android.R.string.cancel, null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val parsed = fields.mapIndexed { i, field ->
                val raw = field.text.toString().trim()
                val number: Number? = if (i in 2..3) raw.toIntOrNull()?.takeIf { it > 0 }
                    else raw.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
                field.error = if (raw.isNotEmpty() && number == null) string(R.string.ai_invalid_value) else null
                number
            }
            if (fields.any { it.error != null }) return@setOnClickListener
            save(params.copy(temperature = parsed[0]?.toDouble(), topP = parsed[1]?.toDouble(), topK = parsed[2]?.toInt(),
                maxOutputTokens = parsed[3]?.toInt(), frequencyPenalty = parsed[4]?.toDouble(), presencePenalty = parsed[5]?.toDouble()))
            dialog.dismiss()
        }
    }

    fun showRoles() {
        val catalog = store.load()
        if (catalog.models.isEmpty()) {
            AlertDialog.Builder(context).setMessage(R.string.ai_none).setPositiveButton(R.string.ai_catalog_button) { _, _ -> showCatalog() }
                .setNegativeButton(android.R.string.cancel, null).show()
            return
        }
        var main = catalog.main
        var vl = catalog.vl
        val drafts = mutableMapOf<String, LlmParameterSettings>()
        val body = column()
        lateinit var dialog: AlertDialog
        fun save(): Boolean {
            if (!fragment.saveSecurely {
                store.update { c -> c.copy(main = main, vl = vl, models = c.models.map { m ->
                    drafts[m.id]?.let { m.copy(parameters = it) } ?: m
                }) }
            }) return false
            dialog.dismiss()
            fragment.reloadSettingsUiFromStore()
            return true
        }
        fun render() {
            body.removeAllViews()
            fun role(visual: Boolean) {
                val id = if (visual) vl else main
                val title = if (visual) R.string.ai_vl_model else R.string.ai_main_model
                val options = catalog.models.filter { !visual || it.capabilities.vision == true }
                val labels = options.map(catalog::label)
                val fallback = string(if (visual) R.string.ai_follow_main else R.string.ai_none)
                val model = catalog.model(id)
                body.addView(button(string(title) + " · " + (model?.let(catalog::label) ?: fallback)) {
                    choices(title, if (visual) listOf(fallback) + labels else labels) { i ->
                        if (visual) vl = options.getOrNull(i - 1)?.id else main = options[i].id
                        render()
                    }
                })
                if (model == null) return
                val params = drafts[model.id] ?: model.parameters
                fun change(p: LlmParameterSettings) { drafts[model.id] = p; render() }
                if (model.capabilities.reasoning == true) {
                    val protocol = RequestProtocolCapabilities.resolve(requireNotNull(catalog.api(id)))
                    val modeChoices = buildList<Boolean?> {
                        add(null)
                        if (protocol.supportsThinkingBudget) add(true)
                        if (protocol.supportsThinkingOff) add(false)
                    }
                    if (modeChoices.size > 1 || params.enableThinking != null) {
                        selector(body, R.string.thinking_mode_title, modeChoices, params.enableThinking?.takeIf { it in modeChoices },
                            { mode -> string(when (mode) {
                                true -> R.string.llm_param_enable_thinking
                                false -> R.string.thinking_mode_disabled
                                null -> R.string.thinking_mode_model_default
                            }) }) { mode ->
                            change(params.copy(enableThinking = mode, effort = null, thinkingLength = ThinkingLength.AUTO))
                        }
                    }
                    if (params.enableThinking != false || !protocol.supportsThinkingOff) {
                        if (protocol.supportsNamedEffort && model.capabilities.efforts.isNotEmpty()) {
                            selector(body, R.string.ai_effort, listOf(null) + model.capabilities.efforts, params.effort,
                                { it ?: string(R.string.thinking_mode_model_default) }) { effort ->
                                change(params.copy(effort = effort, enableThinking = params.enableThinking.takeIf { it == true },
                                    thinkingLength = ThinkingLength.AUTO))
                            }
                        }
                        if (protocol.supportsThinkingBudget && (!protocol.supportsNamedEffort || params.effort == null)) {
                            selector(body, R.string.thinking_length_title, ThinkingLength.entries, params.thinkingLength,
                                { string(it.labelRes) }) { length ->
                                change(params.copy(thinkingLength = length, effort = null,
                                    enableThinking = if (length == ThinkingLength.AUTO) params.enableThinking else true))
                            }
                        }
                    }
                }
                body.addView(button(string(R.string.llm_params_title)) { editGeneration(params, ::change) })
            }
            role(false)
            role(true)
            body.addView(button(string(R.string.text_fallback_settings)) {
                if (main == catalog.main && vl == catalog.vl && drafts.isEmpty()) {
                    fragment.showTextFallbackSettings()
                } else {
                    AlertDialog.Builder(context).setMessage(R.string.setup_save_roles)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            if (save()) fragment.showTextFallbackSettings()
                        }.show()
                }
            })
        }
        render()
        dialog = AlertDialog.Builder(context).setTitle(R.string.ai_roles_button).setView(scroll(body))
            .setPositiveButton(android.R.string.ok, null).setNegativeButton(android.R.string.cancel, null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { save() }
    }
}
