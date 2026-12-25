package inc.`fun`.joyride

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import java.util.concurrent.Executors

/** Standalone settings for swappable AI providers. Existing Skydive sign-in remains separate. */
class ProviderSettingsActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var provider: Spinner
    private lateinit var baseUrl: EditText
    private lateinit var model: EditText
    private lateinit var apiKey: EditText
    private lateinit var status: TextView

    private val providers = listOf("OpenAI", "Gemini", "Anthropic", "OpenAI-compatible")
    private val defaults = mapOf(
        "OpenAI" to "https://api.openai.com/v1",
        "Gemini" to "https://generativelanguage.googleapis.com/v1beta",
        "Anthropic" to "https://api.anthropic.com/v1",
        "OpenAI-compatible" to "https://api.openai.com/v1"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val (saved, loadError) = ProviderConfigStore.loadWithStatus(this)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(28))
            setBackgroundColor(0xff101010.toInt())
        }
        fun label(value: String) {
            page.addView(TextView(this).apply {
                text = value
                textSize = 14f
                setTextColor(0xffb7b7bd.toInt())
                setPadding(0, dp(16), 0, dp(6))
            })
        }
        fun field(hint: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT) =
            EditText(this).apply {
                this.hint = hint
                setText(value)
                inputType = type
                isSingleLine = true
                setTextColor(-1)
                setHintTextColor(0xff888888.toInt())
                setPadding(dp(14), dp(12), dp(14), dp(12))
                backgroundTintList = android.content.res.ColorStateList.valueOf(0xff777777.toInt())
            }

        page.addView(TextView(this).apply {
            text = "AI provider"
            textSize = 25f
            setTextColor(-1)
            gravity = Gravity.CENTER_VERTICAL
        })
        page.addView(TextView(this).apply {
            text = "Choose a provider independently from Joyride's Android-control session."
            textSize = 14f
            setTextColor(0xffaaaaaa.toInt())
            setPadding(0, dp(8), 0, dp(8))
        })
        label("Provider")
        provider = Spinner(this).apply {
            adapter = ArrayAdapter(this@ProviderSettingsActivity,
                android.R.layout.simple_spinner_dropdown_item, providers)
            setSelection(providers.indexOf(saved.provider).coerceAtLeast(0))
        }
        page.addView(provider, ViewGroup.LayoutParams(-1, dp(48)))
        label("API base URL")
        baseUrl = field("https://…", saved.baseUrl)
        page.addView(baseUrl, ViewGroup.LayoutParams(-1, dp(54)))
        label("Model")
        model = field("e.g. gpt-4.1-mini", saved.model)
        page.addView(model, ViewGroup.LayoutParams(-1, dp(54)))
        label("API key")
        apiKey = field("Stored encrypted on this device", saved.apiKey,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        page.addView(apiKey, ViewGroup.LayoutParams(-1, dp(54)))
        status = TextView(this).apply {
            textSize = 13f
            setTextColor(0xffaaaaaa.toInt())
            setPadding(0, dp(12), 0, dp(8))
        }
        if (loadError != null) status.text = "Warning: $loadError"
        page.addView(status)
        val capView = TextView(this).apply {
            textSize = 12f
            setTextColor(0xff8ecae6.toInt())
            setPadding(0, dp(4), 0, dp(10))
        }
        fun updateCapabilities() {
            val preview = ProviderConfig(
                provider.selectedItem.toString(),
                baseUrl.text.toString().trim().trimEnd('/'),
                model.text.toString().trim(),
                apiKey.text.toString()
            )
            capView.text = "Capabilities: " + ModelCapabilityDetector.detect(preview).summary()
        }
        page.addView(capView)
        updateCapabilities()
        val discover = Button(this).apply {
            text = "Discover available models"
            setOnClickListener { discoverModels() }
        }
        page.addView(discover, ViewGroup.LayoutParams(-1, dp(52)))
        page.addView(Button(this).apply {
            text = "Save provider settings"
            setOnClickListener {
                runCatching { saveConfig() }.onSuccess {
                    Toast.makeText(this@ProviderSettingsActivity, "Provider settings saved.", Toast.LENGTH_SHORT).show()
                    finish()
                }.onFailure { status.text = it.message ?: "Could not save settings." }
            }
        }, ViewGroup.LayoutParams(-1, dp(56)))
        page.addView(Button(this).apply {
            text = "Clear saved key & settings"
            setOnClickListener {
                AlertDialog.Builder(this@ProviderSettingsActivity)
                    .setTitle("Clear provider settings?")
                    .setMessage("This removes the encrypted API key and resets provider settings.")
                    .setPositiveButton("Clear") { _, _ ->
                        ProviderConfigStore.clear(this@ProviderSettingsActivity)
                        apiKey.setText("")
                        status.text = "Saved provider settings cleared."
                        updateCapabilities()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }, ViewGroup.LayoutParams(-1, dp(48)))
        page.addView(Button(this).apply {
            text = "Back"
            setOnClickListener { finish() }
        }, ViewGroup.LayoutParams(-1, dp(48)))
        val scroll = ScrollView(this).apply {
            addView(page)
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        setContentView(scroll)

        val watcher = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) = updateCapabilities()
        }
        baseUrl.addTextChangedListener(watcher)
        model.addTextChangedListener(watcher)

        provider.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                val current = baseUrl.text.toString()
                if (current.isBlank() || defaults.values.contains(current))
                    baseUrl.setText(defaults.getValue(providers[position]))
                updateCapabilities()
            }
        }
    }

    private fun saveConfig() {
        val name = provider.selectedItem.toString()
        val url = baseUrl.text.toString().trim().trimEnd('/')
        require(ProviderModels.isAllowedBaseUrl(url)) { "API base URL must use HTTPS (or HTTP only for localhost/LAN)." }
        require(model.text.toString().isNotBlank()) { "Enter a model name." }
        if (!url.startsWith("http://")) {
            require(apiKey.text.toString().isNotBlank()) { "Enter an API key." }
        }
        ProviderConfigStore.save(this, ProviderConfig(name, url,
            model.text.toString().trim(), apiKey.text.toString()))
    }

    private fun discoverModels() {
        val config = ProviderConfig(provider.selectedItem.toString(),
            baseUrl.text.toString().trim().trimEnd('/'), model.text.toString().trim(), apiKey.text.toString())
        status.text = "Contacting provider…"
        worker.execute {
            val result = runCatching { ProviderModels.discover(config) }
            runOnUiThread {
                val models = result.getOrElse {
                    status.text = it.message ?: "Model discovery failed."
                    return@runOnUiThread
                }
                if (models.isEmpty()) {
                    status.text = "No models were returned. Enter a model name manually."
                } else {
                    status.text = "${models.size} models found."
                    AlertDialog.Builder(this)
                        .setTitle("Choose a model")
                        .setItems(models.toTypedArray()) { _, which -> model.setText(models[which]) }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
        }
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }
}
