package org.fossify.gallery.activities

import android.os.Bundle
import org.fossify.commons.dialogs.ConfirmationDialog
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.NavigationIcon
import org.fossify.gallery.BuildConfig
import org.fossify.gallery.R
import org.fossify.gallery.databinding.ActivitySpeedpicAboutBinding

class SpeedPicAboutActivity : SimpleActivity() {

    private val binding by viewBinding(ActivitySpeedpicAboutBinding::inflate)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)

        setupEdgeToEdge(
            padTopSystem = listOf(binding.aboutAppbar),
            padBottomSystem = listOf(binding.aboutScrollview)
        )
        setupMaterialScrollListener(binding.aboutScrollview, binding.aboutAppbar)

        binding.aboutToolbar.title = getString(org.fossify.commons.R.string.about)
        binding.aboutAppVersion.text = getString(
            R.string.speedpic_about_version,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE
        )

        binding.aboutThirdPartyBtn.setOnClickListener {
            ConfirmationDialog(
                activity = this,
                message = getString(R.string.speedpic_third_party_licenses_detail),
                positive = org.fossify.commons.R.string.ok,
                negative = 0
            ) {}
        }

        applyColors()
    }

    override fun onResume() {
        super.onResume()
        setupTopAppBar(binding.aboutAppbar, NavigationIcon.Arrow)
        applyColors()
    }

    private fun applyColors() {
        val textColor = getProperTextColor()
        val bgColor = getProperBackgroundColor()
        val primaryColor = getProperPrimaryColor()

        binding.aboutScrollview.setBackgroundColor(bgColor)
        binding.aboutAppTitle.setTextColor(textColor)
        binding.aboutAppVersion.setTextColor(textColor)
        binding.aboutPrivacyTitle.setTextColor(textColor)
        binding.aboutPrivacyDesc.setTextColor(textColor)
        binding.aboutLicenseTitle.setTextColor(textColor)
        binding.aboutLicenseDesc.setTextColor(textColor)
        binding.aboutThirdPartyBtn.setTextColor(primaryColor)
    }
}
