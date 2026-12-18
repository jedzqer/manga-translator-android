[中文](./简中教程.md) | English | [Português (Brasil)](./Tutorial_PT_BR.md) | [Русский](./Tutorial_RU.md)

# User Guide

> This guide is maintained for the latest version of the app. Earlier versions may have different screens or features.

For feedback and discussion, join the [Discord server](https://discord.gg/qxfC2kqfr).

**Recommended way to read this guide:** If it is hard to follow, do not force yourself through it. Give the whole guide to an AI and let it walk you through step by step.

- Copy the full text, download this file, or send this page's link to an AI, so that it has the entire guide.
- Then ask: "I want to start using this app. What should I do first?"
- When you get stuck on a step, ask the AI about that step.

---

Read in order of complexity: [Basics: Quick Start](#basics-quick-start) → [Intermediate: Quality and Everyday Use](#intermediate-quality-and-everyday-use) → [Advanced: Requests and Prompts](#advanced-requests-and-prompts). The basics are enough to start reading.

## Basics: Quick Start

### 1. Import a manga

On the **Library** screen:

- Tap **+** in the bottom-right corner to create a folder, then add manga images to it.
- Tap **Import Manga Folder** to import a complete folder.
  - A folder containing chapter subfolders is imported as a collection with child chapters.
  - A folder containing images directly is imported as one manga.
- Tap **Import CBZ/ZIP/PDF** to select multiple archives or PDFs. The app imports them one by one in selection order and shows progress. If one file fails, it continues with the next.
- Ensure that image filenames match their intended reading order, such as `1.jpg`, `2.jpg`, and `3.jpg`.

### 2. Configure an API

The app requires your own API from an AI provider. If you do not have one yet, search online or ask an AI assistant to help you find a provider; check the provider's dashboard for the API URL, key, and model ID.

Set the target in **Settings → Translation target language**. You can enter any language independently of the UI language. For more natural regional wording, specify the variety or region, such as **Brazilian Portuguese**, **Canadian French**, **Traditional Chinese (Taiwan)**, or **American English**. Results depend on the selected provider and model.

Open **AI configuration** in Settings. The setup has three layers — provider, models, roles — so complete them in order.

**1. Save a provider.** Tap the provider button in the first row (it reads **Add API provider** when nothing is saved yet) and fill in:

1. **API Format**: choose **OpenAI compatible**, **OpenAI Responses**, or **Gemini**, according to your provider’s interface.
2. **API URL**: enter the provider's base URL. The app appends `/chat/completions` for **OpenAI compatible** and `/responses` for **OpenAI Responses** when needed. Complete endpoints are kept as entered. Both OpenAI formats append `/models` when fetching the model list; include `/v1` in the base URL if your provider requires it.
3. **API Key**: paste the key generated in the provider dashboard. Keep it private.
4. **API timeout / API maximum retries**: defaults are 300 seconds and 3 attempts; usually leave them unchanged.

After saving, the button shows the provider's domain. Use the **▾** button to switch between saved providers or choose **Add API provider** to save another one. Several providers, or several keys for the same service, can coexist. Changing a provider's URL or API format requires confirming its models' capabilities again.

**2. Add models.** Enter the exact model ID in the second row and tap **Add**, or tap **Fetch Model List** and pick one from the returned list. The app queries Models.dev and pre-fills vision, reasoning and context capabilities; if nothing is found, it shows "Model information unavailable. Set the capabilities manually."

Each model row shows two icons: **Image input** and **Reasoning support**. Bright means supported, dimmed means unsupported, and "?" means unknown. Tap a model to edit these capabilities, select its **Supported reasoning levels**, and open **Model context settings** and **AI Parameter Settings**.

**3. Assign roles.** Tap **Choose translation models**:

- **Main translation model**: the model used for text translation.
- **Visual translation model**: the model used for direct VL translation. Only models marked as vision-capable are listed; the default is **Use main translation model**.
- Reasoning models also show **Thinking mode** (**Use model default**, **Enable thinking** or **Disable thinking**), **Reasoning level** or **Thinking length**, and **AI Parameter Settings**. Leave them at their defaults if unsure.

**4. Choose an OCR model when needed.** With local OCR off or AI OCR supplementation on, open **OCR settings** → **Choose OCR model** and select a saved vision model. If the list is empty, the dialog offers to open **AI configuration**. OCR requests use the selected model provider's URL, key, timeout and retry settings.

> The most common stumbling block is step 3: adding a model is not enough — you must select the main translation model under **Choose translation models** before translation uses it.

> Troubleshooting: if **Fetch Model List** fails, check the API URL, format, key, account access, and network. An authentication error usually means the key is invalid, revoked, or pasted with extra spaces; a model-not-found error means the model ID is mistyped or unavailable to your account. Resolve rate-limit, billing, or quota errors in the provider dashboard; reducing concurrency can help avoid repeated rate limits.

### 3. Translate

For your first run, turn off **Full-text fast translation** and **Vision-language full-page translation**, keep local OCR enabled, and translate a few pages to check your API configuration. For Russian, use API OCR or vision-language translation as described in the intermediate section.

1. Set the source language in the folder and tap **Translate**. Japanese, English, Korean, French, Spanish, Portuguese, German, Italian, Russian, and Chinese are supported. You can also translate a whole collection.
2. Wait for the translation to finish, or tap **Start Reading** after preprocessing to read while pages continue translating.
3. A high-priority notification with sound is sent when background translation finishes. Tap it to return to the library.

> The app automatically switches works that resemble webtoons to **Webtoon Scroll**. Change this in the folder's reading settings when necessary.

For Simplified or Traditional Chinese translations, **Reading Settings → Bubble Layout** lets you choose automatic layout or prefer horizontal or vertical text. Other target languages use automatic layout. The choice is saved per folder (and shared by chapters in a collection) and applies to both reading and exported images. Floating-window text direction is selected separately when floating translation starts.

### 4. Read and adjust bubbles

After translating, open the manga or chapter folder in the library and tap **Typeset folder**. For translated text outside bubbles and bubbles with detected outlines, the app matches the original text color and restores the background behind the lettering where needed. The result appears in the reader and in exports. Tap **Turn off typesetting** to return to the usual display.

**Normal bubbles** are detected speech-bubble regions in the manga; translations are laid out inside their outlines. **Free-text bubbles** are translation boxes for standalone text outside speech bubbles, such as narration or signs; their layout starts from the detected text region. Manually added boxes follow the normal-bubble sizing rules.

- **Adjust text size**: open Settings → **Normal Bubble Settings** and adjust **Normal bubble text fill** and **Free text bubble text fill** separately. Each accepts **20%–100%**, with a default of **100%**, which uses the font size automatically fitted to the text and available space. Lower the percentage to make text smaller or raise it to make text larger, up to the automatically fitted size. For example, 80% uses 80% of that font size. This changes text size without changing bubble size and applies to horizontal and vertical text in both reading and exports. Manually added boxes use the normal bubble text fill setting.
- **Keep original bubble borders visible**: use **Bubble inset** to reduce the area covered by the rendered bubble so it does not cover the manga's original bubble border or nearby artwork. Adjust it gradually to suit the covered area. The free-text bubble size setting controls its coverage: positive values expand it and negative values shrink it. Use the corresponding text fill setting to adjust font size.
- Drag a translated bubble to move it. Changes are saved automatically.
- Double-tap the page to enter or leave zoom mode. In zoom mode, use the cancel control or the `+` and `-` controls to fine-tune bubbles.
- To jump to a page, tap its image filename in the library folder.
- To retranslate pages, return to the library and long-press an image to enter selection mode. Select the pages and tap **Retranslate**. Use **Select All** to retranslate every page; there is no need to delete the manga.
- To add a missing text area, tap the edit button in the top-right corner, tap **+**, place an empty bubble over the text, then confirm with the green checkmark. Webtoon mode allows bubbles to span pages.

> Saved translations are read directly. Changing the language, model, style, or prompts does not automatically retranslate them. Select pages and tap **Retranslate** to replace existing translations.

---

## Intermediate: Quality and Everyday Use

### Translation Options: Cost and Quality

| Option | Requests and cost | Quality and suitable uses |
| --- | --- | --- |
| Ordinary translation: local OCR, supplementation off | Only recognized text is sent to the translation model; usually the cheapest option | Good for clear lettering, regular layouts, and simple content. OCR mistakes affect the translation |
| Ordinary translation + AI OCR supplementation | Regions with low confidence, incomplete or empty recognition, or recognition failures are grouped by page for batch OCR with white-background masks and ID annotations. Long images are requested by detection tile, followed by text translation. Cost depends on affected pages, tiles, and model pricing | Balances cost and recognition quality. It cannot catch every OCR mistake |
| Full-text fast translation + API OCR | Completes API OCR, glossary extraction, and translation in windows; image-recognition requests and costs are higher | Usually the highest-quality combination overall. API OCR can reduce local-recognition errors, while full-text translation keeps character and place names consistent; suitable when final quality matters most |
| Vision-language full-page translation | Sends annotated pages or long-image sections to the selected vision model and skips OCR; usually costs more than local OCR plus text translation | Theoretically the fastest option. Actual speed depends on API response time, concurrency, and image processing; detection and model capabilities still limit results |
| Vision-language translation + moderate page merging | Sends several pages and their sections together, increasing image usage and cost per request; still a higher-budget option | Can reduce request count and let the model use neighboring dialogue as context, but actual speed still depends on the API. Excessive merging can reduce quality or cause omissions |

#### Suggested starting configurations

- **Lowest cost**: turn off full-text fast translation and vision-language translation, use local OCR with supplementation off, and choose an inexpensive text model with adequate translation quality. For works with few recurring names, you can also disable **Glossary Processing**; existing terms remain available as context.
- **Balanced cost and quality**: keep local OCR on and start AI OCR supplementation at **Low**, increasing to **Medium** if recognition is still poor. Configure an inexpensive image-capable OCR model that recognizes the source language well. The main model continues translating the text, so OCR supplementation does not need to use an expensive main model.
- **Highest quality**: usually enable full-text fast translation, turn off local OCR, and use a capable API OCR model together with a strong translation model. This improves OCR accuracy and glossary consistency, but increases requests and cost.
- **Theoretical fastest**: enable vision-language full-page translation and use a fast, highly concurrent vision model. Actual speed depends on the API provider and network conditions, and image costs are usually higher.

Full-text fast translation extracts and accumulates glossary terms in each processing window and generates a plot synopsis of up to 6,000 characters for later windows. The synopsis is saved in the folder separately for each target language, then loaded and updated when translation continues. It does not change saved translations. If the model refuses to perform a translation, please disable this option.

#### OCR supplementation: requests and billing

In the manga library, AI OCR supplementation groups regions by page and recognizes them in batches using white-background masks and ID annotations. **It does not send a separate request for each bubble.** Several regions on a normal, single-tile page can be recognized in one request. Long images are sent by actual detection tile, so one page may require multiple requests.

Both per-request and usage-based billing can be suitable. Compare the number of pages needing supplementation, long-image tile counts, the price per request, and image-input pricing. Medium and High review more regions and may increase the affected pages, tiles, and image usage; region count does not equal request count. Choose an OCR model that accepts images and recognizes the source language.

#### Page merging for translation

- Moderate merging can improve dialogue context and naming consistency while reducing request count and repeated prompts. This may save money on a **translation API** billed per request, but it does not reduce API OCR or supplementation request counts.
- The setting accepts 1–500 pages; 1 disables merging. Text requests are split according to the actual request budget. Vision-language translation merges at most 50 pages per request, even if you select a higher value. Start with 5–15 pages, or smaller batches for vision-language translation, long images, or dense text. Excessively large requests may increase device load, exceed provider limits, or reduce translation quality.
- Pages per request controls how many pages are included in one AI request, not how many pages a chapter can contain. The app automatically sizes processing windows based on available memory and the page-merging setting. Webtoon windows also retain an adjacent page for continuity.

> Draw a box manually around missed text regions to add them to the translation.

### Reading appearance and translation style

- If full-text fast translation is too slow, turn it off to use concurrent page-by-page translation instead.
- Adjust normal or free-text bubble opacity under **Normal Bubble Settings** when bubbles cover too much artwork. If a rendered bubble covers the original bubble border, slightly increase **Bubble inset**. Floating-window bubbles have separate settings.
- **What if a bubble smudges the artwork?** By default, the reader and exports try to erase the original lettering in free-text regions and manually drawn boxes, and adjust the translation’s text color to suit the background. If this smudges outlines, screentones, or bubble borders, open **Settings → Normal Bubble Settings** and turn off **Automatically match the background**.
- Customize the global translation style in Settings, or set a style for a folder. Chapters in a collection share the collection's style. Turning off **Follow Global Style** and leaving the field empty adds no style instruction.
- If meaningless single characters are often translated, add a requirement to the global or folder style, for example "Ignore meaningless single characters; do not transliterate or keep garbled text." Leaving those translations empty removes their bubbles.
- Upload a custom font or enable bold text under **Font Settings**. Normal and floating-window bubbles share this font setting.

### Folder translation options

- **Vision-language full-page translation**: enable it in a folder to send annotated page content to the selected vision model (the main translation model by default) and skip OCR. Long images are sent in sections. It cannot be enabled together with **Full-text fast translation**.
- **Full-text fast translation** automatically sizes processing windows based on memory, completing OCR, glossary extraction, and translation within each window and accumulating terms between batches. Window size does not limit the total pages in a chapter. The first batch needs glossary extraction before translation starts. Cross-page bubbles are handled in Webtoon Scroll only, not ordinary reading mode. A saved plot synopsis is also updated when translation continues, giving later windows context from earlier events without changing saved translations.
- **Glossary Processing**: ordinary and vision-language full-page translation extract and add new terms when enabled. Existing terms take precedence to keep names consistent across later pages. When disabled, existing terms can still be used, but no new terms are saved. Full-text fast translation always enables glossary processing.
- **VL full artwork**: applies to vision-language translation in the manga library. When enabled, the full artwork is preserved with ID annotations, allowing the model to use characters, actions, and scenes as context. When disabled, only bubble and text regions remain, with everything else filled white. Long images are still sent in detection tiles. This controls visual context, while **Translate bubbles only** below controls local OCR regions. Floating translation and API OCR continue to use white-background masks.
- **Translate bubbles only**: saved per folder. Local OCR recognizes detected bubble regions only; if no bubbles are detected anywhere on the page, page text is still recognized. This option is disabled while vision-language translation or API OCR is enabled, but its saved value is retained. Use it to skip text outside bubbles; it may also omit narration or signs.

In Webtoon Scroll, when both adjacent pages have detected regions near their shared edge, the app detects the seam area again to repair bubbles cut by the page boundary before merging across pages. Ordinary horizontal reading does not use this cross-page repair or merging.

### OCR settings

Open **OCR Settings** from Settings:

- **Use local OCR** recognizes text offline with the bundled engines; AI translation still needs a network connection. For Russian, disable local OCR and configure an OCR API, or use vision-language full-page translation.
- **AI OCR supplementation** selects problematic regions at Low, Medium, or High intensity when local OCR is enabled. In the manga library, these are grouped by page for batch API recognition; turning supplementation off uses local recognition only, while Medium and High increase requests. See the cost guidance above.
- Disabling local OCR uses an online OCR API for all regions. Use **Choose OCR model** to select a saved vision model. OCR uses its provider settings.
- **Use API OCR for manually selected bubbles** is independent of supplementation and shared by the reader and floating window. When enabled, manual regions still generate OCR API requests even if supplementation is off.
- Adjust the API timeout in the OCR model’s provider settings when needed. The allowed range is 30 to 1200 seconds.

### Floating-Window Translation

On the Library screen, tap **Floating Translation**. Grant overlay and screen-capture permissions, then choose the translation language for the session. The floating button uses these default gestures; you can reassign single, double, long, and triple taps in **Floating Translation Settings**:

| Action | Result |
| --- | --- |
| Tap the floating button | Recognize and translate text currently on screen |
| Double-tap the floating button | Clear all bubbles |
| Long-press the floating button | Open the menu |

The long-press menu includes:

- **Edit mode**: the overlay receives touch input. Drag bubbles, long-press to delete one, or tap **Add Bubble** and draw a rectangle for text the detector missed. New bubbles are translated after confirmation.
- **Swipe translation**: enter edit mode directly and select regions manually without automatic detection.
- **Translation detection region**: draw and confirm a region on the screen. It takes effect on the next translation; you can also restore the full screen.
- **Exit**: close the floating window.

Floating-window edits exist only for the current session. They reset after a new recognition pass or when the floating window closes. If the screen is blank or screen capture is restricted, the app stops recognition and shows a message. For other missing results, check screen-capture permission and API settings.

#### Floating translation settings

Configure a separate API URL, key, and model for floating translation. Leave these blank to use the main API settings.

- **Vision-language full-page translation** sends an annotated image of the page's bubble and text regions to an image-capable model and skips OCR. Long images are sent in sections. Set its concurrent translation count separately.
- The library's **Pages per request** setting does not apply to floating translation, which currently does not process glossary terms. With vision-language translation off, floating translation shares the OCR settings and supplementation policy; OCR requests use the configuration in **OCR Settings**.
- **Proofreading mode** enters edit mode after every recognition pass.
- **Auto-clear bubbles** clears bubbles automatically when the page changes.
- **Floating-button gestures** let you change what single, double, long, and triple taps do.
- **Bubble display mode** (Android 12 and later): **Translucent** keeps bubbles at most 80% opaque and lets touches pass through to the app underneath. **Opaque** makes bubbles fully opaque, but blocks touches and freezes the screen while they are shown. Use the floating-button gesture settings on the screen instead, for example double tap to clear the screen.

Opaque mode requires at least one floating-button gesture to be assigned to **Clear bubbles**; otherwise, the settings cannot be saved. While bubbles are visible, screen gestures follow the floating button’s single-tap, double-tap, long-press, and triple-tap assignments, but currently only **Clear bubbles** is executed on the opaque screen. When no bubbles are visible or editing is active, touch handling follows the current interface state. Below Android 12, this mode does not block touches to the app underneath.

To adjust floating translation text size, open Settings → **Floating Bubble Settings** → **Floating bubble text fill**. This separate setting also accepts **20%–100%** and defaults to **100%**. Lower it to make text smaller or raise it to restore the automatically fitted size without changing bubble size. It applies only to floating-window translations and does not affect library reading or exports.

### Library management, export, and backups

- **Batch translation**: long-press manga or chapter folders to select them, then tap **Translate** in the bottom toolbar. Within a collection, you can translate one or several selected chapters. The toolbar also provides select all, cancel selection, and delete; long-press icon buttons for hints.
- **Rename chapters**: use the three-dot menu to the right of a chapter folder inside a collection.
- **Continue unfinished tasks**: tasks do not resume automatically after the app process is terminated or restarted. Start translation again manually; the app uses saved OCR and translations to skip completed work.
- Export a folder as CBZ, PDF, or images. The default export directory is `Documents/manga-translate`.
- Clear app cache to remove the floating-translation cache. Saved manga page translations remain available and are not automatically translated again. Use **Retranslate** to replace them.
- Use **Export Manga and Settings** in Settings to create a backup, and **Import Manga and Settings** to restore it.
- Open a collection and tap **Import Chapters** to import child chapters. You can select several chapters at once; empty or duplicate folders are skipped.

---

## Advanced: Requests and Prompts

### AI request settings

**AI API Number of concurrent calls** accepts **1–100**, setting the maximum number of simultaneous AI requests. Start low and increase it after checking provider limits and device load. Higher concurrency does not guarantee faster results; reduce it if requests are rate-limited.

**Pages per request** accepts 1–500; 1 disables page merging. Start with 5–15 pages. Ordinary, full-text fast, and vision-language full-page translation support merging in folder, collection, and batch tasks. Results are saved page by page; vision-language merging sends separate images and is capped at 50 pages per request, even if you select a higher value. The app automatically sizes processing windows based on memory and the page-merging setting; window size does not limit the total pages in a chapter. Larger batches are not always better; see the cost and quality guidance above.

### Model context and text request budgets

In **AI configuration**, tap a model in the model list and open **Model context settings** to enter that model’s maximum input, maximum output, and total context in tokens. The limits belong to the model entry, so identically named models under different providers are configured independently; switching models loads the matching entry.

Leave a field blank if its limit is unknown. The service enforces its actual limits. Enter any known limits so the app can size batches before sending them. Input and output are independent maxima; prompts, source text, reserved output, and a safety margin must also fit within the total context.

These capability limits are separate from the per-request output limit in **AI Parameter Settings**. The text request budget checks the complete input, including prompts and glossary terms, together with reserved output, and splits batches only at page boundaries. If a whole page or the fixed prompt cannot fit, try fewer merged pages, a shorter prompt, or a model with a larger context. Model context settings do not change saved translations or automatically retranslate pages.

### Custom request parameters

Parameters apply to the main provider. A provider cannot have duplicate parameter names.

### Custom prompts

Open **Custom prompts** in Settings. If you only want to change tone or wording, use the global or folder translation style first. Edit prompts when you need to change the model’s instructions.

1. Select a mode: ordinary translation, full-text fast translation, glossary extraction, floating translation, VL full artwork, VL bubble mask, or OCR recognition. Changes apply only to the **current interface language and selected mode**. Configure each interface language separately.
2. Use **Export JSON** to keep a template, then edit directly or load a file with **Import JSON**. Importing only previews a draft. Switching modes retains drafts.
3. Tap **Save current mode** to apply changes. Save each mode separately. To remove a saved customization, tap **Restore built-in prompt for this mode** and confirm; the current mode immediately returns to its built-in prompt.

To back up or transfer all modes, tap **Export prompt pack** and choose where to save the ZIP in the system file picker. It contains all 7 modes for the current interface language, using editor drafts where available and saved or built-in prompts for other modes. **Import prompt pack** validates every file, then immediately replaces and saves all modes for the current language; you do not need to save them individually. Other languages remain unchanged, and validation failure leaves all modes untouched. Keep all 7 exported JSON filenames at the ZIP root, with no missing, duplicate, or extra files. Each JSON file is still limited to 256 KiB.

Files must be standard UTF-8 JSON, no larger than **256 KiB**. Fields and types must match the selected mode’s built-in template. Duplicate keys, extra fields, and `//` or `/* */` comments are not allowed. The `_说明` field in exported files provides format instructions; you may keep it, and it is never sent to the model.

- Keep template fields such as `system_prompt`, `user_prompt_prefix`, and `example_messages`. OCR also requires `batch_prompt`. Text fields must be nonempty. Example messages use `role` and `content`; allowed roles are `system`, `user`, and `assistant`.
- Keep the template’s required `{{STYLE_HINT}}` placeholder, `{{TARGET_LANGUAGE}}` variable in translation prompts, and `<image>` markers. Removing or changing the target-language variable makes validation fail. OCR prompts only recognize source text and do not require a target-language variable.
- Preserve the built-in input/output protocol: structured translations return `items[{id,translation}]`, with every requested ID appearing exactly once. Do not use `text` as the translation field. An empty translation filters out that region. Follow the built-in `glossary_used` protocol for terms. Single-region OCR returns original text or `None`; batch OCR returns `items` by ID.

Passing format validation does not guarantee that your instructions are correct. Try a few pages first. Prompt changes affect future requests; saved translations are not automatically replaced.

---

## Support development

If this app has made it easier to read manga you enjoy, you’re welcome to make a voluntary donation to support continued development and maintenance. Thank you for your support. Feedback and suggestions through the community links above are welcome too.

USDC (Base network):

![USDC donation QR code (Base network)](./reward_USDC.jpg)
