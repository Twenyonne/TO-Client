package com.toclient.android

/**
 * Runtime distribution metadata injected from [BuildConfig] on app startup so the `:ui` module
 * adapts update-check and external link behavior cleanly between GitHub and Google Play builds.
 */
object AppDistributionConfig {
    @Volatile
    var isPlayBuild: Boolean = false
        private set

    @Volatile
    var isTestBuild: Boolean = false
        private set

    @Volatile
    var updateRepo: String = DEFAULT_REPO
        private set

    fun install(isPlayBuild: Boolean, updateRepo: String, isTestBuild: Boolean) {
        this.isPlayBuild = isPlayBuild
        this.isTestBuild = isTestBuild
        val cleaned = updateRepo.trim().trim('/')
        if (cleaned.isNotEmpty()) {
            this.updateRepo = cleaned
        }
    }

    fun githubRepoUrl(): String = "https://github.com/$updateRepo"

    fun githubReleasesUrl(): String = "https://github.com/$updateRepo/releases"

    fun githubLatestReleaseApiUrl(): String = "https://api.github.com/repos/$updateRepo/releases/latest"

    fun githubPrivacyUrl(): String = "https://github.com/$updateRepo/blob/main/PRIVACY.md"

    private const val DEFAULT_REPO = "Twenyonne/TO-Client"
}
