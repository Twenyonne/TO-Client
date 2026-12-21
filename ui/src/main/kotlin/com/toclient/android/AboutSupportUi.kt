package com.toclient.android

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.toclient.android.ui.ToIcon
import com.toclient.android.ui.ToIconView
import com.toclient.android.ui.ToSurfaceLevel
import com.toclient.android.ui.add
import com.toclient.android.ui.dp
import com.toclient.android.ui.installPressFeedback
import com.toclient.android.ui.label
import com.toclient.android.ui.margin
import com.toclient.android.ui.roundedBackground
import com.toclient.android.ui.scaleAlpha
import com.toclient.android.ui.showToClientMessage
import com.toclient.android.ui.surfaceBackground
import com.toclient.android.ui.useTabularFigures
import com.toclient.android.ui.vertical
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private const val KEY_AUTO_CHECK_UPDATES = "auto_check_github_updates"

internal data class GitHubReleaseInfo(
    val tagName: String,
    val title: String,
    val notes: String,
    val htmlUrl: String,
)

internal sealed interface UpdateCheckOutcome {
    data class UpToDate(val currentVersion: String) : UpdateCheckOutcome
    data class UpdateAvailable(val currentVersion: String, val release: GitHubReleaseInfo) : UpdateCheckOutcome
    data object NoPublishedRelease : UpdateCheckOutcome
    data class Error(val detail: String?) : UpdateCheckOutcome
}

internal fun MainActivity.buildDeveloperSupportCard(parent: LinearLayout) {
    val p = uiPalette
    val playOnly = AppDistributionConfig.isPlayBuild

    uiSectionTitle(
        parent,
        if (playOnly) uiTr("Developer", "توسعه‌دهنده")
        else uiTr("Developer & Support", "توسعه‌دهنده و حمایت"),
    )

    val card = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = roundedBackground(
            p.selected,
            dp(18).toFloat(),
            p.primary.scaleAlpha(if (p.isLight) 0.50f else 0.58f),
            dp(1),
        )
        setPadding(dp(13), dp(13), dp(13), dp(13))
        minimumHeight = dp(68)
        isClickable = true
        isFocusable = true
        installPressFeedback()
        contentDescription = if (playOnly) {
            uiTr("Developer @errf, open repository", "توسعه‌دهنده @errf، باز کردن مخزن")
        } else {
            uiTr("Developer @errf, open support page", "توسعه‌دهنده @errf، باز کردن صفحه حمایت")
        }

        add(uiIconTile(ToIcon.STAR, compact = true))

        add(vertical().apply {
            setPaddingRelative(dp(11), 0, dp(8), 0)
            add(label("@errf", p.text, 15.5f, Typeface.BOLD).apply {
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                paint.isFakeBoldText = true
                maxLines = 1
            })
            add(label(
                if (playOnly) {
                    uiTr("Developer · Project repository", "توسعه‌دهنده · مخزن رسمی پروژه")
                } else {
                    uiTr("Developer · Tap to support development", "توسعه‌دهنده · برای حمایت از توسعه لمس کنید")
                },
                p.textSecondary,
                11.5f,
            ).apply {
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(3), 0, 0)
            })
        }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

        add(label(
            if (playOnly) uiTr("GitHub ↗", "گیتهاب ↗") else uiTr("Support ↗", "حمایت ↗"),
            p.primary,
            11.5f,
            Typeface.BOLD,
            Gravity.CENTER,
        ).apply {
            background = roundedBackground(
                p.primary.scaleAlpha(if (p.isLight) 0.14f else 0.18f),
                dp(12).toFloat(),
                p.primary.scaleAlpha(0.55f),
                dp(1),
            )
            setPadding(dp(11), dp(6), dp(11), dp(6))
            maxLines = 1
        })

        setOnClickListener {
            uiMicroHaptic(this)
            uiOpenDeveloperSupport()
        }
    }
    parent.add(card)
}

internal fun MainActivity.buildUpdatesAndRepoSection(parent: LinearLayout) {
    if (AppDistributionConfig.isPlayBuild) return
    val p = uiPalette
    val currentVersion = AppVersion.name(this)

    uiSectionTitle(parent, uiTr("Updates & Repository", "به‌روزرسانی و مخزن"))
    val group = vertical().apply {
        background = surfaceBackground(p, ToSurfaceLevel.BASE, dp(18).toFloat(), dp(1))
    }

    var checkStatusValue: TextView? = null
    val checkRow = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(13), dp(12), dp(13), dp(12))
        minimumHeight = dp(62)
        isClickable = true
        isFocusable = true
        installPressFeedback()
        add(uiIconTile(ToIcon.BOLT, compact = true))
        add(vertical().apply {
            setPaddingRelative(dp(11), 0, dp(8), 0)
            add(label(uiTr("Check for updates", "بررسی نسخه جدید"), p.text, 14f, Typeface.BOLD).apply {
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            })
            add(label(
                uiTr("Check GitHub Releases for a newer version", "بررسی انتشارهای گیتهاب برای نسخه جدیدتر"),
                p.textSecondary,
                11f,
            ).apply {
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, dp(2), 0, 0)
            })
        }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        val statusView = label("v$currentVersion", p.primary, 11.5f, Typeface.BOLD, Gravity.END).apply {
            textAlignment = View.TEXT_ALIGNMENT_VIEW_END
            maxLines = 1
            useTabularFigures()
            setPaddingRelative(dp(6), 0, dp(6), 0)
        }
        checkStatusValue = statusView
        add(statusView)
        add(ToIconView(this@buildUpdatesAndRepoSection, ToIcon.BACK, p.muted).apply {
            rotation = if (uiPersian) 0f else 180f
        }, dp(18), dp(18))
        setOnClickListener {
            uiMicroHaptic(this)
            checkForGitHubUpdates(interactive = true, statusView = checkStatusValue)
        }
    }
    group.add(checkRow)
    group.add(uiDivider())

    group.add(uiSettingToggleRowBridge(
        icon = ToIcon.SUBSCRIPTION,
        title = uiTr("Auto-check updates", "بررسی خودکار آپدیت"),
        summary = uiTr("Notify on startup when a newer GitHub release exists", "اطلاع‌رسانی هنگام شروع اگر نسخه جدیدتری منتشر شده باشد"),
        checked = isAutoUpdateCheckEnabled(),
    ) { enabled ->
        getSharedPreferences(MainActivity.PREFS_NAME, android.content.Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_CHECK_UPDATES, enabled)
            .apply()
    })
    group.add(uiDivider())

    val repoRow = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(13), dp(12), dp(13), dp(12))
        minimumHeight = dp(62)
        isClickable = true
        isFocusable = true
        installPressFeedback()
        add(uiIconTile(ToIcon.CODE, compact = true))
        add(label(uiTr("Source code on GitHub", "کد منبع در گیتهاب"), p.text, 14f, Typeface.BOLD).apply {
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPaddingRelative(dp(11), 0, dp(8), 0)
        }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        add(uiTechnicalLabel(AppDistributionConfig.updateRepo).apply {
            textAlignment = View.TEXT_ALIGNMENT_VIEW_END
            maxWidth = dp(148)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPaddingRelative(dp(6), 0, dp(6), 0)
        })
        add(ToIconView(this@buildUpdatesAndRepoSection, ToIcon.BACK, p.muted).apply {
            rotation = if (uiPersian) 0f else 180f
        }, dp(18), dp(18))
        setOnClickListener {
            uiMicroHaptic(this)
            openExternalUrl(AppDistributionConfig.githubRepoUrl())
        }
    }
    group.add(repoRow)

    parent.add(group)
}

internal fun MainActivity.buildLicenseAndPrivacyCard(parent: LinearLayout) {
    val p = uiPalette
    val card = vertical().apply {
        background = surfaceBackground(p, ToSurfaceLevel.BASE, dp(18).toFloat(), dp(1))
        setPadding(dp(16), dp(15), dp(16), dp(15))
        isClickable = true
        isFocusable = true
        installPressFeedback()
        contentDescription = uiTr(
            "Open-source license, legal notices and privacy policy",
            "مجوز آزاد، اعلان‌های قانونی و حریم خصوصی",
        )

        val head = LinearLayout(this@buildLicenseAndPrivacyCard).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        head.add(ToIconView(this@buildLicenseAndPrivacyCard, ToIcon.SHIELD, p.primary), dp(18), dp(18))
        head.add(label(
            uiTr("License, Legal Notices & Privacy", "مجوز آزاد، اعلان قانونی و حریم خصوصی"),
            p.primary,
            15f,
            Typeface.BOLD,
        ).apply {
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPaddingRelative(dp(8), 0, dp(8), 0)
        }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        head.add(ToIconView(this@buildLicenseAndPrivacyCard, ToIcon.BACK, p.muted).apply {
            rotation = if (uiPersian) 0f else 180f
        }, dp(16), dp(16))
        add(head)

        add(label(
            uiTr(
                "Upstream core based on ZedSecure (Copyright © 2026 CluvexStudio), licensed under GNU AGPL-3.0 / GPL-3.0. " +
                    "Provided without any warranty; licensees may copy, modify, and share it under the same license.\n\n" +
                    "Your profiles, traffic and keys stay strictly local on device with no analytics or tracking. " +
                    "Tap to view full license terms, privacy policy, and third-party notices.",
                "هسته و بخش‌های پایه برگرفته از پروژه ZedSecure (کپی‌رایت © ۲۰۲۶ CluvexStudio) و منتشرشده تحت مجوز آزاد GNU AGPL-3.0 / GPL-3.0 است. " +
                    "این نرم‌افزار بدون هیچ‌گونه ضمانتی ارائه می‌شود و کاربران اجازه کپی، تغییر و بازنشر آن را تحت همین مجوز دارند.\n\n" +
                    "پروفایل‌ها، کلیدها و ترافیک شما کاملاً محلی روی دستگاه باقی می‌مانند و هیچ ردیابی یا تحلیل رفتاری انجام نمی‌شود. " +
                    "برای مشاهده متن کامل مجوز، حریم خصوصی و فهرست کتابخانه‌ها لمس کنید.",
            ),
            p.textSecondary,
            12f,
        ).apply {
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, dp(9), 0, 0)
        })

        setOnClickListener {
            uiMicroHaptic(this)
            showLegalAndPrivacyDialog()
        }
    }
    parent.add(card).margin(top = 10)
}

internal fun MainActivity.showLegalAndPrivacyDialog() {
    val p = uiPalette
    val bodyText = uiTr(
        """
        OPEN-SOURCE LICENSE (GNU AGPL-3.0 / GPL-3.0)
        • Based on ZedSecure — Copyright © 2026 CluvexStudio.
        • Licensed under GNU Affero General Public License v3.0 (combined with GPL-3.0 core components).
        • NO WARRANTY: This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
        • FREEDOM TO SHARE: Anyone may view, copy, modify, and redistribute this work and its complete corresponding source code under the same license.

        PRIVACY POLICY SUMMARY
        • No accounts, no telemetry, no analytics, and no ads.
        • Server configs, subscriptions, and encrypted backups remain stored locally on your device.
        • Network connections are initiated only by your actions: to your chosen VPN servers, optional public IP/exit checks, optional Geo rule updates, or manual/enabled GitHub release checks.

        UPSTREAM & THIRD-PARTY COMPONENTS
        • Xray-core (MPL-2.0) & AndroidLibXrayLite (LGPL-3.0)
        • sing-box & sing-openvpn (GPL-3.0-or-later)
        • AmneziaWG (MIT) · MasterDNS (MIT) · VayDNS / dnstt (CC0-1.0)
        • zeptun & hev-socks5-tunnel (MIT)
        • flag-icons (MIT) · Inter & Estedad fonts (OFL-1.1)
        • See LICENSE, COPYRIGHT, NOTICE, and PRIVACY.md in the repository for full details.
        """.trimIndent(),
        """
        مجوز متن‌باز (GNU AGPL-3.0 / GPL-3.0)
        • بر پایه پروژه ZedSecure — حق‌تکثیر © ۲۰۲۶ CluvexStudio.
        • منتشرشده تحت مجوز GNU AGPL-3.0 همراه با اجزای هسته با مجوز GPL-3.0.
        • نبود ضمانت: این برنامه به امید مفید بودن ولی بدون هیچ‌گونه ضمانت صریح یا ضمنی ارائه می‌شود.
        • آزادی استفاده و بازنشر: هر کاربر می‌تواند کد کامل، نسخه تغییریافته و فایل‌های این برنامه را تحت همین مجوز کپی، ویرایش و منتشر کند.

        خلاصه حریم خصوصی
        • بدون حساب کاربری، بدون تبلیغات و بدون جمع‌آوری آمار یا ردیابی.
        • سرورها، اشتراک‌ها و فایل‌های پشتیبان رمزگذاری‌شده فقط روی گوشی شما ذخیره می‌شوند.
        • ارتباط شبکه فقط به درخواست شما با سرورهای انتخابی، بررسی IP خروجی، به‌روزرسانی فایل‌های جغرافیایی یا بررسی نسخه جدید گیتهاب انجام می‌شود.

        پروژه‌ها و کتابخانه‌های استفاده‌شده
        • Xray-core (MPL-2.0) و AndroidLibXrayLite (LGPL-3.0)
        • sing-box و sing-openvpn (GPL-3.0-or-later)
        • AmneziaWG (MIT) · MasterDNS (MIT) · VayDNS / dnstt (CC0-1.0)
        • zeptun و hev-socks5-tunnel (MIT)
        • flag-icons (MIT) و فونت‌های Inter و Estedad (OFL-1.1)
        • متن کامل در فایل‌های LICENSE، NOTICE و PRIVACY.md در مخزن گیتهاب موجود است.
        """.trimIndent(),
    )

    val scroll = ScrollView(this).apply {
        addView(
            label(bodyText, p.textSecondary, 12.5f).apply {
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(dp(22), dp(14), dp(22), dp(10))
                setLineSpacing(dp(2).toFloat(), 1.15f)
            },
        )
    }

    uiDialogBuilder(uiTr("License & Privacy", "مجوز و حریم خصوصی"))
        .setView(scroll)
        .setPositiveButton(uiTr("Close", "بستن"), null)
        .setNeutralButton(uiTr("Source & License", "کد منبع و مجوز")) { _, _ ->
            openExternalUrl(AppDistributionConfig.githubRepoUrl())
        }
        .setNegativeButton(uiTr("Privacy Policy", "حریم خصوصی")) { _, _ ->
            openExternalUrl(AppDistributionConfig.githubPrivacyUrl())
        }
        .show()
}

internal fun MainActivity.isAutoUpdateCheckEnabled(): Boolean =
    getSharedPreferences(MainActivity.PREFS_NAME, android.content.Context.MODE_PRIVATE)
        .getBoolean(KEY_AUTO_CHECK_UPDATES, false)

internal fun MainActivity.maybeCheckUpdatesOnStartup() {
    if (isFinishing || isDestroyed) return
    if (AppDistributionConfig.isPlayBuild) return
    if (!uiHasCoreBridge || !isAutoUpdateCheckEnabled()) return
    checkForGitHubUpdates(interactive = false, statusView = null)
}

internal fun MainActivity.checkForGitHubUpdates(
    interactive: Boolean,
    statusView: TextView? = null,
) {
    if (AppDistributionConfig.isPlayBuild) return
    if (interactive) {
        statusView?.text = uiTr("Checking…", "در حال بررسی…")
    }
    val currentVersion = AppVersion.name(this)
    val apiUrl = AppDistributionConfig.githubLatestReleaseApiUrl()

    uiScope.launch {
        val outcome = withContext(Dispatchers.IO) {
            fetchLatestGitHubRelease(apiUrl, currentVersion)
        }
        if (isFinishing || isDestroyed) return@launch
        when (outcome) {
            is UpdateCheckOutcome.UpdateAvailable -> {
                statusView?.text = outcome.release.tagName
                showUpdateAvailableDialog(outcome.currentVersion, outcome.release)
            }
            is UpdateCheckOutcome.UpToDate -> {
                statusView?.text = uiTr("Up to date", "به‌روز است")
                if (interactive) {
                    showToClientMessage(
                        uiTr(
                            "You're on the latest version (v${outcome.currentVersion})",
                            "شما روی جدیدترین نسخه هستید (v${outcome.currentVersion})",
                        ),
                    )
                }
            }
            UpdateCheckOutcome.NoPublishedRelease -> {
                statusView?.text = "v$currentVersion"
                if (interactive) {
                    uiDialogBuilder(uiTr("Releases", "انتشارها"))
                        .setMessage(
                            uiTr(
                                "No public release tag is published on ${AppDistributionConfig.updateRepo} yet.",
                                "هنوز نسخه منتشرشده‌ای در مخزن ${AppDistributionConfig.updateRepo} ثبت نشده است.",
                            ),
                        )
                        .setPositiveButton(uiTr("Open GitHub", "باز کردن گیتهاب")) { _, _ ->
                            openExternalUrl(AppDistributionConfig.githubReleasesUrl())
                        }
                        .setNegativeButton(uiTr("Close", "بستن"), null)
                        .show()
                }
            }
            is UpdateCheckOutcome.Error -> {
                statusView?.text = "v$currentVersion"
                if (interactive) {
                    showToClientMessage(
                        uiTr(
                            "Unable to reach GitHub right now",
                            "امکان بررسی نسخه جدید از گیتهاب وجود ندارد",
                        ),
                    )
                }
            }
        }
    }
}

private fun MainActivity.showUpdateAvailableDialog(
    currentVersion: String,
    release: GitHubReleaseInfo,
) {
    val notesPreview = release.notes
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .take(6)
        .joinToString("\n")
        .take(420)
    val message = buildString {
        append(
            uiTr(
                "Current version: v$currentVersion\nLatest release: ${release.tagName}",
                "نسخه فعلی: v$currentVersion\nنسخه جدید: ${release.tagName}",
            ),
        )
        if (notesPreview.isNotEmpty()) {
            append("\n\n")
            append(notesPreview)
        }
    }
    uiDialogBuilder(uiTr("Update available", "نسخه جدید موجود است"))
        .setMessage(message)
        .setPositiveButton(uiTr("Open download page", "باز کردن صفحه دانلود")) { _, _ ->
            openExternalUrl(release.htmlUrl.ifBlank { AppDistributionConfig.githubReleasesUrl() })
        }
        .setNegativeButton(uiTr("Later", "بعداً"), null)
        .show()
}

private fun MainActivity.openExternalUrl(url: String) {
    runCatching {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }.onFailure {
        showToClientMessage(uiTr("No browser found to open link", "مرورگری برای باز کردن لینک پیدا نشد"))
    }
}

internal fun fetchLatestGitHubRelease(apiUrl: String, currentVersion: String): UpdateCheckOutcome {
    var conn: HttpURLConnection? = null
    return try {
        conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "TOClient-Android/$currentVersion")
        }
        val code = conn.responseCode
        if (code == 404) return UpdateCheckOutcome.NoPublishedRelease
        if (code !in 200..299) return UpdateCheckOutcome.Error("HTTP $code")
        val body = conn.inputStream.bufferedReader().use { it.readText() }
        val json = JSONObject(body)
        val tagName = json.optString("tag_name").trim()
        val htmlUrl = json.optString("html_url").trim()
        val releaseName = json.optString("name").trim().ifEmpty { tagName }
        val notes = json.optString("body").trim()
        if (tagName.isEmpty()) return UpdateCheckOutcome.NoPublishedRelease
        if (compareSemanticVersions(tagName, currentVersion) > 0) {
            UpdateCheckOutcome.UpdateAvailable(
                currentVersion = currentVersion,
                release = GitHubReleaseInfo(
                    tagName = tagName,
                    title = releaseName,
                    notes = notes,
                    htmlUrl = htmlUrl,
                ),
            )
        } else {
            UpdateCheckOutcome.UpToDate(currentVersion)
        }
    } catch (t: Throwable) {
        UpdateCheckOutcome.Error(t.message)
    } finally {
        runCatching { conn?.disconnect() }
    }
}

internal fun compareSemanticVersions(candidateRaw: String, currentRaw: String): Int {
    fun parseParts(raw: String): List<Int> {
        val cleaned = raw.trim().lowercase(Locale.ROOT)
            .removePrefix("v")
            .substringBefore('-')
            .substringBefore('+')
        return cleaned.split('.').map { token ->
            token.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }
    }
    val a = parseParts(candidateRaw)
    val b = parseParts(currentRaw)
    val maxLen = maxOf(a.size, b.size)
    for (i in 0 until maxLen) {
        val va = a.getOrElse(i) { 0 }
        val vb = b.getOrElse(i) { 0 }
        if (va != vb) return va.compareTo(vb)
    }
    return 0
}
