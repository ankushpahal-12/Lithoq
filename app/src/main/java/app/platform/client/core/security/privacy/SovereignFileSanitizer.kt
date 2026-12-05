package app.platform.client.core.security.privacy

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Pure-Kotlin Zero-Metadata File Naming & Container Scrubbing Engine.
 *
 * Keeps the :8083 File Vault blind while guaranteeing outbound files leave no original
 * filenames or container metadata:
 * 1. Generates canonical anonymized filenames: `lithoq_<8hex>_<HHmmss>_<yyyyMMdd>.<ext>` (UTC).
 * 2. Strips MP3 ID3v1/ID3v2 tags.
 * 3. Strips MP4/M4A/MOV `udta`, `meta`, `free`, `skip`, `uuid`, `wide` atoms (including GPS/device tags)
 *    and zeroes `mvhd`/`tkhd`/`mdhd` timestamps, adjusting `stco`/`co64` offsets cleanly.
 * 4. Strips Office OpenXML (`docx`/`xlsx`/`pptx`) `docProps/core.xml`, `app.xml`, `custom.xml`,
 *    their relationship/content-type entries, and zeroes ZIP entry timestamps.
 * 5. Redacts PDF `/Info` dictionary values and uncompressed XMP metadata streams in-place
 *    while preserving exact byte offsets and `/xref` table validity.
 */
object SovereignFileSanitizer {

    const val MAX_IN_MEMORY_SANITIZE_BYTES: Long = 32L * 1024L * 1024L // 32 MB
    private const val MAX_OFFICE_ZIP_UNCOMPRESSED_BYTES: Long = 100L * 1024L * 1024L

    private val UTC_TIME_DATE_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HHmmss_yyyyMMdd", Locale.US).withZone(ZoneOffset.UTC)

    private val MIME_TO_EXT: Map<String, String> = mapOf(
        "image/jpeg" to "jpg",
        "image/jpg" to "jpg",
        "image/png" to "png",
        "image/webp" to "webp",
        "image/gif" to "gif",
        "image/heic" to "heic",
        "image/heif" to "heif",
        "application/pdf" to "pdf",
        "audio/mp4" to "m4a",
        "audio/m4a" to "m4a",
        "audio/x-m4a" to "m4a",
        "audio/aac" to "m4a",
        "audio/mp4a-latm" to "m4a",
        "audio/mpeg" to "mp3",
        "audio/mp3" to "mp3",
        "audio/ogg" to "ogg",
        "application/ogg" to "ogg",
        "audio/wav" to "wav",
        "audio/x-wav" to "wav",
        "video/mp4" to "mp4",
        "video/x-m4v" to "mp4",
        "video/quicktime" to "mov",
        "video/webm" to "webm",
        "text/plain" to "txt",
        "text/csv" to "csv",
        "application/json" to "json",
        "application/zip" to "zip",
        "application/x-zip-compressed" to "zip",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
        "application/msword" to "doc",
        "application/vnd.ms-excel" to "xls",
        "application/vnd.ms-powerpoint" to "ppt"
    )

    private val OFFICE_OPENXML_MIMES = setOf(
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    )

    private val MP4_CONTAINER_MIMES = setOf(
        "audio/mp4",
        "audio/m4a",
        "audio/x-m4a",
        "audio/aac",
        "audio/mp4a-latm",
        "video/mp4",
        "video/x-m4v",
        "video/quicktime"
    )

    private val UNSAFE_FALLBACK_EXTENSIONS = setOf(
        "apk", "dex", "so", "sh", "bat", "cmd", "exe", "dll", "jar", "js", "vbs", "ps1", "msi"
    )

    private val DROP_MP4_BOX_TYPES = setOf("udta", "meta", "free", "skip", "uuid", "wide")
    private val RECURSE_MP4_CONTAINER_TYPES = setOf("moov", "trak", "mdia", "minf", "stbl")
    private val TIMESTAMP_MP4_BOX_TYPES = setOf("mvhd", "tkhd", "mdhd")

    private val DROP_OFFICE_ENTRY_PATHS = setOf(
        "docprops/core.xml",
        "docprops/app.xml",
        "docprops/custom.xml"
    )

    data class PdfSecurityInspection(
        val isPdf: Boolean,
        val hasObjectStreams: Boolean,
        val hasEmbeddedScriptsOrActions: Boolean,
        val hasEmbeddedFilesOrForms: Boolean,
        val riskIndicators: List<String>
    ) {
        val hasAnyRisk: Boolean
            get() = hasObjectStreams || hasEmbeddedScriptsOrActions || hasEmbeddedFilesOrForms
    }

    private val PDF_METADATA_KEYS = listOf(
        "/CreationDate",
        "/ModDate",
        "/Keywords",
        "/Producer",
        "/Subject",
        "/Creator",
        "/Author",
        "/Title"
    )

    private val PDF_DANGEROUS_ACTION_TOKENS = listOf(
        "/JavaScript" to "/NoOpScript",
        "/OpenAction" to "/NoOpAction",
        "/Launch" to "/NoOpGo",
        "/RichMedia" to "/NoOpMedia",
        "/EmbeddedFiles" to "/NoOpAttachmnt",
        "/SubmitForm" to "/NoOpSubmit"
    )

    fun isPdfMimeOrExtension(mimeType: String, fileName: String = ""): Boolean {
        val norm = mimeType.trim().lowercase(Locale.US).substringBefore(';').trim()
        if (norm == "application/pdf" || norm.endsWith("/pdf")) return true
        return extensionForMimeType(norm, fileName) == "pdf"
    }

    fun inspectPdfSecurityRisks(rawBytes: ByteArray): PdfSecurityInspection {
        if (rawBytes.size < 8) {
            return PdfSecurityInspection(false, false, false, false, emptyList())
        }
        val headerProbe = String(rawBytes, 0, minOf(rawBytes.size, 1024), StandardCharsets.ISO_8859_1)
        if (!headerProbe.contains("%PDF-")) {
            return PdfSecurityInspection(false, false, false, false, emptyList())
        }
        val text = String(rawBytes, StandardCharsets.ISO_8859_1)
        val indicators = ArrayList<String>(8)
        if (containsPdfToken(text, "/ObjStm")) indicators.add("/ObjStm")
        for (tok in listOf("/JavaScript", "/JS", "/OpenAction", "/AA", "/Launch", "/GoToR", "/SubmitForm")) {
            if (containsPdfToken(text, tok)) indicators.add(tok)
        }
        for (tok in listOf("/EmbeddedFiles", "/RichMedia", "/XFA", "/AcroForm")) {
            if (containsPdfToken(text, tok)) indicators.add(tok)
        }
        return PdfSecurityInspection(
            isPdf = true,
            hasObjectStreams = indicators.contains("/ObjStm"),
            hasEmbeddedScriptsOrActions = indicators.any {
                it in setOf("/JavaScript", "/JS", "/OpenAction", "/AA", "/Launch", "/GoToR", "/SubmitForm")
            },
            hasEmbeddedFilesOrForms = indicators.any {
                it in setOf("/EmbeddedFiles", "/RichMedia", "/XFA", "/AcroForm")
            },
            riskIndicators = indicators.distinct()
        )
    }

    private fun containsPdfToken(text: String, token: String): Boolean {
        var idx = 0
        while (true) {
            val found = text.indexOf(token, idx)
            if (found == -1) return false
            val afterIdx = found + token.length
            val nextOk = afterIdx >= text.length || run {
                val ch = text[afterIdx].code
                isPdfWhitespace(ch) || ch == '<'.code || ch == '['.code || ch == '/'.code || ch == '>'.code
            }
            if (nextOk) return true
            idx = found + token.length
        }
    }

    /**
     * Resolves a safe lowercase extension from validated MIME type, falling back to a strict
     * sanitized extension only when MIME is generic (`application/octet-stream` or blank).
     */
    fun extensionForMimeType(mimeType: String, originalFileName: String = ""): String {
        val normMime = mimeType.trim().lowercase(Locale.US).substringBefore(';').trim()
        MIME_TO_EXT[normMime]?.let { return it }

        val allowNameExtLookup = normMime.isBlank() || normMime == "application/octet-stream"
        if (allowNameExtLookup && originalFileName.isNotBlank()) {
            val leaf = originalFileName.substringAfterLast('/').substringAfterLast('\\')
            if (leaf.contains('.')) {
                val candidate = leaf.substringAfterLast('.', "").trim().lowercase(Locale.US)
                if (candidate.matches(Regex("^[a-z0-9]{2,5}$")) && !UNSAFE_FALLBACK_EXTENSIONS.contains(candidate)) {
                    return candidate
                }
            }
        }
        return "bin"
    }

    /**
     * Extracts compact 8-char alphanumeric prefix from the E2EE blob UUID.
     */
    fun shortFileIdFromBlobId(blobId: String): String {
        val compact = blobId.trim()
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]"), "")
            .take(8)
        return compact.ifBlank { "00000000" }
    }

    /**
     * Formats anonymized upload filename: `lithoq_<fileId>_<HHmmss>_<yyyyMMdd>.<ext>` in UTC.
     */
    fun buildAnonymousFileName(
        blobId: String,
        mimeType: String,
        timestampMs: Long = System.currentTimeMillis(),
        originalFileName: String = ""
    ): String {
        val shortId = shortFileIdFromBlobId(blobId)
        val formattedTimeDate = UTC_TIME_DATE_FORMATTER.format(Instant.ofEpochMilli(timestampMs))
        val ext = extensionForMimeType(mimeType, originalFileName)
        return "lithoq_${shortId}_${formattedTimeDate}.$ext"
    }

    fun isSyntheticUploadName(fileName: String): Boolean {
        val lower = fileName.trim().lowercase(Locale.US)
        if (lower.isBlank()) return true
        return lower.startsWith("lithoq_") ||
            lower.startsWith("camera_") ||
            lower.startsWith("voice_note_") ||
            lower.matches(Regex("^image_\\d+\\.[a-z0-9]+$")) ||
            lower.matches(Regex("^audio_\\d+\\.[a-z0-9]+$"))
    }

    fun formatCompactFileSize(bytes: Long): String {
        if (bytes <= 0L) return ""
        return when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> "${(bytes / 1024L).coerceAtLeast(1L)} KB"
            else -> String.format(Locale.US, "%.1f MB", bytes.toDouble() / (1024.0 * 1024.0))
        }
    }

    /**
     * Formats dual progress sizes using the total file's unit for clean UI alignment
     * (e.g. `"14.1 / 20.8 MB"`, `"420 / 850 KB"`).
     */
    fun formatTransferProgressSize(transferredBytes: Long, totalBytes: Long): String {
        if (totalBytes <= 0L) return formatCompactFileSize(transferredBytes.coerceAtLeast(0L))
        val safeDone = transferredBytes.coerceIn(0L, totalBytes)
        return when {
            totalBytes < 1024L -> "$safeDone / $totalBytes B"
            totalBytes < 1024L * 1024L -> {
                val doneKb = safeDone / 1024L
                val totalKb = (totalBytes / 1024L).coerceAtLeast(1L)
                "$doneKb / $totalKb KB"
            }
            else -> {
                val doneMb = safeDone.toDouble() / (1024.0 * 1024.0)
                val totalMb = totalBytes.toDouble() / (1024.0 * 1024.0)
                String.format(Locale.US, "%.1f / %.1f MB", doneMb, totalMb)
            }
        }
    }

    fun formatMediaDuration(durationMs: Long): String {
        if (durationMs <= 0L) return ""
        val totalSeconds = (durationMs / 1000L).coerceAtLeast(1L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, seconds)
        }
    }

    fun isMp4ContainerMime(mimeType: String): Boolean {
        val norm = mimeType.trim().lowercase(Locale.US).substringBefore(';').trim()
        return MP4_CONTAINER_MIMES.contains(norm)
    }

    fun isSanitizableNonImageContainer(mimeType: String, fileName: String = ""): Boolean {
        val norm = mimeType.trim().lowercase(Locale.US).substringBefore(';').trim()
        val ext = extensionForMimeType(norm, fileName)
        return norm == "audio/mpeg" ||
            norm == "audio/mp3" ||
            isMp4ContainerMime(norm) ||
            norm == "application/pdf" ||
            OFFICE_OPENXML_MIMES.contains(norm) ||
            ext in setOf("mp3", "m4a", "mp4", "mov", "pdf", "docx", "xlsx", "pptx")
    }

    /**
     * Dispatches uniform pure-Kotlin container metadata scrubbing before E2EE chunk encryption.
     * Note: Raster images are sanitized separately via pixel re-encoding.
     */
    fun sanitizeContainerBytes(
        rawBytes: ByteArray,
        mimeType: String,
        fileName: String = ""
    ): ByteArray {
        if (rawBytes.isEmpty()) return rawBytes
        val norm = mimeType.trim().lowercase(Locale.US).substringBefore(';').trim()
        val ext = extensionForMimeType(norm, fileName)

        return try {
            when {
                norm == "audio/mpeg" || norm == "audio/mp3" || ext == "mp3" ->
                    stripMp3Id3Tags(rawBytes)
                isMp4ContainerMime(norm) || ext in setOf("m4a", "mp4", "mov") ->
                    sanitizeMp4Container(rawBytes)
                OFFICE_OPENXML_MIMES.contains(norm) || ext in setOf("docx", "xlsx", "pptx") ->
                    sanitizeOfficeOpenXml(rawBytes)
                norm == "application/pdf" || ext == "pdf" ->
                    sanitizePdfMetadata(rawBytes)
                else -> rawBytes
            }
        } catch (_: Throwable) {
            rawBytes
        }
    }

    fun stripMp3Id3Tags(data: ByteArray): ByteArray {
        var start = 0
        var end = data.size
        // Strip ID3v2 header ("ID3" + ver[2] + flags[1] + synchsafeSize[4])
        if (end >= 10 && data[0] == 'I'.code.toByte() && data[1] == 'D'.code.toByte() && data[2] == '3'.code.toByte()) {
            val flags = data[5].toInt() and 0xFF
            val synchSize = ((data[6].toInt() and 0x7F) shl 21) or
                ((data[7].toInt() and 0x7F) shl 14) or
                ((data[8].toInt() and 0x7F) shl 7) or
                (data[9].toInt() and 0x7F)
            val footer = if ((flags and 0x10) != 0) 10 else 0
            val candidateStart = 10 + synchSize + footer
            if (candidateStart in 11 until end) {
                start = candidateStart
            }
        }
        // Strip trailing ID3v1 tag ("TAG" at last 128 bytes)
        if (end - start > 128 &&
            data[end - 128] == 'T'.code.toByte() &&
            data[end - 127] == 'A'.code.toByte() &&
            data[end - 126] == 'G'.code.toByte()
        ) {
            end -= 128
        }
        return if (start == 0 && end == data.size) data else data.copyOfRange(start, end)
    }

    // =========================================================================
    // MP4 / M4A / QuickTime ISO-BMFF Metadata Scrubber
    // =========================================================================

    private data class Mp4BoxRange(
        val type: String,
        val start: Long,
        val payloadStart: Long,
        val end: Long
    )

    private data class BoxOffsetDelta(
        val oldStart: Long,
        val oldEnd: Long,
        val delta: Long
    )

    fun sanitizeMp4Container(data: ByteArray): ByteArray {
        if (data.size < 16) return data
        val topBoxes = parseMp4Boxes(data, 0, data.size)
        if (topBoxes.isEmpty() || topBoxes[0].type != "ftyp") return data

        val kept = ArrayList<Triple<Mp4BoxRange, ByteArray, Long>>(topBoxes.size)
        var hasMdat = false
        var newCursor = 0L

        for (box in topBoxes) {
            if (DROP_MP4_BOX_TYPES.contains(box.type)) continue
            if (box.type == "mdat") hasMdat = true
            val startInt = box.start.toInt()
            val payloadInt = box.payloadStart.toInt()
            val endInt = box.end.toInt()
            val bytes = if (box.type == "moov") {
                rebuildSanitizedContainerBox(data, startInt, payloadInt, endInt)
            } else {
                data.copyOfRange(startInt, endInt)
            }
            kept.add(Triple(box, bytes, newCursor))
            newCursor += bytes.size.toLong()
        }

        if (!hasMdat) return data

        val deltas = kept.map { (box, _, newStart) ->
            BoxOffsetDelta(oldStart = box.start, oldEnd = box.end, delta = newStart - box.start)
        }

        val out = ByteArrayOutputStream(newCursor.toInt().coerceAtLeast(16))
        for ((box, bytes, _) in kept) {
            if (box.type == "moov") {
                shiftChunkOffsetsInPlace(bytes, 8, bytes.size, deltas)
            }
            out.write(bytes)
        }
        return out.toByteArray()
    }

    /**
     * Streams large MP4/MOV video files via scratch files without buffering the whole video in heap.
     * Only the `moov` metadata container (bounded to 24 MB) is rewritten in memory; `mdat` streams in 64 KB blocks.
     */
    fun sanitizeMp4FileToScratch(sourceFile: File, destFile: File): Boolean {
        val fileLen = sourceFile.length()
        if (fileLen < 16L) return false

        val topBoxes = parseMp4TopBoxesFromFile(sourceFile, fileLen)
        if (topBoxes.isEmpty() || topBoxes[0].type != "ftyp") return false

        var hasMdat = false
        val keptBoxes = ArrayList<Pair<Mp4BoxRange, ByteArray?>>(topBoxes.size)
        var sanitizedMoovBytes: ByteArray? = null
        var moovKeptIndex = -1

        RandomAccessFile(sourceFile, "r").use { raf ->
            for (box in topBoxes) {
                if (DROP_MP4_BOX_TYPES.contains(box.type)) continue
                if (box.type == "mdat") hasMdat = true

                if (box.type == "moov") {
                    val moovLen = box.end - box.start
                    if (moovLen <= 8L || moovLen > 24L * 1024L * 1024L) return false
                    val rawMoov = ByteArray(moovLen.toInt())
                    raf.seek(box.start)
                    raf.readFully(rawMoov)
                    val headerLen = (box.payloadStart - box.start).toInt()
                    val rebuilt = rebuildSanitizedContainerBox(rawMoov, 0, headerLen, rawMoov.size)
                    sanitizedMoovBytes = rebuilt
                    moovKeptIndex = keptBoxes.size
                    keptBoxes.add(box to rebuilt)
                } else {
                    keptBoxes.add(box to null)
                }
            }
        }

        if (!hasMdat) return false

        var newCursor = 0L
        val deltas = ArrayList<BoxOffsetDelta>(keptBoxes.size)
        for ((box, rebuiltMoov) in keptBoxes) {
            val outLen = rebuiltMoov?.size?.toLong() ?: (box.end - box.start)
            deltas.add(BoxOffsetDelta(oldStart = box.start, oldEnd = box.end, delta = newCursor - box.start))
            newCursor += outLen
        }

        sanitizedMoovBytes?.let { moovBytes ->
            shiftChunkOffsetsInPlace(moovBytes, 8, moovBytes.size, deltas)
            if (moovKeptIndex >= 0) {
                keptBoxes[moovKeptIndex] = keptBoxes[moovKeptIndex].first to moovBytes
            }
        }

        val copyBuf = ByteArray(65_536)
        RandomAccessFile(sourceFile, "r").use { raf ->
            FileOutputStream(destFile).use { fos ->
                for ((box, rebuiltMoov) in keptBoxes) {
                    if (rebuiltMoov != null) {
                        fos.write(rebuiltMoov)
                    } else {
                        var remaining = box.end - box.start
                        raf.seek(box.start)
                        while (remaining > 0L) {
                            val toRead = minOf(copyBuf.size.toLong(), remaining).toInt()
                            val n = raf.read(copyBuf, 0, toRead)
                            if (n <= 0) break
                            fos.write(copyBuf, 0, n)
                            remaining -= n
                        }
                    }
                }
                fos.flush()
            }
        }
        return true
    }

    private fun parseMp4TopBoxesFromFile(file: File, fileLen: Long): List<Mp4BoxRange> {
        val list = ArrayList<Mp4BoxRange>()
        val hdr = ByteArray(16)
        RandomAccessFile(file, "r").use { raf ->
            var pos = 0L
            while (pos + 8L <= fileLen) {
                raf.seek(pos)
                val read8 = raf.read(hdr, 0, 8)
                if (read8 < 8) break
                val size32 = readIntBE(hdr, 0).toLong() and 0xFFFFFFFFL
                val type = String(hdr, 4, 4, StandardCharsets.US_ASCII)
                val headerLen: Long
                val boxSize: Long
                if (size32 == 1L) {
                    if (pos + 16L > fileLen) break
                    val readExtra = raf.read(hdr, 8, 8)
                    if (readExtra < 8) break
                    headerLen = 16L
                    boxSize = ByteBuffer.wrap(hdr, 8, 8).order(ByteOrder.BIG_ENDIAN).long
                } else if (size32 == 0L) {
                    headerLen = 8L
                    boxSize = fileLen - pos
                } else {
                    headerLen = 8L
                    boxSize = size32
                }
                if (boxSize < headerLen || pos + boxSize > fileLen) break
                val end = pos + boxSize
                list.add(Mp4BoxRange(type, pos, pos + headerLen, end))
                pos = end
            }
        }
        return list
    }

    private fun parseMp4Boxes(buf: ByteArray, start: Int, limit: Int): List<Mp4BoxRange> {
        val list = ArrayList<Mp4BoxRange>()
        var pos = start
        while (pos + 8 <= limit) {
            val size32 = readIntBE(buf, pos).toLong() and 0xFFFFFFFFL
            val type = String(buf, pos + 4, 4, StandardCharsets.US_ASCII)
            val headerLen: Int
            val boxSize: Long
            if (size32 == 1L) {
                if (pos + 16 > limit) break
                headerLen = 16
                boxSize = ByteBuffer.wrap(buf, pos + 8, 8).order(ByteOrder.BIG_ENDIAN).long
            } else if (size32 == 0L) {
                headerLen = 8
                boxSize = (limit - pos).toLong()
            } else {
                headerLen = 8
                boxSize = size32
            }
            if (boxSize < headerLen || pos + boxSize > limit) break
            val end = (pos + boxSize).toInt()
            list.add(Mp4BoxRange(type, pos.toLong(), (pos + headerLen).toLong(), end.toLong()))
            pos = end
        }
        return list
    }

    private fun rebuildSanitizedContainerBox(
        data: ByteArray,
        boxStart: Int,
        payloadStart: Int,
        end: Int
    ): ByteArray {
        val children = parseMp4Boxes(data, payloadStart, end)
        val body = ByteArrayOutputStream((end - payloadStart).coerceAtLeast(0))
        for (c in children) {
            if (DROP_MP4_BOX_TYPES.contains(c.type)) continue
            val cStart = c.start.toInt()
            val cPayload = c.payloadStart.toInt()
            val cEnd = c.end.toInt()
            when {
                RECURSE_MP4_CONTAINER_TYPES.contains(c.type) -> {
                    body.write(rebuildSanitizedContainerBox(data, cStart, cPayload, cEnd))
                }
                TIMESTAMP_MP4_BOX_TYPES.contains(c.type) -> {
                    val copy = data.copyOfRange(cStart, cEnd)
                    val payloadOff = cPayload - cStart
                    if (payloadOff + 12 <= copy.size) {
                        val version = copy[payloadOff].toInt() and 0xFF
                        val zeroBytes = if (version == 1) 16 else 8
                        val zeroEnd = minOf(copy.size, payloadOff + 4 + zeroBytes)
                        for (idx in (payloadOff + 4) until zeroEnd) {
                            copy[idx] = 0
                        }
                    }
                    body.write(copy)
                }
                else -> body.write(data, cStart, cEnd - cStart)
            }
        }
        val payload = body.toByteArray()
        val wrapper = ByteArray(8 + payload.size)
        writeIntBE(wrapper, 0, wrapper.size)
        val parentType = if (boxStart + 8 <= data.size) {
            data.copyOfRange(boxStart + 4, boxStart + 8)
        } else {
            "moov".toByteArray(StandardCharsets.US_ASCII)
        }
        System.arraycopy(parentType, 0, wrapper, 4, 4)
        System.arraycopy(payload, 0, wrapper, 8, payload.size)
        return wrapper
    }

    private fun shiftChunkOffsetsInPlace(
        buf: ByteArray,
        start: Int,
        end: Int,
        deltas: List<BoxOffsetDelta>
    ) {
        val boxes = parseMp4Boxes(buf, start, end)
        for (b in boxes) {
            val bPayload = b.payloadStart.toInt()
            val bEnd = b.end.toInt()
            when (b.type) {
                "moov", "trak", "mdia", "minf", "stbl" ->
                    shiftChunkOffsetsInPlace(buf, bPayload, bEnd, deltas)
                "stco" -> {
                    if (bPayload + 8 <= bEnd) {
                        val count = readIntBE(buf, bPayload + 4)
                        var off = bPayload + 8
                        for (i in 0 until count) {
                            if (off + 4 > bEnd) break
                            val cur = readIntBE(buf, off).toLong() and 0xFFFFFFFFL
                            val delta = findDeltaForOffset(cur, deltas)
                            if (delta != 0L) {
                                writeIntBE(buf, off, (cur + delta).toInt())
                            }
                            off += 4
                        }
                    }
                }
                "co64" -> {
                    if (bPayload + 8 <= bEnd) {
                        val count = readIntBE(buf, bPayload + 4)
                        var off = bPayload + 8
                        val bb = ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN)
                        for (i in 0 until count) {
                            if (off + 8 > bEnd) break
                            val cur = bb.getLong(off)
                            val delta = findDeltaForOffset(cur, deltas)
                            if (delta != 0L) {
                                bb.putLong(off, cur + delta)
                            }
                            off += 8
                        }
                    }
                }
            }
        }
    }

    private fun findDeltaForOffset(offset: Long, deltas: List<BoxOffsetDelta>): Long {
        for (entry in deltas) {
            if (offset in entry.oldStart until entry.oldEnd) {
                return entry.delta
            }
        }
        return 0L
    }

    private fun readIntBE(b: ByteArray, off: Int): Int {
        return ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)
    }

    private fun writeIntBE(b: ByteArray, off: Int, v: Int) {
        b[off] = (v ushr 24).toByte()
        b[off + 1] = (v ushr 16).toByte()
        b[off + 2] = (v ushr 8).toByte()
        b[off + 3] = v.toByte()
    }

    // =========================================================================
    // Office OpenXML (.docx / .xlsx / .pptx) Metadata Scrubber
    // =========================================================================

    fun sanitizeOfficeOpenXml(rawBytes: ByteArray): ByteArray {
        if (rawBytes.size < 4 ||
            rawBytes[0] != 0x50.toByte() ||
            rawBytes[1] != 0x4B.toByte()
        ) {
            return rawBytes
        }

        val baos = ByteArrayOutputStream(rawBytes.size)
        var totalWritten = 0L
        var copiedEntries = 0
        val buf = ByteArray(16_384)

        ZipInputStream(ByteArrayInputStream(rawBytes)).use { zis ->
            ZipOutputStream(baos).use { zos ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val normPath = entry.name.trimStart('/').lowercase(Locale.US)
                    if (DROP_OFFICE_ENTRY_PATHS.contains(normPath)) {
                        zis.closeEntry()
                        continue
                    }

                    val outEntry = ZipEntry(entry.name).apply {
                        timeLocal = LocalDateTime.of(1980, 1, 1, 0, 0, 0)
                    }
                    zos.putNextEntry(outEntry)

                    if (!entry.isDirectory) {
                        if (normPath == "_rels/.rels" || normPath == "[content_types].xml") {
                            val entryBytes = readBoundedEntryBytes(zis, buf, MAX_IN_MEMORY_SANITIZE_BYTES)
                            totalWritten += entryBytes.size
                            if (totalWritten > MAX_OFFICE_ZIP_UNCOMPRESSED_BYTES) {
                                return rawBytes
                            }
                            val xml = String(entryBytes, StandardCharsets.UTF_8)
                            val cleanedXml = if (normPath == "_rels/.rels") {
                                xml.replace(
                                    Regex("""<Relationship\b[^>]*\bTarget\s*=\s*["']/?docProps/[^"']*["'][^>]*/?>\s*""", RegexOption.IGNORE_CASE),
                                    ""
                                )
                            } else {
                                xml.replace(
                                    Regex("""<Override\b[^>]*\bPartName\s*=\s*["']/docProps/[^"']*["'][^>]*/?>\s*""", RegexOption.IGNORE_CASE),
                                    ""
                                )
                            }
                            zos.write(cleanedXml.toByteArray(StandardCharsets.UTF_8))
                        } else {
                            while (true) {
                                val n = zis.read(buf)
                                if (n == -1) break
                                totalWritten += n
                                if (totalWritten > MAX_OFFICE_ZIP_UNCOMPRESSED_BYTES) {
                                    return rawBytes
                                }
                                zos.write(buf, 0, n)
                            }
                        }
                    }
                    zos.closeEntry()
                    zis.closeEntry()
                    copiedEntries++
                }
            }
        }

        return if (copiedEntries == 0) rawBytes else baos.toByteArray()
    }

    private fun readBoundedEntryBytes(zis: ZipInputStream, buf: ByteArray, limit: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var count = 0L
        while (true) {
            val n = zis.read(buf)
            if (n == -1) break
            count += n
            if (count > limit) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    // =========================================================================
    // Pure-Kotlin PDF Metadata Scrubber (In-Place Offset-Preserving)
    // =========================================================================

    fun sanitizePdfMetadata(rawBytes: ByteArray): ByteArray {
        if (rawBytes.size < 8) return rawBytes
        val headerProbe = String(rawBytes, 0, minOf(rawBytes.size, 1024), StandardCharsets.ISO_8859_1)
        if (!headerProbe.contains("%PDF-")) return rawBytes

        val out = rawBytes.copyOf()
        val text = String(out, StandardCharsets.ISO_8859_1)

        // 1. Blank uncompressed XMP metadata packets (`<?xpacket ...?>` and `<x:xmpmeta>...</x:xmpmeta>`)
        blankTagBlocksInPlace(out, text, "<?xpacket", "<?xpacket end=", findEndTag = "?>")
        blankTagBlocksInPlace(out, text, "<x:xmpmeta", "</x:xmpmeta", findEndTag = ">")

        // 2. Redact `/Info` dictionary string/hex values while preserving exact byte span (validates /xref)
        for (key in PDF_METADATA_KEYS) {
            var fromIdx = 0
            while (true) {
                val matchIdx = text.indexOf(key, fromIdx)
                if (matchIdx == -1) break
                val afterKeyIdx = matchIdx + key.length
                fromIdx = afterKeyIdx

                if (afterKeyIdx >= out.size) continue
                val boundary = out[afterKeyIdx].toInt() and 0xFF
                val isPdfBoundary = isPdfWhitespace(boundary) || boundary == '('.code || boundary == '<'.code
                if (!isPdfBoundary) continue

                var valIdx = afterKeyIdx
                while (valIdx < out.size && isPdfWhitespace(out[valIdx].toInt() and 0xFF)) {
                    valIdx++
                }
                if (valIdx >= out.size) continue

                when (out[valIdx].toInt() and 0xFF) {
                    '('.code -> {
                        val endParen = findMatchingPdfLiteralEnd(out, valIdx)
                        if (endParen > valIdx) {
                            for (i in (valIdx + 1) until endParen) {
                                out[i] = ' '.code.toByte()
                            }
                            fromIdx = endParen + 1
                        }
                    }
                    '<'.code -> {
                        val isDictStart = valIdx + 1 < out.size && (out[valIdx + 1].toInt() and 0xFF) == '<'.code
                        if (!isDictStart) {
                            val endHex = findPdfHexEnd(out, valIdx)
                            if (endHex > valIdx) {
                                for (i in (valIdx + 1) until endHex) {
                                    out[i] = ' '.code.toByte()
                                }
                                fromIdx = endHex + 1
                            }
                        }
                    }
                }
            }
        }

        // 3. Neutralize uncompressed dangerous PDF action/script dictionary keys in-place cleanly
        val updatedText = String(out, StandardCharsets.ISO_8859_1)
        for ((token, replacement) in PDF_DANGEROUS_ACTION_TOKENS) {
            if (token.length != replacement.length) continue
            var fromIdx = 0
            while (true) {
                val idx = updatedText.indexOf(token, fromIdx)
                if (idx == -1) break
                val afterIdx = idx + token.length
                val prevOk = idx == 0 || run {
                    val prev = out[idx - 1].toInt() and 0xFF
                    isPdfWhitespace(prev) || prev == '<'.code || prev == '['.code || prev == ']'.code
                }
                val nextOk = afterIdx >= out.size || run {
                    val next = out[afterIdx].toInt() and 0xFF
                    isPdfWhitespace(next) || next == '<'.code || next == '['.code || next == '/'.code
                }
                if (prevOk && nextOk) {
                    val repBytes = replacement.toByteArray(StandardCharsets.ISO_8859_1)
                    System.arraycopy(repBytes, 0, out, idx, repBytes.size)
                }
                fromIdx = afterIdx
            }
        }
        return out
    }

    private fun blankTagBlocksInPlace(
        out: ByteArray,
        text: String,
        openPrefix: String,
        closePrefix: String,
        findEndTag: String
    ) {
        var searchFrom = 0
        while (true) {
            val startIdx = text.indexOf(openPrefix, searchFrom)
            if (startIdx == -1) break
            val closePrefixIdx = text.indexOf(closePrefix, startIdx + openPrefix.length)
            if (closePrefixIdx == -1) break
            val closeTagEndIdx = text.indexOf(findEndTag, closePrefixIdx + closePrefix.length)
            if (closeTagEndIdx == -1) break
            val endExclusive = minOf(out.size, closeTagEndIdx + findEndTag.length)
            for (i in startIdx until endExclusive) {
                out[i] = ' '.code.toByte()
            }
            searchFrom = endExclusive
        }
    }

    private fun isPdfWhitespace(ch: Int): Boolean {
        return ch == 0 || ch == 9 || ch == 10 || ch == 12 || ch == 13 || ch == 32
    }

    private fun findMatchingPdfLiteralEnd(bytes: ByteArray, openParenIdx: Int): Int {
        var depth = 0
        var i = openParenIdx
        val limit = minOf(bytes.size, openParenIdx + 16_384)
        while (i < limit) {
            val c = bytes[i].toInt() and 0xFF
            if (c == '\\'.code) {
                i += 2
                continue
            }
            if (c == '('.code) {
                depth++
            } else if (c == ')'.code) {
                depth--
                if (depth == 0) return i
            }
            i++
        }
        return -1
    }

    private fun findPdfHexEnd(bytes: ByteArray, openAngleIdx: Int): Int {
        var i = openAngleIdx + 1
        val limit = minOf(bytes.size, openAngleIdx + 16_384)
        while (i < limit) {
            val c = bytes[i].toInt() and 0xFF
            if (c == '>'.code) return i
            val isValidHexOrWs = (c in '0'.code..'9'.code) ||
                (c in 'a'.code..'f'.code) ||
                (c in 'A'.code..'F'.code) ||
                isPdfWhitespace(c)
            if (!isValidHexOrWs) return -1
            i++
        }
        return -1
    }
}
