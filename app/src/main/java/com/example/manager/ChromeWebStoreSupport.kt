package com.example.manager

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Locale

/**
 * Chrome Web Store & Manifest V2/V3 package compatibility layer:
 * - Detects Chrome Web Store URLs and Chrome download/switch prompts so WebView installs directly.
 * - Unpacks CRX2 & CRX3 binary headers into standard ZIP payloads with strict bounds validation.
 * - Extracts 32-char Chrome Web Store extension IDs from store URLs or direct IDs.
 * - Resolves WebExtension `__MSG_<key>__` i18n placeholders from `_locales/<lang>/messages.json`.
 * - Extracts Chrome Theme colors/wallpapers, extension icons, and self-contained popup/new-tab HTML.
 * - Builds an isolated `chrome.*` / `browser.*` WebExtension runtime shim using closure-private
 *   storage (never touching host page storage) plus optional WebMessage bridge for `tabs`, `proxy`,
 *   `scripting`, and persisted `storage`.
 */
object ChromeWebStoreSupport {

    const val CHROME_WEB_STORE_HOME_URL = "https://chromewebstore.google.com/"
    const val MAX_BINARY_PACKAGE_BYTES = 40 * 1024 * 1024 // 40 MiB cap
    const val MAX_CRX_HEADER_BYTES = 1 * 1024 * 1024      // 1 MiB header cap
    const val MAX_POPUP_HTML_BYTES = 2 * 1024 * 1024      // 2 MiB inline popup cap
    const val MAX_NEWTAB_HTML_BYTES = 2 * 1024 * 1024     // 2 MiB inline new-tab cap
    const val MAX_ICON_DATA_URI_BYTES = 64 * 1024         // 64 KiB toolbar icon cap
    const val MAX_THEME_BG_DATA_URI_BYTES = 384 * 1024    // 384 KiB theme wallpaper cap
    const val MAX_INLINE_IMG_ASSET_BYTES = 128 * 1024     // 128 KiB per inline popup/newtab image
    const val MAX_BACKGROUND_JS_BYTES = 1024 * 1024       // 1 MiB background script cap

    private val CHROME_EXT_ID_REGEX = Regex("^[a-p]{32}$")
    private val MSG_PLACEHOLDER_REGEX = Regex("__MSG_([A-Za-z0-9_@]+)__")
    private val SCRIPT_SRC_REGEX = Regex(
        """<script\b[^>]*\bsrc\s*=\s*["']([^"']+)["'][^>]*>\s*</script>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val LINK_CSS_REGEX = Regex(
        """<link\b[^>]*\brel\s*=\s*["']stylesheet["'][^>]*\bhref\s*=\s*["']([^"']+)["'][^>]*>|<link\b[^>]*\bhref\s*=\s*["']([^"']+)["'][^>]*\brel\s*=\s*["']stylesheet["'][^>]*>""",
        RegexOption.IGNORE_CASE
    )
    private val IMG_SRC_REGEX = Regex(
        """(<img\b[^>]*\bsrc\s*=\s*["'])([^"']+)(["'][^>]*>)""",
        RegexOption.IGNORE_CASE
    )
    private val CSS_URL_REGEX = Regex(
        """url\(\s*["']?([^"')]+?)["']?\s*\)""",
        RegexOption.IGNORE_CASE
    )

    fun isChromeWebStoreUrl(url: String?): Boolean {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        return try {
            val uri = Uri.parse(trimmed)
            val host = uri.host?.lowercase(Locale.US)?.trimEnd('.') ?: return false
            when (host) {
                "chromewebstore.google.com" -> true
                "chrome.google.com" -> {
                    val path = uri.path?.lowercase(Locale.US).orEmpty()
                    path.startsWith("/webstore")
                }
                else -> false
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Returns true if [url] is a redirect or prompt trying to send the user to download/open
     * Google Chrome instead of installing an extension in this browser.
     */
    fun isChromeInstallPromptUrl(url: String?): Boolean {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase(Locale.US)
        if (lower.startsWith("market://") && lower.contains("com.android.chrome")) return true
        if (lower.startsWith("intent://") && (lower.contains("com.android.chrome") || lower.contains("google.com/chrome"))) {
            return true
        }
        return try {
            val uri = Uri.parse(trimmed)
            val host = uri.host?.lowercase(Locale.US)?.trimEnd('.') ?: return false
            val path = uri.path?.lowercase(Locale.US).orEmpty()
            when {
                (host == "www.google.com" || host == "google.com") &&
                    (path == "/chrome" || path.startsWith("/chrome/")) -> true
                host == "chrome.google.com" && (path == "/chrome" || path.startsWith("/chrome/")) -> true
                host == "play.google.com" && path.contains("/store/apps/details") &&
                    uri.getQueryParameter("id")?.equals("com.android.chrome", ignoreCase = true) == true -> true
                else -> false
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Extracts a valid 32-character Chrome Web Store extension ID (`[a-p]{32}`) from:
     * - Raw extension ID (e.g. `eimadpbcbfnmbkopoojfekhnkhdbieeh`)
     * - `https://chromewebstore.google.com/detail/<slug>/<id>`
     * - `https://chromewebstore.google.com/detail/<id>`
     * - `https://chrome.google.com/webstore/detail/<slug>/<id>`
     */
    fun extractChromeExtensionId(rawInput: String?): String? {
        val trimmed = rawInput?.trim().orEmpty()
        if (trimmed.isEmpty()) return null

        val lowerDirect = trimmed.lowercase(Locale.US)
        if (CHROME_EXT_ID_REGEX.matches(lowerDirect)) {
            return lowerDirect
        }

        if (!trimmed.startsWith("https://", ignoreCase = true) &&
            !trimmed.startsWith("http://", ignoreCase = true)
        ) {
            return null
        }

        return try {
            val uri = Uri.parse(trimmed)
            val host = uri.host?.lowercase(Locale.US)?.trimEnd('.') ?: return null
            val isWebStoreHost = host == "chromewebstore.google.com" || host == "chrome.google.com"
            if (!isWebStoreHost) return null

            val segments = uri.pathSegments?.filter { it.isNotBlank() }.orEmpty()
            val detailIdx = segments.indexOfFirst { it.equals("detail", ignoreCase = true) }
            if (detailIdx < 0) return null

            for (i in (detailIdx + 1) until segments.size) {
                val candidate = segments[i].lowercase(Locale.US)
                if (CHROME_EXT_ID_REGEX.matches(candidate)) {
                    return candidate
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Builds the official HTTPS Chrome Web Store CRX3 download URL for a validated extension ID.
     */
    fun buildChromeWebStoreCrxUrl(extensionId: String): String? {
        val cleanId = extensionId.trim().lowercase(Locale.US)
        if (!CHROME_EXT_ID_REGEX.matches(cleanId)) return null
        return "https://clients2.google.com/service/update2/crx" +
            "?response=redirect&prodversion=135.0.7049.111&acceptformat=crx2,crx3" +
            "&x=id%3D$cleanId%26installsource%3Dondemand%26uc"
    }

    fun isZipMagic(bytes: ByteArray, offset: Int = 0): Boolean {
        if (offset < 0 || bytes.size - offset < 4) return false
        return bytes[offset] == 0x50.toByte() &&
            bytes[offset + 1] == 0x4B.toByte() &&
            (bytes[offset + 2] == 0x03.toByte() || bytes[offset + 2] == 0x05.toByte()) &&
            (bytes[offset + 3] == 0x04.toByte() || bytes[offset + 3] == 0x06.toByte())
    }

    fun isCrxMagic(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        return bytes[0] == 0x43.toByte() && // 'C'
            bytes[1] == 0x72.toByte() &&    // 'r'
            bytes[2] == 0x32.toByte() &&    // '2'
            bytes[3] == 0x34.toByte()       // '4'
    }

    fun isBinaryExtensionArchive(bytes: ByteArray): Boolean =
        isCrxMagic(bytes) || isZipMagic(bytes)

    private fun readUint32LE(bytes: ByteArray, offset: Int): Long {
        return (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)
    }

    data class CrxVerificationResult(
        val isValid: Boolean,
        val isSigned: Boolean,
        val format: String, // "CRX3", "CRX2", "ZIP", "INVALID"
        val derivedExtensionId: String? = null,
        val matchedExpectedId: Boolean = false,
        val zipBytes: ByteArray? = null,
        val reason: String = ""
    )

    private val CRX3_SIGNED_DATA_PREFIX = "CRX3 SignedData\u0000".toByteArray(Charsets.US_ASCII)
    private const val MAX_PROTO_FIELDS = 128

    private data class ProtoField(val fieldNumber: Int, val wireType: Int, val bytesValue: ByteArray?)

    private fun readVarint(buf: ByteArray, start: Int, end: Int): Pair<Long, Int>? {
        var result = 0L
        var shift = 0
        var idx = start
        while (idx < end && shift < 64) {
            val b = buf[idx].toInt() and 0xFF
            idx++
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result to idx
            shift += 7
        }
        return null
    }

    private fun parseProtoLengthDelimitedFields(buf: ByteArray): List<ProtoField>? {
        val fields = mutableListOf<ProtoField>()
        var pos = 0
        val end = buf.size
        while (pos < end) {
            if (fields.size >= MAX_PROTO_FIELDS) return null
            val (tag, afterTag) = readVarint(buf, pos, end) ?: return null
            if (tag <= 0) return null
            val fieldNumLong = tag ushr 3
            if (fieldNumLong <= 0 || fieldNumLong > Int.MAX_VALUE.toLong()) return null
            val wireType = (tag and 0x7L).toInt()
            pos = afterTag
            when (wireType) {
                0 -> { // varint
                    val (_, next) = readVarint(buf, pos, end) ?: return null
                    pos = next
                    fields.add(ProtoField(fieldNumLong.toInt(), wireType, null))
                }
                1 -> { // 64-bit
                    if (end - pos < 8) return null
                    pos += 8
                    fields.add(ProtoField(fieldNumLong.toInt(), wireType, null))
                }
                2 -> { // length-delimited
                    val (lenLong, afterLen) = readVarint(buf, pos, end) ?: return null
                    if (lenLong < 0 || lenLong > (end - afterLen).toLong()) return null
                    val len = lenLong.toInt()
                    val slice = buf.copyOfRange(afterLen, afterLen + len)
                    pos = afterLen + len
                    fields.add(ProtoField(fieldNumLong.toInt(), wireType, slice))
                }
                5 -> { // 32-bit
                    if (end - pos < 4) return null
                    pos += 4
                    fields.add(ProtoField(fieldNumLong.toInt(), wireType, null))
                }
                else -> return null
            }
        }
        return fields
    }

    /**
     * Derives the canonical 32-character Chrome extension ID (`a`–`p`) from a DER X.509 public key:
     * first 16 bytes of `SHA-256(publicKey)` encoded as nibbles mapped to `'a' + nibble`.
     */
    fun deriveExtensionIdFromPublicKey(publicKeyDer: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(publicKeyDer)
        val out = CharArray(32)
        for (i in 0 until 16) {
            val b = digest[i].toInt() and 0xFF
            out[i * 2] = ('a'.code + (b ushr 4)).toChar()
            out[i * 2 + 1] = ('a'.code + (b and 0x0F)).toChar()
        }
        return String(out)
    }

    private fun bytesToExtensionId(crxIdBytes: ByteArray): String? {
        if (crxIdBytes.size != 16) return null
        val out = CharArray(32)
        for (i in 0 until 16) {
            val b = crxIdBytes[i].toInt() and 0xFF
            out[i * 2] = ('a'.code + (b ushr 4)).toChar()
            out[i * 2 + 1] = ('a'.code + (b and 0x0F)).toChar()
        }
        return String(out)
    }

    private fun uint32LE(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 24) and 0xFF).toByte()
    )

    private fun verifyJcaSignature(
        keyAlg: String,
        sigAlg: String,
        pubKeyDer: ByteArray,
        signatureBytes: ByteArray,
        chunks: List<ByteArray>
    ): Boolean = try {
        val pubKey = KeyFactory.getInstance(keyAlg).generatePublic(X509EncodedKeySpec(pubKeyDer))
        val verifier = Signature.getInstance(sigAlg)
        verifier.initVerify(pubKey)
        for (chunk in chunks) {
            if (chunk.isNotEmpty()) verifier.update(chunk)
        }
        verifier.verify(signatureBytes)
    } catch (_: Throwable) {
        false
    }

    /**
     * Cryptographically verifies CRX3 (`Cr24` v3 protobuf) or CRX2 (`Cr24` v2 RSA) headers against
     * the embedded ZIP payload and optional [expectedExtensionId].
     */
    fun verifyCrxSignature(
        rawBytes: ByteArray,
        expectedExtensionId: String? = null
    ): CrxVerificationResult {
        val normalizedExpected = expectedExtensionId?.trim()?.lowercase(Locale.US)?.takeIf {
            CHROME_EXT_ID_REGEX.matches(it)
        }
        if (rawBytes.size < 4 || rawBytes.size > MAX_BINARY_PACKAGE_BYTES) {
            return CrxVerificationResult(false, false, "INVALID", reason = "Package size out of bounds")
        }
        if (isZipMagic(rawBytes, 0)) {
            return CrxVerificationResult(
                isValid = normalizedExpected == null,
                isSigned = false,
                format = "ZIP",
                matchedExpectedId = false,
                zipBytes = rawBytes,
                reason = if (normalizedExpected != null) "Unsigned ZIP rejected for store install" else "Unsigned local ZIP"
            )
        }
        if (!isCrxMagic(rawBytes)) {
            return CrxVerificationResult(false, false, "INVALID", reason = "Unrecognized CRX magic header")
        }

        val version = readUint32LE(rawBytes, 4)
        return when (version) {
            3L -> verifyCrx3(rawBytes, normalizedExpected)
            2L -> verifyCrx2(rawBytes, normalizedExpected)
            else -> CrxVerificationResult(false, false, "INVALID", reason = "Unsupported CRX version: $version")
        }
    }

    private fun verifyCrx3(rawBytes: ByteArray, expectedId: String?): CrxVerificationResult {
        if (rawBytes.size < 12) {
            return CrxVerificationResult(false, false, "CRX3", reason = "Truncated CRX3 header")
        }
        val headerSizeLong = readUint32LE(rawBytes, 8)
        if (headerSizeLong < 0 || headerSizeLong > MAX_CRX_HEADER_BYTES) {
            return CrxVerificationResult(false, false, "CRX3", reason = "CRX3 header size out of bounds")
        }
        val zipOffsetLong = 12L + headerSizeLong
        if (zipOffsetLong >= rawBytes.size.toLong() || zipOffsetLong > Int.MAX_VALUE.toLong()) {
            return CrxVerificationResult(false, false, "CRX3", reason = "Truncated CRX3 payload")
        }
        val zipOffset = zipOffsetLong.toInt()
        if (!isZipMagic(rawBytes, zipOffset)) {
            return CrxVerificationResult(false, false, "CRX3", reason = "Missing ZIP payload after CRX3 header")
        }
        val headerBytes = rawBytes.copyOfRange(12, zipOffset)
        val zipBytes = rawBytes.copyOfRange(zipOffset, rawBytes.size)

        val topFields = parseProtoLengthDelimitedFields(headerBytes)
            ?: return CrxVerificationResult(false, false, "CRX3", reason = "Malformed CRX3 protobuf header")

        val signedHeaderData = topFields.firstOrNull { it.fieldNumber == 10000 && it.wireType == 2 }?.bytesValue
            ?: return CrxVerificationResult(false, false, "CRX3", reason = "Missing CRX3 signed_header_data")
        val signedDataFields = parseProtoLengthDelimitedFields(signedHeaderData)
            ?: return CrxVerificationResult(false, false, "CRX3", reason = "Malformed CRX3 SignedData")
        val crxIdBytes = signedDataFields.firstOrNull { it.fieldNumber == 1 && it.wireType == 2 }?.bytesValue
            ?: return CrxVerificationResult(false, false, "CRX3", reason = "Missing crx_id in CRX3 SignedData")
        val headerCrxId = bytesToExtensionId(crxIdBytes)
            ?: return CrxVerificationResult(false, false, "CRX3", reason = "Invalid crx_id length")

        if (expectedId != null && headerCrxId != expectedId) {
            return CrxVerificationResult(
                isValid = false,
                isSigned = true,
                format = "CRX3",
                derivedExtensionId = headerCrxId,
                matchedExpectedId = false,
                reason = "CRX3 header crx_id mismatch"
            )
        }

        val signedChunks = listOf(
            CRX3_SIGNED_DATA_PREFIX,
            uint32LE(signedHeaderData.size),
            signedHeaderData,
            zipBytes
        )

        var anyValidProof = false
        var matchedProofId: String? = null
        val proofEntries = topFields.filter { (it.fieldNumber == 2 || it.fieldNumber == 3) && it.wireType == 2 && it.bytesValue != null }
        for (proof in proofEntries) {
            val proofFields = parseProtoLengthDelimitedFields(proof.bytesValue!!) ?: continue
            val pubKey = proofFields.firstOrNull { it.fieldNumber == 1 && it.wireType == 2 }?.bytesValue ?: continue
            val sigBytes = proofFields.firstOrNull { it.fieldNumber == 2 && it.wireType == 2 }?.bytesValue ?: continue
            val ok = if (proof.fieldNumber == 2) {
                verifyJcaSignature("RSA", "SHA256withRSA", pubKey, sigBytes, signedChunks)
            } else {
                verifyJcaSignature("EC", "SHA256withECDSA", pubKey, sigBytes, signedChunks)
            }
            if (ok) {
                val proofId = deriveExtensionIdFromPublicKey(pubKey)
                anyValidProof = true
                if (proofId == headerCrxId) {
                    matchedProofId = proofId
                    break
                }
            }
        }

        if (!anyValidProof) {
            return CrxVerificationResult(false, true, "CRX3", headerCrxId, false, reason = "No valid CRX3 signature proof found")
        }
        if (matchedProofId == null) {
            return CrxVerificationResult(false, true, "CRX3", headerCrxId, false, reason = "Valid CRX3 proof does not match crx_id")
        }
        val expectedMatched = expectedId == null || matchedProofId == expectedId
        return CrxVerificationResult(
            isValid = expectedMatched,
            isSigned = true,
            format = "CRX3",
            derivedExtensionId = matchedProofId,
            matchedExpectedId = expectedId != null && expectedMatched,
            zipBytes = if (expectedMatched) zipBytes else null,
            reason = if (expectedMatched) "Verified CRX3 signature" else "CRX3 ID mismatch"
        )
    }

    private fun verifyCrx2(rawBytes: ByteArray, expectedId: String?): CrxVerificationResult {
        if (rawBytes.size < 16) {
            return CrxVerificationResult(false, false, "CRX2", reason = "Truncated CRX2 header")
        }
        val pubKeyLenLong = readUint32LE(rawBytes, 8)
        val sigLenLong = readUint32LE(rawBytes, 12)
        if (pubKeyLenLong <= 0 || sigLenLong <= 0 || pubKeyLenLong + sigLenLong > MAX_CRX_HEADER_BYTES) {
            return CrxVerificationResult(false, false, "CRX2", reason = "CRX2 header size out of bounds")
        }
        val zipOffsetLong = 16L + pubKeyLenLong + sigLenLong
        if (zipOffsetLong >= rawBytes.size.toLong() || zipOffsetLong > Int.MAX_VALUE.toLong()) {
            return CrxVerificationResult(false, false, "CRX2", reason = "Truncated CRX2 payload")
        }
        val pubKeyEnd = 16 + pubKeyLenLong.toInt()
        val zipOffset = zipOffsetLong.toInt()
        if (!isZipMagic(rawBytes, zipOffset)) {
            return CrxVerificationResult(false, false, "CRX2", reason = "Missing ZIP payload after CRX2 header")
        }
        val pubKey = rawBytes.copyOfRange(16, pubKeyEnd)
        val sigBytes = rawBytes.copyOfRange(pubKeyEnd, zipOffset)
        val zipBytes = rawBytes.copyOfRange(zipOffset, rawBytes.size)
        val derivedId = deriveExtensionIdFromPublicKey(pubKey)

        val sigOk = verifyJcaSignature("RSA", "SHA1withRSA", pubKey, sigBytes, listOf(zipBytes)) ||
            verifyJcaSignature("RSA", "SHA256withRSA", pubKey, sigBytes, listOf(zipBytes))
        if (!sigOk) {
            return CrxVerificationResult(false, true, "CRX2", derivedId, false, reason = "Invalid CRX2 RSA signature")
        }
        val expectedMatched = expectedId == null || derivedId == expectedId
        return CrxVerificationResult(
            isValid = expectedMatched,
            isSigned = true,
            format = "CRX2",
            derivedExtensionId = derivedId,
            matchedExpectedId = expectedId != null && expectedMatched,
            zipBytes = if (expectedMatched) zipBytes else null,
            reason = if (expectedMatched) "Verified CRX2 signature" else "CRX2 extension ID mismatch"
        )
    }

    /**
     * Strips CRX2 or CRX3 binary headers and returns the embedded ZIP bytes.
     * If [rawBytes] is already a ZIP/XPI archive, returns it as-is.
     * Returns null if the header is malformed, truncated, or exceeds safe bounds.
     */
    fun extractZipBytesFromPackage(rawBytes: ByteArray): ByteArray? {
        if (rawBytes.size < 4 || rawBytes.size > MAX_BINARY_PACKAGE_BYTES) return null

        if (isZipMagic(rawBytes, 0)) {
            return rawBytes
        }

        if (!isCrxMagic(rawBytes)) {
            return null
        }

        val version = readUint32LE(rawBytes, 4)
        val zipOffsetLong = when (version) {
            3L -> {
                if (rawBytes.size < 12) return null
                val headerSize = readUint32LE(rawBytes, 8)
                if (headerSize < 0 || headerSize > MAX_CRX_HEADER_BYTES) return null
                12L + headerSize
            }
            2L -> {
                if (rawBytes.size < 16) return null
                val pubKeyLen = readUint32LE(rawBytes, 8)
                val sigLen = readUint32LE(rawBytes, 12)
                if (pubKeyLen < 0 || sigLen < 0 || pubKeyLen + sigLen > MAX_CRX_HEADER_BYTES) return null
                16L + pubKeyLen + sigLen
            }
            else -> return null
        }

        if (zipOffsetLong >= rawBytes.size.toLong() || zipOffsetLong > Int.MAX_VALUE.toLong()) {
            return null
        }
        val zipOffset = zipOffsetLong.toInt()
        if (!isZipMagic(rawBytes, zipOffset)) {
            return null
        }
        return rawBytes.copyOfRange(zipOffset, rawBytes.size)
    }

    fun readBoundedBytes(stream: InputStream, maxBytes: Int = MAX_BINARY_PACKAGE_BYTES): ByteArray {
        val baos = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        var count: Int
        while (stream.read(buffer).also { count = it } != -1) {
            total += count
            if (total > maxBytes) {
                throw SecurityException("Ukuran paket ekstensi melebihi batas aman (${maxBytes / (1024 * 1024)} MB)")
            }
            baos.write(buffer, 0, count)
        }
        return baos.toByteArray()
    }

    /**
     * Loads localized key->message strings from `_locales/<locale>/messages.json` inside the archive.
     */
    fun loadLocaleMessages(
        bundledFiles: Map<String, String>,
        defaultLocale: String?
    ): Map<String, String> {
        val candidates = LinkedHashSet<String>()
        val cleanDefault = defaultLocale?.trim()?.replace('-', '_').orEmpty()
        if (cleanDefault.isNotEmpty()) {
            candidates.add("_locales/$cleanDefault/messages.json")
            if (cleanDefault.contains('_')) {
                candidates.add("_locales/${cleanDefault.substringBefore('_')}/messages.json")
            }
        }
        candidates.add("_locales/id/messages.json")
        candidates.add("_locales/en/messages.json")
        candidates.add("_locales/en_US/messages.json")
        candidates.add("_locales/en_GB/messages.json")

        val messagesJson = candidates.firstNotNullOfOrNull { path ->
            bundledFiles.entries.firstOrNull { (k, _) ->
                k.equals(path, ignoreCase = true) || k.endsWith("/$path", ignoreCase = true)
            }?.value
        } ?: bundledFiles.entries.firstOrNull { (k, _) ->
            k.lowercase(Locale.US).contains("_locales/") && k.endsWith("/messages.json", ignoreCase = true)
        }?.value ?: return emptyMap()

        return try {
            val root = JSONObject(messagesJson)
            val result = HashMap<String, String>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val msg = root.optJSONObject(k)?.optString("message", "").orEmpty().trim()
                if (msg.isNotEmpty()) {
                    result[k.lowercase(Locale.US)] = msg
                }
            }
            result
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun resolveManifestMessage(raw: String, localeMessages: Map<String, String>): String {
        if (raw.isEmpty() || !raw.contains("__MSG_") || localeMessages.isEmpty()) return raw
        return MSG_PLACEHOLDER_REGEX.replace(raw) { match ->
            val key = match.groupValues[1].lowercase(Locale.US)
            localeMessages[key] ?: match.value
        }
    }

    fun parseChromeRgbColorToHex(arr: JSONArray?): String {
        if (arr == null || arr.length() < 3) return ""
        val r = arr.optInt(0, -1)
        val g = arr.optInt(1, -1)
        val b = arr.optInt(2, -1)
        if (r !in 0..255 || g !in 0..255 || b !in 0..255) return ""
        return String.format(Locale.US, "#%02X%02X%02X", r, g, b)
    }

    fun guessImageMimeType(path: String): String {
        val lower = path.lowercase(Locale.US)
        return when {
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".svg") -> "image/svg+xml"
            lower.endsWith(".gif") -> "image/gif"
            lower.endsWith(".ico") -> "image/x-icon"
            else -> "image/png"
        }
    }

    /**
     * Converts a bundled binary image (PNG/JPG/WebP/SVG) into a bounded `data:` URI.
     * For oversized raster images (e.g. 4K Chrome theme wallpapers), attempts to downsample via
     * Android [BitmapFactory] into a lightweight JPEG/PNG so encrypted preferences stay fast.
     */
    fun encodeImageAssetToDataUri(
        path: String,
        bytes: ByteArray,
        maxDataUriBytes: Int,
        maxDimensionPx: Int = 1080
    ): String {
        if (bytes.isEmpty()) return ""
        val mime = guessImageMimeType(path)
        val directB64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val directUri = "data:$mime;base64,$directB64"
        if (directUri.length <= maxDataUriBytes) {
            return directUri
        }
        if (mime == "image/svg+xml") {
            return ""
        }
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return ""
            var sample = 1
            while ((opts.outWidth / sample) > maxDimensionPx || (opts.outHeight / sample) > maxDimensionPx) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return ""
            try {
                val out = ByteArrayOutputStream()
                val format = if (maxDimensionPx <= 128) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                val quality = if (format == Bitmap.CompressFormat.JPEG) 78 else 100
                bmp.compress(format, quality, out)
                val compressed = out.toByteArray()
                val outMime = if (format == Bitmap.CompressFormat.JPEG) "image/jpeg" else "image/png"
                val uri = "data:$outMime;base64," + Base64.encodeToString(compressed, Base64.NO_WRAP)
                if (uri.length <= maxDataUriBytes) uri else ""
            } finally {
                bmp.recycle()
            }
        } catch (_: Throwable) {
            ""
        }
    }

    /**
     * Selects the best extension icon path from `action.default_icon`, `browser_action.default_icon`,
     * or top-level `icons` in `manifest.json`.
     */
    fun extractBestIconPath(manifest: JSONObject): String {
        fun fromIconField(raw: Any?): String {
            return when (raw) {
                is String -> raw.trim()
                is JSONObject -> {
                    val preferredSizes = listOf("128", "96", "64", "48", "32", "24", "16")
                    preferredSizes.firstNotNullOfOrNull { size ->
                        raw.optString(size, "").trim().takeIf { it.isNotEmpty() }
                    } ?: run {
                        val keys = raw.keys()
                        var fallback = ""
                        while (keys.hasNext()) {
                            val v = raw.optString(keys.next(), "").trim()
                            if (v.isNotEmpty()) {
                                fallback = v
                                break
                            }
                        }
                        fallback
                    }
                }
                else -> ""
            }
        }

        val actionIcon = fromIconField(manifest.optJSONObject("action")?.opt("default_icon"))
        if (actionIcon.isNotEmpty()) return actionIcon
        val browserActionIcon = fromIconField(manifest.optJSONObject("browser_action")?.opt("default_icon"))
        if (browserActionIcon.isNotEmpty()) return browserActionIcon
        val pageActionIcon = fromIconField(manifest.optJSONObject("page_action")?.opt("default_icon"))
        if (pageActionIcon.isNotEmpty()) return pageActionIcon
        return fromIconField(manifest.opt("icons"))
    }

    /**
     * Collects sanitized relative local asset paths (`<script src>`, `<link rel="stylesheet" href>`,
     * `<img src>`) referenced by an HTML file inside an extension bundle so ZIP extraction can
     * selectively read only required assets without blowing memory on unrelated files.
     */
    fun extractReferencedAssetPathsFromHtml(htmlPath: String, htmlContent: String): Set<String> {
        val cleanHtmlPath = BrowserExtensionManager.sanitizeZipEntryName(htmlPath) ?: return emptySet()
        val baseDir = cleanHtmlPath.substringBeforeLast('/', "")
        val paths = LinkedHashSet<String>()

        fun addLocalRef(raw: String) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() ||
                trimmed.startsWith("http://", true) ||
                trimmed.startsWith("https://", true) ||
                trimmed.startsWith("//") ||
                trimmed.startsWith("data:", true)
            ) return
            resolveRelativeBundlePath(baseDir, trimmed)?.let { paths.add(it.lowercase(Locale.US)) }
        }

        LINK_CSS_REGEX.findAll(htmlContent).forEach { m ->
            addLocalRef(m.groupValues[1].ifEmpty { m.groupValues[2] })
        }
        SCRIPT_SRC_REGEX.findAll(htmlContent).forEach { m ->
            addLocalRef(m.groupValues[1])
        }
        IMG_SRC_REGEX.findAll(htmlContent).forEach { m ->
            addLocalRef(m.groupValues[2])
        }
        return paths
    }

    /**
     * Builds a self-contained HTML snapshot (for `action.default_popup` or `chrome_url_overrides.newtab`)
     * by inlining local relative CSS, JS, and small image assets from [bundledFiles] / [binaryAssets].
     */
    fun buildSelfContainedPopupHtml(
        popupPath: String,
        bundledFiles: Map<String, String>,
        binaryAssets: Map<String, ByteArray> = emptyMap(),
        maxHtmlBytes: Int = MAX_POPUP_HTML_BYTES
    ): String {
        val cleanPath = BrowserExtensionManager.sanitizeZipEntryName(popupPath) ?: return ""
        val rawHtml = findInBundle(bundledFiles, cleanPath) ?: return ""
        val baseDir = cleanPath.substringBeforeLast('/', "")

        var inlined = LINK_CSS_REGEX.replace(rawHtml) { m ->
            val href = (m.groupValues[1].ifEmpty { m.groupValues[2] }).trim()
            if (href.startsWith("http://", true) || href.startsWith("https://", true) || href.startsWith("//")) {
                ""
            } else {
                val resolved = resolveRelativeBundlePath(baseDir, href)
                val css = resolved?.let { findInBundle(bundledFiles, it) }
                if (css != null) {
                    val cssDir = resolved.substringBeforeLast('/', "")
                    val inlinedCss = inlineCssImageUrls(css, cssDir, binaryAssets)
                    "<style>\n$inlinedCss\n</style>"
                } else ""
            }
        }

        inlined = IMG_SRC_REGEX.replace(inlined) { m ->
            val prefix = m.groupValues[1]
            val src = m.groupValues[2].trim()
            val suffix = m.groupValues[3]
            if (src.startsWith("data:", true) || src.startsWith("http://", true) || src.startsWith("https://", true)) {
                m.value
            } else {
                val resolved = resolveRelativeBundlePath(baseDir, src)
                val imgBytes = resolved?.let { findBinaryInBundle(binaryAssets, it) }
                val dataUri = if (resolved != null && imgBytes != null) {
                    encodeImageAssetToDataUri(resolved, imgBytes, MAX_INLINE_IMG_ASSET_BYTES, maxDimensionPx = 512)
                } else ""
                if (dataUri.isNotEmpty()) "$prefix$dataUri$suffix" else m.value
            }
        }

        val withScripts = SCRIPT_SRC_REGEX.replace(inlined) { m ->
            val src = m.groupValues[1].trim()
            if (src.startsWith("http://", true) || src.startsWith("https://", true) || src.startsWith("//")) {
                ""
            } else {
                val resolved = resolveRelativeBundlePath(baseDir, src)
                val js = resolved?.let { findInBundle(bundledFiles, it) }
                if (js != null) {
                    val safeJs = js.replace("</script", "<\\/script", ignoreCase = true)
                    "<script>\n$safeJs\n</script>"
                } else {
                    ""
                }
            }
        }

        if (withScripts.toByteArray(Charsets.UTF_8).size <= maxHtmlBytes) {
            return withScripts
        }
        // Fallback: keep styled HTML without oversized inline scripts rather than dropping the popup completely.
        return if (inlined.toByteArray(Charsets.UTF_8).size <= maxHtmlBytes) inlined else ""
    }

    private fun inlineCssImageUrls(
        css: String,
        cssDir: String,
        binaryAssets: Map<String, ByteArray>
    ): String {
        if (binaryAssets.isEmpty() || !css.contains("url(", ignoreCase = true)) return css
        return CSS_URL_REGEX.replace(css) { m ->
            val ref = m.groupValues[1].trim()
            if (ref.startsWith("data:", true) || ref.startsWith("http://", true) || ref.startsWith("https://", true)) {
                m.value
            } else {
                val resolved = resolveRelativeBundlePath(cssDir, ref)
                val imgBytes = resolved?.let { findBinaryInBundle(binaryAssets, it) }
                val dataUri = if (resolved != null && imgBytes != null) {
                    encodeImageAssetToDataUri(resolved, imgBytes, MAX_INLINE_IMG_ASSET_BYTES, maxDimensionPx = 512)
                } else ""
                if (dataUri.isNotEmpty()) "url(\"$dataUri\")" else m.value
            }
        }
    }

    private fun resolveRelativeBundlePath(baseDir: String, rawRef: String): String? {
        val cleanRef = rawRef.substringBefore('?').substringBefore('#').trim()
        if (cleanRef.isEmpty()) return null
        val combined = if (cleanRef.startsWith("/") || baseDir.isEmpty()) {
            cleanRef.trimStart('/')
        } else {
            "$baseDir/$cleanRef"
        }
        return BrowserExtensionManager.sanitizeZipEntryName(combined)
    }

    private fun findInBundle(bundledFiles: Map<String, String>, cleanPath: String): String? {
        bundledFiles[cleanPath]?.let { return it }
        return bundledFiles.entries.firstOrNull { (k, _) ->
            k.equals(cleanPath, ignoreCase = true) || k.endsWith("/$cleanPath", ignoreCase = true)
        }?.value
    }

    internal fun findBinaryInBundle(binaryAssets: Map<String, ByteArray>, cleanPath: String): ByteArray? {
        binaryAssets[cleanPath]?.let { return it }
        return binaryAssets.entries.firstOrNull { (k, _) ->
            k.equals(cleanPath, ignoreCase = true) || k.endsWith("/$cleanPath", ignoreCase = true)
        }?.value
    }

    /**
     * Generates an isolated `chrome.*` & `browser.*` WebExtension API shim for content scripts,
     * feature popups, and New Tab override pages. All storage lives inside a closure-private
     * `Object.create(null)` map (never touching host page browser storage) and optionally syncs
     * to a sandboxed native WebMessage bridge (`bridgePortName`) for persistent storage, `tabs`,
     * `scripting`, and real WebView `proxy` routing.
     */
    fun buildWebExtensionApiShim(
        extension: BrowserExtension,
        localeMessages: Map<String, String> = emptyMap(),
        activeTabUrl: String = "",
        activeTabTitle: String = "",
        initialStorageJson: String = "{}",
        bridgePortName: String = ""
    ): String {
        val extId = extension.chromeStoreId.ifBlank { extension.id }
        val manifestObj = JSONObject().apply {
            put("manifest_version", if (extension.manifestVersion > 0) extension.manifestVersion else 3)
            put("name", extension.name)
            put("version", extension.version)
            put("description", extension.description)
            put("permissions", JSONArray(extension.permissions))
        }
        val localeObj = JSONObject()
        localeMessages.entries.take(256).forEach { (k, v) ->
            localeObj.put(k, v)
        }
        val safeStorageJson = try {
            JSONObject(initialStorageJson.ifBlank { "{}" }).toString()
        } catch (_: Exception) {
            "{}"
        }
        val quotedId = JSONObject.quote(extId)
        val quotedTabUrl = JSONObject.quote(activeTabUrl)
        val quotedTabTitle = JSONObject.quote(activeTabTitle)
        val quotedBridgePort = JSONObject.quote(bridgePortName)
        val manifestJson = manifestObj.toString()
        val localeJson = localeObj.toString()

        return """
            var chrome = (function() {
                var __extId = $quotedId;
                var __manifest = $manifestJson;
                var __messages = $localeJson;
                var __activeTabUrl = $quotedTabUrl;
                var __activeTabTitle = $quotedTabTitle;
                var __bridgePortName = $quotedBridgePort;
                var __bridgePort = (__bridgePortName && window[__bridgePortName]) ? window[__bridgePortName] : null;
                if (__bridgePortName && __bridgePort) {
                    try { delete window[__bridgePortName]; } catch (e) {}
                }
                var __msgListeners = [];
                var __proxyChangeListeners = [];
                var __actionClickListeners = [];
                var __pendingProxyState = { levelOfControl: 'controllable_by_this_extension', value: { mode: 'system' } };
                function __postNative(cmd, payload) {
                    if (!__bridgePort) return false;
                    try {
                        __bridgePort.postMessage(JSON.stringify({ cmd: cmd, extId: __extId, payload: payload || {} }));
                        return true;
                    } catch (e) { return false; }
                }
                function createStorageArea(initialSeed, persistToNative) {
                    var __areaStore = Object.create(null);
                    try {
                        if (initialSeed && typeof initialSeed === 'object') {
                            Object.keys(initialSeed).forEach(function(k) { __areaStore[k] = initialSeed[k]; });
                        }
                    } catch (e) {}
                    var __changeListeners = [];
                    function __flushStorage() {
                        if (!persistToNative) return;
                        try {
                            var snap = {};
                            Object.keys(__areaStore).forEach(function(k) { snap[k] = __areaStore[k]; });
                            __postNative('storage_save', { data: JSON.stringify(snap) });
                        } catch (e) {}
                    }
                    function getImpl(keys, cb) {
                        var res = {};
                        try {
                            if (keys === null || keys === undefined) {
                                Object.keys(__areaStore).forEach(function(k) { res[k] = __areaStore[k]; });
                            } else if (typeof keys === 'string') {
                                if (Object.prototype.hasOwnProperty.call(__areaStore, keys)) res[keys] = __areaStore[keys];
                            } else if (Array.isArray(keys)) {
                                keys.forEach(function(k) {
                                    if (Object.prototype.hasOwnProperty.call(__areaStore, k)) res[k] = __areaStore[k];
                                });
                            } else if (typeof keys === 'object') {
                                Object.keys(keys).forEach(function(k) {
                                    res[k] = Object.prototype.hasOwnProperty.call(__areaStore, k) ? __areaStore[k] : keys[k];
                                });
                            }
                        } catch (e) {}
                        if (typeof cb === 'function') { try { cb(res); } catch (e) {} return; }
                        return Promise.resolve(res);
                    }
                    function setImpl(items, cb) {
                        var changes = {};
                        try {
                            if (items && typeof items === 'object') {
                                Object.keys(items).forEach(function(k) {
                                    var oldVal = __areaStore[k];
                                    __areaStore[k] = items[k];
                                    changes[k] = { oldValue: oldVal, newValue: items[k] };
                                });
                            }
                        } catch (e) {}
                        __flushStorage();
                        __changeListeners.forEach(function(fn) { try { fn(changes, 'local'); } catch (e) {} });
                        if (typeof cb === 'function') { try { cb(); } catch (e) {} return; }
                        return Promise.resolve();
                    }
                    function removeImpl(keys, cb) {
                        var list = Array.isArray(keys) ? keys : [keys];
                        list.forEach(function(k) { delete __areaStore[String(k)]; });
                        __flushStorage();
                        if (typeof cb === 'function') { try { cb(); } catch (e) {} return; }
                        return Promise.resolve();
                    }
                    function clearImpl(cb) {
                        Object.keys(__areaStore).forEach(function(k) { delete __areaStore[k]; });
                        __flushStorage();
                        if (typeof cb === 'function') { try { cb(); } catch (e) {} return; }
                        return Promise.resolve();
                    }
                    return {
                        get: getImpl,
                        set: setImpl,
                        remove: removeImpl,
                        clear: clearImpl,
                        onChanged: {
                            addListener: function(fn) { if (typeof fn === 'function') __changeListeners.push(fn); },
                            removeListener: function(fn) { __changeListeners = __changeListeners.filter(function(x) { return x !== fn; }); }
                        }
                    };
                }
                var __localArea = createStorageArea($safeStorageJson, true);
                var __syncArea = createStorageArea($safeStorageJson, true);
                var __actionApi = {
                    setBadgeText: function(_d, cb) { if (typeof cb === 'function') try { cb(); } catch (e) {} return Promise.resolve(); },
                    setBadgeBackgroundColor: function(_d, cb) { if (typeof cb === 'function') try { cb(); } catch (e) {} return Promise.resolve(); },
                    setTitle: function(_d, cb) { if (typeof cb === 'function') try { cb(); } catch (e) {} return Promise.resolve(); },
                    setIcon: function(_d, cb) { if (typeof cb === 'function') try { cb(); } catch (e) {} return Promise.resolve(); },
                    onClicked: {
                        addListener: function(fn) { if (typeof fn === 'function') __actionClickListeners.push(fn); },
                        removeListener: function(fn) { __actionClickListeners = __actionClickListeners.filter(function(x) { return x !== fn; }); }
                    }
                };
                function __noopEvent() {
                    return { addListener: function() {}, removeListener: function() {}, hasListener: function() { return false; } };
                }
                return {
                    runtime: {
                        id: __extId,
                        lastError: null,
                        getManifest: function() { return __manifest; },
                        getURL: function(path) {
                            var clean = String(path || '').replace(/^\/+/, '');
                            return 'chrome-extension://' + __extId + '/' + clean;
                        },
                        sendMessage: function(message, cb) {
                            var handled = false;
                            var respValue;
                            __msgListeners.forEach(function(fn) {
                                try {
                                    fn(message, { id: __extId, url: __activeTabUrl || (window.location ? window.location.href : '') }, function(r) {
                                        handled = true;
                                        respValue = r;
                                        if (typeof cb === 'function') { try { cb(r); } catch (e) {} }
                                    });
                                } catch (e) {}
                            });
                            if (!handled) {
                                __postNative('runtime_message', { message: message });
                            }
                            if (typeof cb === 'function') {
                                if (!handled) { try { cb(undefined); } catch (e) {} }
                                return;
                            }
                            return Promise.resolve(respValue);
                        },
                        onMessage: {
                            addListener: function(fn) { if (typeof fn === 'function') __msgListeners.push(fn); },
                            removeListener: function(fn) { __msgListeners = __msgListeners.filter(function(x) { return x !== fn; }); }
                        },
                        onInstalled: __noopEvent(),
                        onStartup: __noopEvent(),
                        connect: function() {
                            return { name: '', postMessage: function() {}, disconnect: function() {}, onMessage: __noopEvent(), onDisconnect: __noopEvent() };
                        }
                    },
                    storage: {
                        local: __localArea,
                        sync: __syncArea,
                        session: __localArea,
                        onChanged: __localArea.onChanged
                    },
                    i18n: {
                        getMessage: function(key, subs) {
                            var lk = String(key || '').toLowerCase();
                            var msg = Object.prototype.hasOwnProperty.call(__messages, lk) ? __messages[lk] : '';
                            if (msg && subs !== undefined && subs !== null) {
                                var arr = Array.isArray(subs) ? subs : [subs];
                                arr.forEach(function(s, idx) {
                                    msg = msg.replace('$' + (idx + 1), String(s));
                                });
                            }
                            return msg;
                        },
                        getUILanguage: function() {
                            return (navigator && navigator.language) ? navigator.language : 'en';
                        }
                    },
                    tabs: {
                        query: function(_q, cb) {
                            var tabUrl = __activeTabUrl || ((window.location && window.location.href) ? window.location.href : '');
                            var tabTitle = __activeTabTitle || ((document && document.title) ? document.title : '');
                            var tabs = [{
                                id: 1,
                                active: true,
                                currentWindow: true,
                                url: tabUrl,
                                title: tabTitle
                            }];
                            if (typeof cb === 'function') { try { cb(tabs); } catch (e) {} return; }
                            return Promise.resolve(tabs);
                        },
                        create: function(props, cb) {
                            var targetUrl = (props && props.url) ? String(props.url) : '';
                            if (targetUrl) __postNative('tabs_create', { url: targetUrl });
                            var created = { id: 2, active: true, url: targetUrl };
                            if (typeof cb === 'function') { try { cb(created); } catch (e) {} return; }
                            return Promise.resolve(created);
                        },
                        update: function(tabIdOrProps, maybeProps, cb) {
                            var props = (typeof tabIdOrProps === 'object') ? tabIdOrProps : (maybeProps || {});
                            var callback = (typeof maybeProps === 'function') ? maybeProps : cb;
                            var targetUrl = (props && props.url) ? String(props.url) : '';
                            if (targetUrl) __postNative('tabs_update', { url: targetUrl });
                            var updated = { id: 1, active: true, url: targetUrl };
                            if (typeof callback === 'function') { try { callback(updated); } catch (e) {} return; }
                            return Promise.resolve(updated);
                        },
                        reload: function(_tabId, cb) {
                            __postNative('tabs_reload', {});
                            if (typeof cb === 'function') { try { cb(); } catch (e) {} return; }
                            return Promise.resolve();
                        },
                        sendMessage: function(_tabId, message, cb) {
                            __postNative('tabs_send_message', { message: message });
                            if (typeof cb === 'function') { try { cb(undefined); } catch (e) {} return; }
                            return Promise.resolve(undefined);
                        },
                        insertCSS: function(tabIdOrDetails, maybeDetails, cb) {
                            var details = (typeof tabIdOrDetails === 'object') ? tabIdOrDetails : (maybeDetails || {});
                            var callback = (typeof maybeDetails === 'function') ? maybeDetails : cb;
                            if (details && details.code) __postNative('insert_css', { css: String(details.code) });
                            if (typeof callback === 'function') { try { callback(); } catch (e) {} return; }
                            return Promise.resolve();
                        },
                        onUpdated: __noopEvent(),
                        onActivated: __noopEvent()
                    },
                    scripting: {
                        executeScript: function(injection, cb) {
                            var code = '';
                            if (injection && typeof injection.func === 'function') {
                                var argsJson = JSON.stringify(Array.isArray(injection.args) ? injection.args : []);
                                code = '(' + injection.func.toString() + ').apply(null, ' + argsJson + ');';
                            }
                            if (code) __postNative('execute_script', { code: code });
                            if (typeof cb === 'function') { try { cb([]); } catch (e) {} return; }
                            return Promise.resolve([]);
                        },
                        insertCSS: function(injection, cb) {
                            if (injection && injection.css) __postNative('insert_css', { css: String(injection.css) });
                            if (typeof cb === 'function') { try { cb(); } catch (e) {} return; }
                            return Promise.resolve();
                        }
                    },
                    proxy: {
                        settings: {
                            set: function(details, cb) {
                                __pendingProxyState = { levelOfControl: 'controlled_by_this_extension', value: (details && details.value) ? details.value : details };
                                __postNative('proxy_set', details || {});
                                __proxyChangeListeners.forEach(function(fn) { try { fn(__pendingProxyState); } catch (e) {} });
                                if (typeof cb === 'function') { try { cb(); } catch (e) {} return; }
                                return Promise.resolve();
                            },
                            get: function(_details, cb) {
                                if (typeof cb === 'function') { try { cb(__pendingProxyState); } catch (e) {} return; }
                                return Promise.resolve(__pendingProxyState);
                            },
                            clear: function(_details, cb) {
                                __pendingProxyState = { levelOfControl: 'controllable_by_this_extension', value: { mode: 'system' } };
                                __postNative('proxy_clear', {});
                                __proxyChangeListeners.forEach(function(fn) { try { fn(__pendingProxyState); } catch (e) {} });
                                if (typeof cb === 'function') { try { cb(); } catch (e) {} return; }
                                return Promise.resolve();
                            },
                            onChange: {
                                addListener: function(fn) { if (typeof fn === 'function') __proxyChangeListeners.push(fn); },
                                removeListener: function(fn) { __proxyChangeListeners = __proxyChangeListeners.filter(function(x) { return x !== fn; }); }
                            }
                        },
                        onProxyError: __noopEvent()
                    },
                    action: __actionApi,
                    browserAction: __actionApi,
                    pageAction: __actionApi,
                    permissions: {
                        contains: function(_p, cb) {
                            if (typeof cb === 'function') { try { cb(true); } catch (e) {} return; }
                            return Promise.resolve(true);
                        },
                        request: function(_p, cb) {
                            if (typeof cb === 'function') { try { cb(true); } catch (e) {} return; }
                            return Promise.resolve(true);
                        }
                    },
                    alarms: {
                        create: function() {},
                        clear: function(_n, cb) { if (typeof cb === 'function') try { cb(true); } catch (e) {} return Promise.resolve(true); },
                        onAlarm: __noopEvent()
                    },
                    webRequest: {
                        onBeforeRequest: __noopEvent(),
                        onBeforeSendHeaders: __noopEvent(),
                        onHeadersReceived: __noopEvent(),
                        onAuthRequired: __noopEvent()
                    }
                };
            })();
            var browser = chrome;
        """.trimIndent()
    }
}
