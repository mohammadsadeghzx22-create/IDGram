#!/usr/bin/env python3
"""Apply IDGram's Telegram tg://openmessage user_id integration to the uploaded source."""
from pathlib import Path
import sys

def replace_once(text: str, old: str, new: str, label: str) -> str:
    count = text.count(old)
    if count != 1:
        raise RuntimeError(f"{label}: expected exactly one matching source block, found {count}")
    return text.replace(old, new, 1)

def patch_kotlin(path: Path) -> None:
    text = path.read_text(encoding="utf-8")
    if "private var pendingDeepLinkUserId: Long? = null" in text:
        print("Kotlin deep-link support already exists.")
        return

    text = replace_once(text, "import android.app.Activity\n",
        "import android.app.Activity\nimport android.content.Intent\nimport android.net.Uri\n", "Kotlin imports")
    text = replace_once(text, "    private var currentId: Long = 0\n",
        "    private var currentId: Long = 0\n    private var pendingDeepLinkUserId: Long? = null\n", "pending deep-link state")
    text = replace_once(text, "        prefs = securePreferences()\n",
        "        prefs = securePreferences()\n        pendingDeepLinkUserId = parseIncomingUserId(intent)\n", "initial intent parsing")
    text = replace_once(text,
        "            is TdApi.AuthorizationStateReady -> runOnUiThread { showSearch() }\n",
        "            is TdApi.AuthorizationStateReady -> runOnUiThread { showSearch(pendingDeepLinkUserId) }\n",
        "authorized-state routing")
    text = replace_once(text, "    private fun securePreferences(): android.content.SharedPreferences {\n",
"""    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val userId = parseIncomingUserId(intent) ?: return
        pendingDeepLinkUserId = userId
        if (stage == Stage.SEARCH) {
            showSearch(userId)
        } else {
            setMessage("لینک دریافت شد؛ بعد از ورود به تلگرام شناسه بررسی می‌شود.")
        }
    }

    private fun parseIncomingUserId(source: Intent): Long? {
        val uri = source.data ?: return null
        if (!uri.scheme.equals("tg", ignoreCase = true)) return null
        if (!uri.host.equals("openmessage", ignoreCase = true)) return null
        return uri.getQueryParameter("user_id")
            ?.toLongOrNull()
            ?.takeIf { it > 0L && it <= 9_007_199_254_740_991L }
    }

    private fun parseUserIdInput(raw: String): Long? {
        val value = raw.trim()
        val numeric = value.toLongOrNull()
        if (numeric != null) {
            return numeric.takeIf { it > 0L && it <= 9_007_199_254_740_991L }
        }
        val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return null
        if (!uri.scheme.equals("tg", ignoreCase = true)) return null
        if (!uri.host.equals("openmessage", ignoreCase = true)) return null
        return uri.getQueryParameter("user_id")
            ?.toLongOrNull()
            ?.takeIf { it > 0L && it <= 9_007_199_254_740_991L }
    }

    private fun securePreferences(): android.content.SharedPreferences {
""", "deep-link parser methods")
    text = replace_once(text, "    private fun showSearch() {\n",
        "    private fun showSearch(deepLinkUserId: Long? = null) {\n        val requestedUserId = deepLinkUserId ?: pendingDeepLinkUserId\n        pendingDeepLinkUserId = null\n", "search screen signature")
    text = replace_once(text,
        '        val id = field("Telegram User ID", InputType.TYPE_CLASS_NUMBER)\n        body.addView(id, lpTop(16))\n',
        '        val id = field("شناسه عددی یا لینک tg://openmessage", InputType.TYPE_CLASS_TEXT)\n        if (requestedUserId != null) id.setText(requestedUserId.toString())\n        body.addView(id, lpTop(16))\n',
        "search input")
    text = replace_once(text,
"""            val value = id.text.toString().trim().toLongOrNull()
            if (value == null || value <= 0 || value > 9_007_199_254_740_991L) {
""",
"""            val value = parseUserIdInput(id.text.toString())
            if (value == null) {
""", "search input parsing")
    text = replace_once(text,
        "        install(body)\n    }\n\n    private fun searchUser(userId: Long) {\n",
        "        install(body)\n        if (requestedUserId != null) searchUser(requestedUserId)\n    }\n\n    private fun searchUser(userId: Long) {\n",
        "automatic deep-link lookup")
    text = replace_once(text,
        "        currentId = userId\n        setMessage(\"در حال بررسی شناسه…\")\n",
        "        currentId = userId\n        avatarBitmap = null\n        profileImage = null\n        setMessage(\"در حال بررسی شناسه در داده‌های همین حساب تلگرام…\")\n",
        "lookup status")
    text = replace_once(text,
        '                    setMessage("پروفایل پیدا نشد یا این شناسه در داده‌های قابل‌دسترسی حساب نیست. جزئیات تلگرام: \${result.message}")\n',
        '                    setMessage("این شناسه در داده‌های شناخته‌شدهٔ همین حساب نیست یا تلگرام اجازهٔ دسترسی نمی‌دهد. صرفِ داشتن ID برای کشف پروفایل کافی نیست. جزئیات: \${result.message}")\n',
        "lookup error explanation")
    path.write_text(text, encoding="utf-8")
    print("Patched MainActivity.kt with tg://openmessage and pasted-link support.")

def patch_manifest(path: Path) -> None:
    text = path.read_text(encoding="utf-8")
    if 'android:host="openmessage"' in text:
        print("Manifest deep-link intent filter already exists.")
        return
    old = """            android:configChanges="orientation|screenSize|keyboardHidden"
            android:exported="true">
        </activity>"""
    new = """            android:configChanges="orientation|screenSize|keyboardHidden"
            android:exported="true"
            android:launchMode="singleTop">
            <intent-filter>
                <action android:name="android.intent.action.VIEW" />
                <category android:name="android.intent.category.DEFAULT" />
                <category android:name="android.intent.category.BROWSABLE" />
                <data android:scheme="tg" android:host="openmessage" />
            </intent-filter>
        </activity>"""
    text = replace_once(text, old, new, "AndroidManifest activity")
    path.write_text(text, encoding="utf-8")
    print("Registered tg://openmessage links in AndroidManifest.xml.")

def main() -> None:
    root = Path(sys.argv[1] if len(sys.argv) > 1 else ".").resolve()
    kotlin = root / "app/src/main/java/com/idgram/app/MainActivity.kt"
    manifest = root / "app/src/main/AndroidManifest.xml"
    if not kotlin.is_file() or not manifest.is_file():
        raise SystemExit(f"IDGram Android source not found under {root}")
    patch_kotlin(kotlin)
    patch_manifest(manifest)

if __name__ == "__main__":
    main()
