package com.freefall.android

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.freefall.android.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refreshStatus() }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val intent = Intent(this, ScreenCaptureService::class.java).apply {
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, intent)
            Toast.makeText(this, "Screen capture enabled", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Screen capture cancelled", Toast.LENGTH_SHORT).show()
        }
        refreshStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        loadSettingsIntoUi()
        wireButtons()
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun loadSettingsIntoUi() {
        val s = AppConfig.load(this)
        if (s.provider == "openrouter") {
            binding.rbOpenRouter.isChecked = true
        } else {
            binding.rbGemini.isChecked = true
        }
        binding.etGeminiKey.setText(s.geminiApiKey)
        binding.etOpenRouterKey.setText(s.openRouterApiKey)
        binding.etSmartModel.setText(s.smartModel)
        binding.etFastModel.setText(s.fastModel)
        binding.etVoiceLang.setText(s.voiceLanguage)
        binding.cbUseFastDecider.isChecked = s.useFastDecider
        binding.cbDryRun.isChecked = s.dryRun
    }

    private fun saveSettingsFromUi() {
        val provider = if (binding.rbOpenRouter.isChecked) "openrouter" else "gemini"
        val defaultSmart = if (provider == "openrouter") AppConfig.DEFAULT_OR_SMART else AppConfig.DEFAULT_GEMINI_SMART
        val defaultFast = if (provider == "openrouter") AppConfig.DEFAULT_OR_FAST else AppConfig.DEFAULT_GEMINI_FAST

        val settings = AgentSettings(
            provider = provider,
            geminiApiKey = binding.etGeminiKey.text.toString(),
            openRouterApiKey = binding.etOpenRouterKey.text.toString(),
            smartModel = binding.etSmartModel.text.toString().ifBlank { defaultSmart },
            fastModel = binding.etFastModel.text.toString().ifBlank { defaultFast },
            voiceLanguage = binding.etVoiceLang.text.toString().ifBlank { AppConfig.DEFAULT_VOICE_LANG },
            useFastDecider = binding.cbUseFastDecider.isChecked,
            dryRun = binding.cbDryRun.isChecked
        )
        AppConfig.save(this, settings)
        Toast.makeText(this, "Settings saved", Toast.LENGTH_SHORT).show()
    }

    private fun wireButtons() {
        binding.rgProvider.setOnCheckedChangeListener { _, checkedId ->
            if (checkedId == R.id.rbOpenRouter) {
                if (binding.etSmartModel.text.toString() == AppConfig.DEFAULT_GEMINI_SMART) {
                    binding.etSmartModel.setText(AppConfig.DEFAULT_OR_SMART)
                }
                if (binding.etFastModel.text.toString() == AppConfig.DEFAULT_GEMINI_FAST) {
                    binding.etFastModel.setText(AppConfig.DEFAULT_OR_FAST)
                }
            } else {
                if (binding.etSmartModel.text.toString() == AppConfig.DEFAULT_OR_SMART) {
                    binding.etSmartModel.setText(AppConfig.DEFAULT_GEMINI_SMART)
                }
                if (binding.etFastModel.text.toString() == AppConfig.DEFAULT_OR_FAST) {
                    binding.etFastModel.setText(AppConfig.DEFAULT_GEMINI_FAST)
                }
            }
        }

        binding.btnOverlay.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        binding.btnAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.btnMic.setOnClickListener {
            val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            micPermissionLauncher.launch(perms.toTypedArray())
        }

        binding.btnScreenCapture.setOnClickListener {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            screenCaptureLauncher.launch(mgr.createScreenCaptureIntent())
        }

        binding.btnSaveSettings.setOnClickListener {
            saveSettingsFromUi()
        }

        binding.btnStartOverlay.setOnClickListener {
            saveSettingsFromUi()
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Enable Floating Overlay permission first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Grant Microphone permission first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            ContextCompat.startForegroundService(this, Intent(this, FloatingService::class.java))
            Toast.makeText(this, "Floating bubble started", Toast.LENGTH_SHORT).show()
        }

        binding.btnStopOverlay.setOnClickListener {
            stopService(Intent(this, FloatingService::class.java))
            stopService(Intent(this, ScreenCaptureService::class.java))
            Toast.makeText(this, "Stopped", Toast.LENGTH_SHORT).show()
            refreshStatus()
        }
    }

    private fun refreshStatus() {
        val overlayOk = Settings.canDrawOverlays(this)
        val accOk = FreefallAccessibilityService.isEnabled()
        val micOk = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val captureOk = ScreenCaptureService.isReady()

        fun mark(ok: Boolean) = if (ok) "ON" else "OFF"

        binding.tvPermStatus.text = buildString {
            appendLine("Overlay Bubble: ${mark(overlayOk)}")
            appendLine("Accessibility Control: ${mark(accOk)}")
            appendLine("Microphone: ${mark(micOk)}")
            append("Screen Capture: ${mark(captureOk)}")
        }
    }
}
