[中文](./简中教程.md) | English | [Português (Brasil)](./Tutorial_PT_BR.md) | [Русский](./Tutorial_RU.md)

# User Guide

[Project home](../README_EN.md) · [API setup](#2-configure-an-api) · [Mode selection](#translation-options-cost-and-quality) · [Floating window](#floating-window-translation) · [Backups](#library-management-export-and-backups) · [Request limits](#ai-request-settings) · [Prompts](#custom-prompts)

For your first chapter, have your provider’s API URL, key and model ID ready. Follow the first four steps to start reading. This guide covers the latest version of the app.

## Basics: Quick Start

### 1. Import a manga

Choose an option in the library. Check that filenames such as `1.jpg` and `2.jpg` follow reading order.

| Source | Action |
| --- | --- |
| Individual images | Tap **+** at the bottom right to create a folder, then add the images. |
| Existing folder | Tap **Import Manga Folder**. A folder of images becomes one book. A folder of chapter folders becomes a collection. |
| Archives or PDFs | Tap **Import archive or PDF**. Select one or more files. The app shows progress and continues to the next file if an import fails. |

### 2. Configure an API

Set **Translation target language** in Settings. You can specify a region, such as Brazilian Portuguese, independently of the interface language. Then open **AI configuration**.

1. **Save a provider.** Tap **Add API provider**. Choose the format and enter the URL and key from the provider’s dashboard. Keep the key private. Start with the default timeout of 300 seconds and up to 3 network attempts, including the first.
2. **Add a model.** Enter the exact ID and tap **Add**, or use **Fetch Model List**. Check the image input, reasoning and context information from Models.dev. A bright icon indicates support, a dim icon means unsupported and a question mark means unknown. Tap the model to edit capabilities, reasoning levels, context limits or parameters.
3. **Assign the main model.** Open **Choose translation models** and select the main model to activate it. Direct VL follows the main model by default. You can assign a separate model with image input. Leave reasoning settings at their defaults to start.
4. **Choose OCR when needed.** For API OCR or AI OCR supplementation, select a saved vision model in **OCR Settings → Choose OCR model**. If the list is empty, check the model’s image input setting. OCR uses its provider’s URL, key, timeout and retries.

| API format | URL |
| --- | --- |
| OpenAI-compatible Chat | Enter the base URL, such as `https://api.deepseek.com/v1`. The app appends `/chat/completions`. |
| OpenAI Responses | Enter the base URL. The app appends `/responses`. |
| Gemini | Use the Gemini URL supplied by the provider. |

Both OpenAI formats accept complete endpoints and use `/models` for the model list. Include `/v1` if your provider requires it. Use **▾** to switch or add providers, including separate entries for different keys. Recheck model capabilities after changing the URL or format.

If the model list fails to load, check the format, URL and key, then check your provider’s balance, verification, region and rate limits. For LAN servers on Android 17 or later, grant local network access in Settings.

### 3. Translate

For your first run, turn off **Full-text fast translation** and **Vision-language full-page translation**, keep local OCR enabled, and translate a few pages to check your API configuration. For Russian, use API OCR or vision-language translation as described in the intermediate section.

1. Set the source language in the folder and tap **Translate**. Japanese, English, Korean, French, Spanish, Portuguese, German, Italian, Russian, and Chinese are supported. You can also translate a whole collection.
2. Wait for the translation to finish, or tap **Start Reading** after preprocessing to read while pages continue translating.
3. A high-priority notification with sound is sent when background translation finishes. Tap it to return to the library.

> The app automatically switches works that resemble webtoons to **Webtoon Scroll**. Change this in the folder's reading settings when necessary.

For Simplified or Traditional Chinese translations, **Reading Settings → Bubble Layout** lets you choose automatic layout or prefer horizontal or vertical text. Other target languages use automatic layout. The choice is saved per folder (and shared by chapters in a collection) and applies to both reading and exported images. Floating-window text direction is selected separately when floating translation starts.

### 4. Read and adjust bubbles

After translating, open the manga or chapter folder in the library and tap **Typeset folder**. For translated text outside bubbles and bubbles with detected outlines, the app matches the original text color and restores the background behind the lettering where needed. The result appears in the reader and in exports. Tap **Turn off typesetting** to return to the usual display.

Normal bubbles contain dialogue. Free-text regions include captions and signs. Use **Normal Bubble Settings** for both.

| Goal | Action |
| --- | --- |
| Adjust type size | Set normal and free-text fill separately from 20% to 100% (default). At 80%, the font is four fifths of its fitted size. The box stays the same. Both text directions and exports use this setting. Manual boxes use normal fill. |
| Keep borders visible | Increase **Bubble inset** gradually. For free text, positive size values expand the covered area and negative values shrink it. |
| Move or zoom | Drag a bubble to move it. Changes save automatically. Double-tap to toggle zoom and use the cancel or plus/minus controls for adjustments. Tap a filename in the library to jump to a page. |
| Add missed text | Tap edit at the top right, tap **+**, position the empty box and confirm with the green checkmark. Webtoon boxes can span pages. |
| Replace saved translations | Long-press an image in the library, choose pages or **Select All**, then tap **Retranslate**. Changing language, model, style or prompts preserves earlier results. |

## Intermediate: Quality and Everyday Use

### Translation Options: Cost and Quality

| Goal | Start with | Trade-off |
| --- | --- | --- |
| Limit costs on clear pages | Standard translation with local OCR and supplementation off | Only text is sent. Recognition mistakes can affect translation. |
| Check difficult lettering | Local OCR with Low supplementation, then Medium if needed | Only flagged regions go to a vision model for review. You can choose a cheaper OCR model suited to the source language. |
| Follow a story and keep names consistent | Full-text fast translation, optionally with API OCR | Glossary extraction delays the first result. API OCR adds image fees. |
| Give the model visual context | Direct VL, optionally with full artwork | Sends images directly and skips OCR. Cost and speed depend on model pricing, image volume and concurrency. |

#### OCR supplementation and billing

The library groups low-confidence, incomplete, empty and failed regions by page. It numbers them on a white background. Multiple regions in one tile share a request. Long images can require several tiles. Compare affected pages, tiles and image prices when estimating cost. Higher levels review more regions and may still miss errors.

### Reading appearance and translation style

- Adjust opacity in **Normal Bubble Settings**. If the reader or exports smudge outlines, screentones or borders, turn off **Automatically match the background**. By default it removes original strokes in free text and manual boxes and adjusts the text color.
- Set a global style or override it per folder. Chapters share their collection’s style. Disable **Follow Global Style** and leave the field blank to omit style instructions. To hide stray characters, ask the model to return empty translations for meaningless fragments.
- Upload a font or enable bold in **Font Settings**. The reader and floating window share the font.

### Folder translation options

- **Full-text fast translation** runs OCR, extracts terms and translates in batches sized to available memory. It saves a rolling synopsis of up to 6,000 characters per target language and updates it when you resume. It cannot run alongside VL. If the model refuses the passage, try turning this mode off.
- **Glossary Processing** is always on in full-text mode. Standard and VL translation can use existing terms with extraction turned off. No new terms are saved in that case.
- **VL full artwork** keeps artwork around numbered regions. With it off, only bubbles and text appear against white. Long images are sent in tiles. Floating VL and library API OCR use white backgrounds.
- **Translate bubbles only** limits local OCR and may skip signs or narration. Pages without detected bubbles still use page text. VL and API OCR disable the control and keep the saved value.

In Webtoon Scroll, when both adjacent pages have detected regions near their shared edge, the app detects the seam area again to repair bubbles cut by the page boundary before merging across pages. Ordinary horizontal reading does not use this cross-page repair or merging.

### OCR settings

- **Use local OCR** recognizes text offline. Translation still requires access to an AI service. For Russian, turn local OCR off and choose an OCR model, or use VL.
- **AI OCR supplementation** can be Off, Low, Medium or High. With local OCR off, the selected OCR model handles all regions. Set its provider timeout between 30 and 1,200 seconds.
- **Use API OCR for manually selected bubbles** applies to the reader and floating window. Manual selections still send image requests when this is on, even with supplementation off.

### Floating-Window Translation

Tap **Floating Translation** in the library. Grant overlay and screen-capture permissions and select the session language. Reassign single, double and triple taps or long presses in **Floating Translation Settings**.

| Action | Result |
| --- | --- |
| Tap the floating button | Recognize and translate text currently on screen |
| Double-tap the floating button | Clear all bubbles |
| Long-press the floating button | Open the menu |

Long-press to open the menu.

- **Edit mode** captures touch input. Drag bubbles, long-press to delete one or tap **Add Bubble** and draw a box. Confirm to translate additions.
- **Swipe translation** opens manual selection directly.
- **Translation detection region** lets you draw and confirm the area for the next translation or restore full screen.
- **Exit** closes the overlay.

Edits reset at the next recognition pass or when the window closes. Blank screens and apps that restrict capture stop recognition. Otherwise, check screen-capture permission and API settings.

#### Floating translation settings

Configure a separate API URL, key, and model for floating translation. Leave these blank to use the main API settings.

- **Vision-language full-page translation** sends numbered regions against white and skips OCR. Long images use tiles. Set concurrency separately.
- Floating translation uses its own requests without page merging or glossary processing. With VL off, it shares OCR settings and supplementation with the reader.
- **Proofreading mode** enters edit mode after every recognition pass.
- **Auto-clear bubbles** clears bubbles automatically when the page changes.

On Android 12 and later, **Translucent** lets taps through and caps opacity at 80%. **Opaque** blocks touches while bubbles are visible. Assign at least one gesture to **Clear Screen** before saving. Perform it on the screen to regain control. The overlay only handles the clear action outside edit mode.

Adjust **Floating Bubble Settings → Floating bubble text fill** separately from the reader and exports (20%–100%, default 100%).

### Library management, export, and backups

- Long-press folders or chapters, then tap **Translate** on the bottom toolbar. Long-press an icon for a hint. The toolbar also lets you select all, clear your selection or delete items.
- Use the three-dot menu to rename chapters. **Import Chapters** accepts multiple folders and skips duplicates and empty folders.
- After Android stops the app, restart translation manually. Saved translations and valid OCR results let the app skip completed work.
- Export CBZ, PDF or image files to `Documents/manga-translate` by default. Clearing app cache removes floating translations and preserves saved library translations.

V4 installs alongside the old app with separate data. Export a backup in the old app’s settings and import it in V4. To transfer API keys, include settings and select the plain-text API key option.

**Before uninstalling or switching devices**, use **Export Manga and Settings** in Settings. Restore with **Import Manga and Settings**. You can include the library with translations and reading progress, settings with providers and fonts, or both. **Copying the manga folder alone leaves out new translations and edits.**

- Version 4.0 exports v4 ZIP backups and still imports v2 and v3 backups. Older app versions cannot import v4 backups.
- Settings backups omit API keys by default. On restore, a local key is reused only if the provider, protocol and full endpoint match. Reenter your keys on a new device.
- If you include API keys, anyone with the ZIP can read them in plain text. Import only backups you trust. Older backups and backups containing keys can replace local credentials.

The images live in `Android/data/com.manga.translate.v4/files/manga_library/`. The `.ocr/<full image name>.ocr.json` files hold reusable OCR results. The glossary lives in `glossary.json` and the synopsis in `synopsis.json` or `synopsis_<target language>.json`.

## Advanced: Requests and Prompts

### AI request settings

| Symptom | Action |
| --- | --- |
| Rate limits or HTTP 429 | Lower the concurrent call limit (1–100) and check your quota. |
| Timeouts, skipped text or truncated output | Reduce **Pages per request** (1–500, 1 disables merging). Try 5–15 for text and smaller groups for VL, long images or dense pages. |
| A single page exceeds the limit | Shorten the prompt or choose a larger context window. The app splits batches at page boundaries. |

Page merging gives standard, full-text and VL translation more context and reduces repeated prompts. VL accepts up to 50 pages. Text batches also depend on model limits. Results are saved per page and OCR is billed separately. The app adjusts batches to available memory and retains adjacent page context for webtoons. Chapters can exceed the batch size.

### Model context and text request budgets

In **AI configuration**, tap a model and open **Model context settings**. Enter maximum input, maximum output and total context in tokens for that deployment. Leave unknown limits blank. Providers have separate settings even for identically named models. The server enforces actual limits.

Text requests allow room for prompts, terms, source text, output and a safety margin. The per-request output cap in **AI Parameters** is independent. Leave it blank for the server default.

### Custom request parameters

Parameters apply to their provider. Keys must be unique within that provider.

### Custom prompts

Open **Custom prompts** in Settings. If you only want to change tone or wording, use the global or folder translation style first. Edit prompts when you need to change the model’s instructions.

1. Select a mode: ordinary translation, full-text fast translation, glossary extraction, floating translation, VL full artwork, VL bubble mask, or OCR recognition. Changes apply only to the **current interface language and selected mode**. Configure each interface language separately.
2. Use **Export JSON** to keep a template, then edit directly or load a file with **Import JSON**. Importing only previews a draft. Switching modes retains drafts.
3. Tap **Save current mode** to apply changes. Save each mode separately. To remove a saved customization, tap **Restore built-in prompt for this mode** and confirm; the current mode immediately returns to its built-in prompt.

To back up or transfer all modes, tap **Export prompt pack** and choose where to save the ZIP in the system file picker. It contains all 7 modes for the current interface language, using editor drafts where available and saved or built-in prompts for other modes. **Import prompt pack** validates every file, then immediately replaces and saves all modes for the current language; you do not need to save them individually. Other languages remain unchanged, and validation failure leaves all modes untouched. Keep all 7 exported JSON filenames at the ZIP root, with no missing, duplicate, or extra files. Each JSON file is still limited to 256 KiB.

Files must be standard UTF-8 JSON, no larger than **256 KiB**. Fields and types must match the selected mode’s built-in template. Duplicate keys, extra fields, and `//` or `/* */` comments are not allowed. The `_说明` field in exported files provides format instructions; you may keep it, and it is never sent to the model.

- Keep template fields such as `system_prompt`, `user_prompt_prefix`, and `example_messages`. OCR also requires `batch_prompt`. Text fields must be nonempty. Example messages use `role` and `content`; allowed roles are `system`, `user`, and `assistant`.
- Keep the template’s required `{{STYLE_HINT}}` placeholder, `{{TARGET_LANGUAGE}}` variable in translation prompts, and `<image>` markers. Removing or changing the target-language variable makes validation fail. OCR prompts only recognize source text and do not require a target-language variable.
- Structured translation returns `items[{id,translation}]`. Each requested ID must appear exactly once. The input field is `text`. An empty translation filters out that region. Preserve `glossary_used` for terms and a string `synopsis` in full-text analysis. Single-region OCR returns source text or `None`. Batch OCR returns `items` by ID.

Try changes on a few pages. Prompt edits affect future requests and preserve saved translations.

## Support development

Join the [Discord server](https://discord.gg/qxfC2kqfr) to share feedback. Voluntary donations help fund development and maintenance.

USDC (Base network)

![USDC donation QR code (Base network)](./reward_USDC.jpg)
