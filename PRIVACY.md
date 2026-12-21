# Privacy Policy — TO Client

**Effective Date:** December 21, 2026  
**Application:** TO Client (`com.toclient.android`)

TO Client is built on a **zero-telemetry, local-first** design. We do not operate user accounts, tracking servers, advertising SDKs, or analytics pipelines.

## 1. Data Stored on Your Device
- **Server configurations, subscriptions, preferences, and app routing selections** are stored locally on your device in encrypted / app-private storage.
- **Encrypted backups** (`TOCLIENT-BACKUP`) are exported and restored solely to locations you explicitly choose via Android's document picker and remain protected with your backup password.

## 2. Network Requests Initiated by You
TO Client only makes network connections in direct response to your actions or settings you explicitly enable:
- **VPN / Tunnel Connections:** Traffic is routed strictly through the servers or proxies you import and select.
- **Subscriptions:** Fetching/refreshing subscription URLs contacts only the subscription endpoints you added.
- **Diagnostics & Connection Journey:** Running **Exit IP check** or **Speed Test** queries public IP/latency diagnostic endpoints to display your exit location, ISP, speed, and jitter.
- **Routing Rule / Geo Updates:** Optional updates download standard GeoIP/GeoSite routing databases when triggered.
- **GitHub Update Check (Non-Play Builds Only):** In GitHub-distributed builds, checking for updates queries `api.github.com` for the latest public release tag. Auto-check on startup is **off by default** and only runs if you enable it in **Settings → About**.

## 3. Data We Do NOT Collect
- No names, emails, phone numbers, or accounts.
- No browsing history, DNS logs, or VPN traffic logs sent to the developer.
- No device advertising IDs, analytics beacons, or crash-tracking SaaS uploads.

## 4. Permissions
- **`VPN Service` (`BIND_VPN_SERVICE`)**: Required solely to establish the local Android VPN interface when you start a tunnel.
- **`Camera` (`CAMERA`, optional)**: Requested only when you tap QR scan to import a configuration.
- **`Notifications` (`POST_NOTIFICATIONS`, Android 13+)**: Used to display persistent VPN connection status and live traffic controls while connected.
- **`Installed Apps Query` (`QUERY_ALL_PACKAGES`)**: Used locally on-device solely to let you choose per-app Bypass or Gaming split-tunneling rules; your installed app list never leaves your device.

## 5. Contact & Source Transparency
Source code and full license terms are publicly verifiable in this repository under **GNU AGPL-3.0**.

---

<div dir="rtl">

# سیاست حریم خصوصی — کلاینت تی‌او

**تاریخ اجرا:** ۱ دی ۱۴۰۵  
**برنامه:** کلاینت تی‌او

کلاینت تی‌او با رویکرد **بدون ردیابی و تماماً محلی** طراحی شده است. این برنامه هیچ حساب کاربری، سرور آمارگیری، تبلیغات یا ابزار تحلیل رفتار کاربر ندارد.

## ۱. داده‌های ذخیره‌شده روی دستگاه شما
- **پیکربندی‌ها، لینک‌های اشتراک، تنظیمات ظاهر و فهرست برنامه‌های انتخابی** به‌صورت محلی و ایمن فقط روی دستگاه خودتان ذخیره می‌شوند.
- **فایل‌های پشتیبان رمزگذاری‌شده** فقط در مسیری که خودتان از طریق پنجره سیستم انتخاب می‌کنید ذخیره شده و با گذرواژه خودتان محافظت می‌شوند.

## ۲. ارتباطات شبکه به دستور خود کاربر
برنامه تنها زمانی ارتباط شبکه برقرار می‌کند که شما کاری را اجرا کرده یا گزینه‌ای را فعال کرده باشید:
- **اتصال به سرورها:** ترافیک شبکه فقط از طریق سرورهایی که خودتان وارد و انتخاب کرده‌اید عبور می‌کند.
- **به‌روزرسانی اشتراک:** تنها به نشانی اشتراکی که خودتان ثبت کرده‌اید متصل می‌شود.
- **تست سرعت و بررسی مسیر اتصال:** هنگام اجرای تست سرعت یا بررسی آی‌پی خروجی، برای نمایش شهر، کشور، ارائه‌دهنده اینترنت و کیفیت خط با سرویس تست عمومی ارتباط برقرار می‌شود.
- **به‌روزرسانی فایل‌های مسیریابی:** در صورت انتخاب کاربر، فایل‌های استاندارد مسیریابی جغرافیایی دریافت می‌شوند.
- **بررسی نسخه جدید در گیتهاب (فقط در نسخه غیراز گوگل‌پلی):** با زدن دکمه بررسی نسخه جدید یا فعال‌سازی گزینه بررسی خودکار در تنظیمات، فقط آخرین تگ انتشار عمومی از گیتهاب استعلام می‌شود. بررسی خودکار در حالت پیش‌فرض خاموش است.

## ۳. مواردی که هرگز جمع‌آوری نمی‌شوند
- هیچ نام، شماره تلفن، ایمیل یا حساب کاربری ثبت نمی‌شود.
- هیچ تاریخچه مرور وب یا گزارش ترافیک شما برای توسعه‌دهنده ارسال نمی‌شود.
- فهرست برنامه‌های نصب‌شده روی گوشی شما هرگز از دستگاه خارج نمی‌شود و فقط به‌صورت محلی برای انتخاب برنامه‌ها در حالت گیمینگ یا فیلترشکن استفاده می‌شود.

</div>
