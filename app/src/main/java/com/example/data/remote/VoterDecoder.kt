package com.example.data.remote

import android.util.Base64
import com.example.data.bangladesh.BanglaUtils
import com.example.data.model.VoterRecord
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

object VoterDecoder {

    data class ManifestHint(
        val explicitChunkPaths: List<String> = emptyList(),
        val totalChunks: Int? = null,
        val samplePaths: List<String> = emptyList(),
        val hasManifestInfo: Boolean = false,
    )

    data class DecodedPayload(
        val records: List<VoterRecord>,
        val manifestHint: ManifestHint,
        val upazilaUnions: Map<String, Set<String>>,
    )

    private val SAMPLE_REGEX = Regex("window\\.__sample\\s*=\\s*", RegexOption.DOT_MATCHES_ALL)
    private val CHUNK_REGEX = Regex("window\\.__chunk\\s*\\[\\s*[\"']?([^\\]\"']+)[\"']?\\s*\\]\\s*=\\s*[\"']([A-Za-z0-9+/=\\s]+)[\"']")
    private val JS_ASSIGN_PREFIX = Regex("^\\s*(?:window\\.[\\w$._]+\\s*=|(?:const|let|var)\\s+\\w+\\s*=|export\\s+default)\\s*")
    private val TRAILING_SEMI = Regex(";+\\s*$")
    private val GENDER_WORD = Regex("^(Male|Female)$", RegexOption.IGNORE_CASE)
    private val VOTER_NO_REGEX = Regex("^\\d{9,15}$")
    private val DOB_REGEX = Regex("^\\d{1,2}[/\\-]\\d{1,2}[/\\-]\\d{4}$")

    fun inflateBase64(b64Raw: String): String {
        val clean = b64Raw.replace(Regex("\\s+"), "")
        val bytes = Base64.decode(clean, Base64.DEFAULT)
        // Try standard zlib deflate first, then raw deflate (-nowrap=true)
        return try {
            val inflater = Inflater(false)
            InflaterInputStream(bytes.inputStream(), inflater).use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var read: Int
                while (input.read(buf).also { read = it } != -1) out.write(buf, 0, read)
                out.toString("UTF-8")
            }
        } catch (_: Exception) {
            val inflater = Inflater(true)
            InflaterInputStream(bytes.inputStream(), inflater).use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var read: Int
                while (input.read(buf).also { read = it } != -1) out.write(buf, 0, read)
                out.toString("UTF-8")
            }
        }
    }

    fun decodePayload(
        text: String,
        sourceId: String,
        sourceFile: String,
        districtFallback: String,
        divisionFallback: String,
    ): DecodedPayload {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("Empty payload from $sourceFile")

        val records = mutableListOf<VoterRecord>()
        val upMap = mutableMapOf<String, MutableSet<String>>()
        var hint = ManifestHint()

        fun trackPlace(r: VoterRecord) {
            if (BanglaUtils.looksName(r.upazila)) {
                val set = upMap.getOrPut(r.upazila.trim()) { mutableSetOf() }
                if (BanglaUtils.looksName(r.union)) set.add(r.union.trim())
            }
        }

        // Case 1: window.__sample = [...]
        if (trimmed.contains("window.__sample")) {
            val match = SAMPLE_REGEX.find(trimmed)
            val body = if (match != null) {
                TRAILING_SEMI.replace(trimmed.substring(match.range.last + 1), "")
            } else trimmed
            val json = parseJsonLoose(body)
            if (json is JSONArray) {
                collectFromJsonArray(json, sourceId, sourceFile, districtFallback, divisionFallback) { r ->
                    trackPlace(r)
                    records.add(r)
                }
            } else if (json is JSONObject) {
                hint = mergeHint(hint, extractManifestHint(json))
                collectFromJsonObject(json, sourceId, sourceFile, districtFallback, divisionFallback) { r ->
                    trackPlace(r)
                    records.add(r)
                }
            }
            return DecodedPayload(records, hint, upMap)
        }

        // Case 2: window.__chunk[...] = "<base64>"
        if (trimmed.contains("window.__chunk")) {
            val matches = CHUNK_REGEX.findAll(trimmed).toList()
            if (matches.isEmpty()) {
                throw IllegalStateException("window.__chunk marker found but no valid base64 blocks matched")
            }
            var decodedAny = false
            var lastErr: Exception? = null
            for (m in matches) {
                val b64 = m.groupValues[2]
                try {
                    val inflated = inflateBase64(b64)
                    decodedAny = true
                    val parsed = runCatching { parseJsonLoose(inflated) }.getOrNull()
                    if (parsed is JSONArray) {
                        collectFromJsonArray(parsed, sourceId, sourceFile, districtFallback, divisionFallback) { r ->
                            trackPlace(r)
                            records.add(r)
                        }
                    } else if (parsed is JSONObject) {
                        hint = mergeHint(hint, extractManifestHint(parsed))
                        collectFromJsonObject(parsed, sourceId, sourceFile, districtFallback, divisionFallback) { r ->
                            trackPlace(r)
                            records.add(r)
                        }
                    } else {
                        parseVoterTable(inflated, sourceId, sourceFile, districtFallback, divisionFallback).forEach { r ->
                            trackPlace(r)
                            records.add(r)
                        }
                    }
                } catch (e: Exception) {
                    lastErr = e
                }
            }
            if (!decodedAny && lastErr != null) {
                throw IllegalStateException("Chunk decompression failed: ${lastErr.message}", lastErr)
            }
            return DecodedPayload(records, hint, upMap)
        }

        // Case 3: Generic JS/JSON object or array (meta-*.js, manifest.json, raw JSON chunks)
        val body = TRAILING_SEMI.replace(JS_ASSIGN_PREFIX.replace(trimmed, ""), "").trim()
        val parsed = runCatching { parseJsonLoose(body) }.getOrNull()
        if (parsed != null) {
            when (parsed) {
                is JSONObject -> {
                    hint = mergeHint(hint, extractManifestHint(parsed))
                    collectFromJsonObject(parsed, sourceId, sourceFile, districtFallback, divisionFallback) { r ->
                        trackPlace(r)
                        records.add(r)
                    }
                }
                is JSONArray -> {
                    collectFromJsonArray(parsed, sourceId, sourceFile, districtFallback, divisionFallback) { r ->
                        trackPlace(r)
                        records.add(r)
                    }
                }
            }
            return DecodedPayload(records, hint, upMap)
        }

        // Case 4: Plain-text voter table fallback
        val tableRows = parseVoterTable(trimmed, sourceId, sourceFile, districtFallback, divisionFallback)
        if (tableRows.isNotEmpty()) {
            tableRows.forEach { trackPlace(it) }
            return DecodedPayload(tableRows, hint, upMap)
        }

        throw IllegalArgumentException("Unrecognized payload format in $sourceFile")
    }

    fun decodeUnionsJs(text: String): Map<String, Map<String, List<String>>> {
        val body = TRAILING_SEMI.replace(
            Regex("^\\s*(?:window\\.BD_UNIONS\\s*=\\s*|const\\s+BD_UNIONS\\s*=\\s*|let\\s+BD_UNIONS\\s*=\\s*|var\\s+BD_UNIONS\\s*=\\s*)")
                .replace(text.trim(), ""),
            "",
        ).trim()
        val obj = parseJsonLoose(body) as? JSONObject
            ?: throw IllegalArgumentException("bd_unions payload is not a valid JSON object")
        val out = linkedMapOf<String, Map<String, List<String>>>()
        val disKeys = obj.keys()
        while (disKeys.hasNext()) {
            val dis = disKeys.next()
            val upObj = obj.optJSONObject(dis) ?: continue
            val upMap = linkedMapOf<String, List<String>>()
            val upKeys = upObj.keys()
            while (upKeys.hasNext()) {
                val up = upKeys.next()
                val arr = upObj.optJSONArray(up) ?: continue
                val unions = buildList {
                    for (i in 0 until arr.length()) {
                        val u = arr.optString(i).trim()
                        if (u.isNotEmpty()) add(u)
                    }
                }
                if (unions.isNotEmpty()) upMap[up] = unions
            }
            if (upMap.isNotEmpty()) out[dis] = upMap
        }
        return out
    }

    private fun parseJsonLoose(raw: String): Any {
        val t = raw.trim()
        if (t.startsWith("{")) return JSONObject(t)
        if (t.startsWith("[")) return JSONArray(t)
        val objIdx = t.indexOf('{')
        val arrIdx = t.indexOf('[')
        val start = listOf(objIdx, arrIdx).filter { it >= 0 }.minOrNull()
            ?: throw IllegalArgumentException("No JSON start delimiter found")
        val end = maxOf(t.lastIndexOf('}'), t.lastIndexOf(']'))
        if (end <= start) throw IllegalArgumentException("Malformed JSON boundaries")
        val slice = t.substring(start, end + 1)
        return if (slice.startsWith("{")) JSONObject(slice) else JSONArray(slice)
    }

    private fun extractManifestHint(obj: JSONObject): ManifestHint {
        val explicitChunks = mutableListOf<String>()
        val samplePaths = mutableListOf<String>()
        var totalChunks: Int? = null

        for (key in listOf("totalChunks", "total_chunks", "chunkCount", "chunk_count", "chunksCount", "numChunks")) {
            if (obj.has(key)) {
                val v = obj.optInt(key, -1)
                if (v > 0) {
                    totalChunks = maxOf(totalChunks ?: 0, v)
                }
            }
        }
        // Sometimes "chunks" is a number OR an array of filenames OR a map
        val chunksNode = obj.opt("chunks")
        when (chunksNode) {
            is Number -> {
                val v = chunksNode.toInt()
                if (v > 0) totalChunks = maxOf(totalChunks ?: 0, v)
            }
            is JSONArray -> {
                for (i in 0 until chunksNode.length()) {
                    val item = chunksNode.opt(i)
                    when (item) {
                        is String -> explicitChunks.add(normalizeChunkPath(item))
                        is Number -> explicitChunks.add("data/c${item.toInt()}.js")
                        is JSONObject -> {
                            val file = item.optString("file").ifBlank { item.optString("path").ifBlank { item.optString("name") } }
                            if (file.isNotBlank()) explicitChunks.add(normalizeChunkPath(file))
                        }
                    }
                }
            }
            is JSONObject -> {
                val keys = chunksNode.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k.endsWith(".js") || k.startsWith("c")) {
                        explicitChunks.add(normalizeChunkPath(k))
                    }
                }
            }
        }

        // Check "files" or "dataFiles" arrays
        for (key in listOf("files", "dataFiles", "data_files", "chunkFiles")) {
            val arr = obj.optJSONArray(key) ?: continue
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.isNotEmpty()) explicitChunks.add(normalizeChunkPath(s))
            }
        }

        // Check "prefixes" -> might store prefix chunk counts or filenames
        val prefixes = obj.opt("prefixes")
        if (prefixes is JSONObject) {
            val pKeys = prefixes.keys()
            while (pKeys.hasNext()) {
                val pk = pKeys.next()
                val v = prefixes.opt(pk)
                if (v is Number && v.toInt() > 0 && pk.startsWith("c")) {
                    explicitChunks.add("data/${pk.removeSuffix(".js")}.js")
                } else if (v is JSONArray) {
                    for (i in 0 until v.length()) {
                        val s = v.optString(i).trim()
                        if (s.endsWith(".js")) explicitChunks.add(normalizeChunkPath(s))
                    }
                }
            }
        }

        // Check "sample" / "samples"
        val sampleNode = obj.opt("sample") ?: obj.opt("samples")
        if (sampleNode is JSONArray) {
            for (i in 0 until sampleNode.length()) {
                val s = sampleNode.optString(i).trim()
                if (s.endsWith(".js")) samplePaths.add(s.removePrefix("/"))
            }
        } else if (sampleNode is String && sampleNode.endsWith(".js")) {
            samplePaths.add(sampleNode.removePrefix("/"))
        }

        val uniqueChunks = explicitChunks.distinct()
        val hasInfo = uniqueChunks.isNotEmpty() || totalChunks != null || samplePaths.isNotEmpty()
        return ManifestHint(
            explicitChunkPaths = uniqueChunks,
            totalChunks = totalChunks,
            samplePaths = samplePaths.distinct(),
            hasManifestInfo = hasInfo,
        )
    }

    private fun normalizeChunkPath(raw: String): String {
        val cleaned = raw.trim().removePrefix("./").removePrefix("/")
        return when {
            cleaned.startsWith("data/") -> cleaned
            cleaned.endsWith(".js") -> "data/$cleaned"
            cleaned.all { it.isDigit() } -> "data/c$cleaned.js"
            else -> "data/$cleaned.js"
        }
    }

    private fun mergeHint(a: ManifestHint, b: ManifestHint): ManifestHint = ManifestHint(
        explicitChunkPaths = (a.explicitChunkPaths + b.explicitChunkPaths).distinct(),
        totalChunks = when {
            a.totalChunks != null && b.totalChunks != null -> maxOf(a.totalChunks, b.totalChunks)
            else -> a.totalChunks ?: b.totalChunks
        },
        samplePaths = (a.samplePaths + b.samplePaths).distinct(),
        hasManifestInfo = a.hasManifestInfo || b.hasManifestInfo,
    )

    private fun collectFromJsonArray(
        arr: JSONArray,
        sourceId: String,
        sourceFile: String,
        districtFallback: String,
        divisionFallback: String,
        emit: (VoterRecord) -> Unit,
    ) {
        if (arr.length() == 0) return
        for (i in 0 until arr.length()) {
            val item = arr.opt(i) ?: continue
            when (item) {
                is JSONArray -> {
                    fromArray(item, sourceId, sourceFile, districtFallback, divisionFallback)?.let(emit)
                }
                is JSONObject -> {
                    fromJsonObject(item, sourceId, sourceFile, districtFallback, divisionFallback)?.let(emit)
                        ?: collectFromJsonObject(item, sourceId, sourceFile, districtFallback, divisionFallback, emit)
                }
            }
        }
    }

    private fun collectFromJsonObject(
        obj: JSONObject,
        sourceId: String,
        sourceFile: String,
        districtFallback: String,
        divisionFallback: String,
        emit: (VoterRecord) -> Unit,
    ) {
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k == "prefixes" || k == "chunks" || k == "files" || k == "dataFiles") continue
            val v = obj.opt(k) ?: continue
            when (v) {
                is JSONArray -> collectFromJsonArray(v, sourceId, sourceFile, districtFallback, divisionFallback, emit)
                is JSONObject -> {
                    fromJsonObject(v, sourceId, sourceFile, districtFallback, divisionFallback)?.let(emit)
                        ?: collectFromJsonObject(v, sourceId, sourceFile, districtFallback, divisionFallback, emit)
                }
            }
        }
    }

    private fun fromJsonObject(
        o: JSONObject,
        sourceId: String,
        sourceFile: String,
        districtFallback: String,
        divisionFallback: String,
    ): VoterRecord? {
        val name = o.optString("name").trim()
        val voterNo = o.optString("voterNo").ifBlank { o.optString("voter_no") }.trim()
        if (name.isEmpty() && voterNo.isEmpty()) return null
        val address = o.optString("address").trim()
        val loc = BanglaUtils.splitAddress(address)
        val g = o.optString("gender").trim().lowercase()
        val gender = when (g) {
            "female" -> "মহিলা"
            "male" -> "পুরুষ"
            else -> o.optString("gender").trim()
        }
        val father = o.optString("father").trim()
        val mother = o.optString("mother").trim()
        val dob = o.optString("dob").trim()
        val birthYear = o.optString("birthYear").ifBlank { o.optString("birth_year") }.trim()
        val age = o.optString("age").trim()
        val ward = o.optString("ward").trim()
        val upazila = o.optString("upazila").ifBlank { loc.upazila }.trim()
        val union = o.optString("union").ifBlank { loc.union }.trim()
        val district = o.optString("district").ifBlank { loc.district }.ifBlank { districtFallback }.trim()
        val nameEn = o.optString("nameEn").trim()
        val fatherEn = o.optString("fatherEn").trim()
        val motherEn = o.optString("motherEn").trim()
        val village = o.optString("village").ifBlank { loc.village }.trim()
        return buildIndexedRecord(
            areaCode = o.optString("areaCode"),
            gender = gender,
            serial = o.optString("serial"),
            name = name,
            voterNo = voterNo,
            father = father,
            mother = mother,
            occupation = o.optString("occupation"),
            dob = dob,
            birthYear = birthYear,
            age = age,
            address = address,
            village = village,
            union = union,
            upazila = upazila,
            district = district,
            ward = ward,
            nameEn = nameEn,
            fatherEn = fatherEn,
            motherEn = motherEn,
            division = divisionFallback,
            sourceId = sourceId,
            sourceFile = sourceFile,
        )
    }

    private fun fromArray(
        a: JSONArray,
        sourceId: String,
        sourceFile: String,
        districtFallback: String,
        divisionFallback: String,
    ): VoterRecord? {
        if (a.length() < 10) return null
        var addr = ""
        if (a.length() >= 16) {
            val cand = a.optString(11, "")
            if (cand.contains(",")) addr = cand
        }
        if (addr.isEmpty()) {
            val limit = minOf(a.length(), 14)
            for (k in 8 until limit) {
                val cand = a.optString(k, "")
                if (cand.contains(",")) {
                    addr = cand
                    break
                }
            }
        }
        val loc = BanglaUtils.splitAddress(addr)
        val gRaw = a.optString(1, "").lowercase()
        val gender = when (gRaw) {
            "female" -> "মহিলা"
            "male" -> "পুরুষ"
            else -> a.optString(1, "")
        }
        val isWide = a.length() >= 16
        return buildIndexedRecord(
            areaCode = a.optString(0, ""),
            gender = gender,
            serial = a.optString(2, ""),
            name = a.optString(3, ""),
            voterNo = a.optString(4, ""),
            father = a.optString(5, ""),
            mother = a.optString(6, ""),
            occupation = if (isWide) a.optString(7, "") else "",
            dob = a.optString(if (isWide) 8 else 7, ""),
            birthYear = a.optString(if (isWide) 9 else 8, ""),
            age = a.optString(if (isWide) 10 else 9, ""),
            address = addr,
            village = loc.village,
            union = loc.union,
            upazila = loc.upazila,
            district = loc.district.ifBlank { districtFallback },
            ward = a.optString(if (isWide) 12 else 2, ""),
            nameEn = a.optString(if (isWide) 13 else 10, ""),
            fatherEn = a.optString(if (isWide) 14 else 11, ""),
            motherEn = a.optString(if (isWide) 15 else 12, ""),
            division = divisionFallback,
            sourceId = sourceId,
            sourceFile = sourceFile,
        )
    }

    private fun parseVoterTable(
        text: String,
        sourceId: String,
        sourceFile: String,
        districtFallback: String,
        divisionFallback: String,
    ): List<VoterRecord> {
        val out = mutableListOf<VoterRecord>()
        for (rawLine in text.split(Regex("\\r?\\n"))) {
            val raw = rawLine.trim()
            if (raw.isEmpty() || (!raw.contains("Male", ignoreCase = true) && !raw.contains("Female", ignoreCase = true))) {
                continue
            }
            val p = raw.split(Regex("\\s{2,}|\\t+")).map { it.trim() }.filter { it.isNotEmpty() }
            if (p.size < 10) continue
            val gi = p.indexOfFirst { GENDER_WORD.matches(it) }
            if (gi < 0 || gi + 2 >= p.size) continue
            val areaCode = if (gi >= 1) p[gi - 1] else ""
            val gender = if (p[gi].equals("female", ignoreCase = true)) "মহিলা" else "পুরুষ"
            val serial = p[gi + 1]
            val rest = p.subList(gi + 2, p.size)
            val vi = rest.indexOfFirst { VOTER_NO_REGEX.matches(it) }
            if (vi < 0) continue
            val name = rest.subList(0, vi).joinToString(" ").trim()
            val voterNo = rest[vi]
            val after = rest.subList(vi + 1, rest.size)
            val di = after.indexOfFirst { DOB_REGEX.matches(it) }
            if (di < 0) continue
            val father = after.getOrElse(0) { "" }
            val mother = after.getOrElse(1) { "" }
            val occupation = if (di >= 3) after.getOrElse(2) { "" } else ""
            val dob = after.getOrElse(di) { "" }
            val birthYear = after.getOrElse(di + 1) { "" }
            val age = after.getOrElse(di + 2) { "" }
            val tail = if (di + 3 < after.size) after.subList(di + 3, after.size) else emptyList()
            var addr = ""
            var ward = serial
            val nameEn: String
            val fatherEn: String
            val motherEn: String
            if (tail.isNotEmpty() && tail[0].contains(",")) {
                addr = tail[0]
                ward = tail.getOrElse(1) { serial }
                nameEn = tail.getOrElse(2) { "" }
                fatherEn = tail.getOrElse(3) { "" }
                motherEn = tail.getOrElse(4) { "" }
            } else {
                nameEn = tail.getOrElse(0) { "" }
                fatherEn = tail.getOrElse(1) { "" }
                motherEn = tail.getOrElse(2) { "" }
            }
            val loc = BanglaUtils.splitAddress(addr)
            out.add(
                buildIndexedRecord(
                    areaCode = areaCode,
                    gender = gender,
                    serial = serial,
                    name = name,
                    voterNo = voterNo,
                    father = father,
                    mother = mother,
                    occupation = occupation,
                    dob = dob,
                    birthYear = birthYear,
                    age = age,
                    address = addr,
                    village = loc.village,
                    union = loc.union,
                    upazila = loc.upazila,
                    district = loc.district.ifBlank { districtFallback },
                    ward = ward,
                    nameEn = nameEn,
                    fatherEn = fatherEn,
                    motherEn = motherEn,
                    division = divisionFallback,
                    sourceId = sourceId,
                    sourceFile = sourceFile,
                ),
            )
        }
        return out
    }

    private fun buildIndexedRecord(
        areaCode: String,
        gender: String,
        serial: String,
        name: String,
        voterNo: String,
        father: String,
        mother: String,
        occupation: String,
        dob: String,
        birthYear: String,
        age: String,
        address: String,
        village: String,
        union: String,
        upazila: String,
        district: String,
        ward: String,
        nameEn: String,
        fatherEn: String,
        motherEn: String,
        division: String,
        sourceId: String,
        sourceFile: String,
    ): VoterRecord = VoterRecord(
        uniqueKey = BanglaUtils.buildVoterKey(voterNo, name, father, dob, address),
        areaCode = areaCode,
        gender = gender,
        serial = serial,
        name = name,
        voterNo = voterNo,
        father = father,
        mother = mother,
        occupation = occupation,
        dob = dob,
        birthYear = birthYear,
        age = age,
        address = address,
        village = village,
        union = union,
        upazila = upazila,
        district = district,
        ward = ward,
        nameEn = nameEn,
        fatherEn = fatherEn,
        motherEn = motherEn,
        division = division,
        sourceId = sourceId,
        sourceFile = sourceFile,
        nName = BanglaUtils.normBn("$name $nameEn"),
        nFather = BanglaUtils.normBn("$father $fatherEn"),
        nMother = BanglaUtils.normBn("$mother $motherEn"),
        nUp = BanglaUtils.normPlace(upazila),
        nUn = BanglaUtils.normPlace(union),
        nAddr = BanglaUtils.normBn("$village $address"),
        nWard = BanglaUtils.toEnNum(ward).replace(Regex("^0+"), ""),
        nDob = BanglaUtils.toEnNum("$dob $birthYear"),
        nVoter = BanglaUtils.toEnNum(voterNo),
    )
}
