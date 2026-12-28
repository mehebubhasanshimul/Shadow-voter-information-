package com.example.data.remote

import android.content.Context
import com.example.data.bangladesh.BangladeshData
import com.example.data.model.DistrictManifestSummary
import com.example.data.model.DistrictSource
import com.example.data.model.FetchResult
import com.example.data.model.LoadErrorEntry
import com.example.data.model.LoaderConfig
import com.example.data.model.LoaderProgress
import com.example.data.model.SourceLoadReport
import com.example.data.model.UnionLoadState
import com.example.data.model.VerificationStatus
import com.example.data.model.VoterRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Memory-safe, streaming multi-source 16-database loader:
 * - Uses HTTP/1.1 with tight ConnectionPool & Dispatcher limits to prevent OkHttp HTTP/2 HPACK OOM.
 * - Streams decoded chunks directly to Room via callback instead of holding all records in RAM.
 * - Processes explicit chunk lists in bounded batches rather than spawning 1000+ coroutines at once.
 * - Bounds single-file response size & in-memory error log count.
 * - Supports all 16 databases (Bangladesh-voter-database-1..16) + github.io/main mirror.
 */
class VoterNetworkLoader(
    private val context: Context,
    var config: LoaderConfig = LoaderConfig(),
) {

    @Volatile
    private var httpClient: OkHttpClient = buildClient(config)

    fun updateConfig(newConfig: LoaderConfig) {
        config = newConfig
        httpClient = buildClient(newConfig)
    }

    private fun buildClient(cfg: LoaderConfig): OkHttpClient {
        val maxWorkers = cfg.maxConcurrency.coerceIn(2, 6)
        val dispatcher = Dispatcher().apply {
            maxRequests = maxWorkers + 2
            maxRequestsPerHost = maxWorkers
        }
        return OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectionPool(ConnectionPool(4, 15, TimeUnit.SECONDS))
            .dispatcher(dispatcher)
            .connectTimeout(cfg.connectTimeoutSeconds.toLong(), TimeUnit.SECONDS)
            .readTimeout(cfg.readTimeoutSeconds.toLong(), TimeUnit.SECONDS)
            .writeTimeout(15L, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    companion object {
        private const val MAX_RESPONSE_BYTES = 16 * 1024 * 1024 // 16 MB guard per JS file
        private const val MAX_ERROR_LOGS_IN_RAM = 120
    }

    data class UnionLoadResult(
        val unions: Map<String, Map<String, List<String>>>,
        val state: UnionLoadState,
        val errors: List<LoadErrorEntry>,
    )

    data class DistrictSyncReport(
        val uniqueRecordsInDb: Int,
        val upazilaUnions: Map<String, Set<String>>,
        val manifestSummary: DistrictManifestSummary,
        val errors: List<LoadErrorEntry>,
    )

    private fun readBoundedBody(resp: okhttp3.Response): String? {
        val body = resp.body ?: return ""
        val contentLength = body.contentLength()
        if (contentLength > MAX_RESPONSE_BYTES) return null
        val stream = body.byteStream()
        val out = ByteArrayOutputStream(minOf(contentLength.coerceAtLeast(4096).toInt(), 65536))
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buf)
            if (read == -1) break
            total += read
            if (total > MAX_RESPONSE_BYTES) return null
            out.write(buf, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    suspend fun fetchWithDiagnostics(
        primaryUrl: String,
        mirrorUrl: String? = null,
        maxRetries: Int = config.maxRetries,
        allowMirrorFallback: Boolean = true,
    ): FetchResult<String> = withContext(Dispatchers.IO) {
        val urlsToTry = buildList {
            add(primaryUrl to false)
            if (allowMirrorFallback && !mirrorUrl.isNullOrBlank() && mirrorUrl != primaryUrl) {
                add(mirrorUrl to true)
            }
        }
        var lastFailure: FetchResult.Failure? = null
        var totalAttempts = 0
        val overallStart = System.currentTimeMillis()

        for ((url, isMirror) in urlsToTry) {
            var attempt = 0
            while (attempt < maxRetries) {
                attempt++
                totalAttempts++
                val start = System.currentTimeMillis()
                try {
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", "ShadowVoterAndroid/2027")
                        .header("Connection", "close")
                        .build()
                    httpClient.newCall(req).execute().use { resp ->
                        val latency = System.currentTimeMillis() - start
                        val code = resp.code
                        if (resp.isSuccessful) {
                            val body = readBoundedBody(resp)
                            if (body == null) {
                                lastFailure = FetchResult.Failure(
                                    url = url,
                                    httpCode = code,
                                    errorType = "TOO_LARGE",
                                    message = "ফাইলের আকার সীমার বেশি (>16MB)",
                                    attempts = totalAttempts,
                                    latencyMs = latency,
                                )
                                break
                            }
                            if (body.isBlank()) {
                                lastFailure = FetchResult.Failure(
                                    url = url,
                                    httpCode = code,
                                    errorType = "EMPTY_BODY",
                                    message = "HTTP $code কিন্তু রেসপন্স খালি",
                                    attempts = totalAttempts,
                                    latencyMs = latency,
                                    isNotFound = false,
                                )
                                break
                            }
                            return@withContext FetchResult.Success(
                                data = body,
                                url = url,
                                httpCode = code,
                                attempts = totalAttempts,
                                latencyMs = System.currentTimeMillis() - overallStart,
                                usedMirror = isMirror,
                            )
                        }
                        if (code == 404) {
                            lastFailure = FetchResult.Failure(
                                url = url,
                                httpCode = 404,
                                errorType = "MISSING",
                                message = "ফাইল পাওয়া যায়নি (HTTP 404)",
                                attempts = totalAttempts,
                                latencyMs = latency,
                                isNotFound = true,
                            )
                            break
                        }
                        lastFailure = FetchResult.Failure(
                            url = url,
                            httpCode = code,
                            errorType = "HTTP_ERROR",
                            message = "সার্ভার ত্রুটি HTTP $code (${resp.message})",
                            attempts = totalAttempts,
                            latencyMs = latency,
                        )
                        if (code != 429 && code < 500) break
                    }
                } catch (oom: OutOfMemoryError) {
                    System.gc()
                    return@withContext FetchResult.Failure(
                        url = url,
                        httpCode = null,
                        errorType = "OUT_OF_MEMORY",
                        message = "মেমরি সীমা অতিক্রম করেছে: ফাইলটি খুব বড়",
                        attempts = totalAttempts,
                        latencyMs = System.currentTimeMillis() - start,
                    )
                } catch (e: SocketTimeoutException) {
                    val latency = System.currentTimeMillis() - start
                    lastFailure = FetchResult.Failure(
                        url = url,
                        httpCode = null,
                        errorType = "TIMEOUT",
                        message = "টাইমআউট (${config.readTimeoutSeconds}s): ${e.message ?: "কোনো সাড়া নেই"}",
                        attempts = totalAttempts,
                        latencyMs = latency,
                    )
                } catch (e: IOException) {
                    val latency = System.currentTimeMillis() - start
                    lastFailure = FetchResult.Failure(
                        url = url,
                        httpCode = null,
                        errorType = "NETWORK",
                        message = "নেটওয়ার্ক ত্রুটি: ${e.message ?: e.javaClass.simpleName}",
                        attempts = totalAttempts,
                        latencyMs = latency,
                    )
                } catch (e: Exception) {
                    val latency = System.currentTimeMillis() - start
                    lastFailure = FetchResult.Failure(
                        url = url,
                        httpCode = null,
                        errorType = "UNEXPECTED",
                        message = e.message ?: e.javaClass.simpleName,
                        attempts = totalAttempts,
                        latencyMs = latency,
                    )
                    break
                }
                if (attempt < maxRetries) {
                    delay(300L * attempt)
                }
            }
        }
        lastFailure ?: FetchResult.Failure(
            url = primaryUrl,
            httpCode = null,
            errorType = "NETWORK",
            message = "অজানা নেটওয়ার্ক ব্যর্থতা",
            attempts = totalAttempts,
            latencyMs = System.currentTimeMillis() - overallStart,
        )
    }

    suspend fun loadUnionsWithDiagnostics(): UnionLoadResult = withContext(Dispatchers.IO) {
        val merged = linkedMapOf<String, MutableMap<String, MutableSet<String>>>()
        val errors = mutableListOf<LoadErrorEntry>()
        var localLoaded = false
        var remoteLoaded = false
        var remoteSourceUsed = ""

        fun mergeInto(source: Map<String, Map<String, List<String>>>) {
            source.forEach { (dis, upMap) ->
                val targetDis = merged.getOrPut(dis) { linkedMapOf() }
                upMap.forEach { (up, unions) ->
                    val targetUnions = targetDis.getOrPut(up) { linkedSetOf() }
                    unions.forEach { if (it.isNotBlank()) targetUnions.add(it.trim()) }
                }
            }
        }

        mergeInto(BangladeshData.BUNDLED_UNIONS)
        localLoaded = BangladeshData.BUNDLED_UNIONS.isNotEmpty()

        val assetResult = runCatching {
            context.assets.open("bd_unions.js").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
        assetResult.onSuccess { text ->
            runCatching { VoterDecoder.decodeUnionsJs(text) }
                .onSuccess {
                    mergeInto(it)
                    localLoaded = true
                }
                .onFailure { e ->
                    errors.add(
                        LoadErrorEntry(
                            district = "ALL",
                            sourceId = "local_asset",
                            fileType = "bd_unions",
                            url = "assets://bd_unions.js",
                            httpCode = null,
                            errorType = "DECODE_ERROR",
                            message = "লোকাল bd_unions.js ডিকোড ব্যর্থ: ${e.message}",
                            attempts = 1,
                        ),
                    )
                }
        }

        val pagesUrl = "${BangladeshData.MAIN_PAGES_BASE}bd_unions.js"
        val rawUrl = "${BangladeshData.MAIN_RAW_BASE}bd_unions.js"
        when (val res = fetchWithDiagnostics(primaryUrl = pagesUrl, mirrorUrl = rawUrl, maxRetries = 2)) {
            is FetchResult.Success -> {
                try {
                    val decoded = VoterDecoder.decodeUnionsJs(res.data)
                    mergeInto(decoded)
                    remoteLoaded = true
                    remoteSourceUsed = if (res.usedMirror) "GitHub Raw Mirror" else "GitHub Pages"
                } catch (oom: OutOfMemoryError) {
                    System.gc()
                    errors.add(
                        LoadErrorEntry(
                            district = "ALL",
                            sourceId = "bd_unions_remote",
                            fileType = "bd_unions",
                            url = res.url,
                            httpCode = res.httpCode,
                            errorType = "OUT_OF_MEMORY",
                            message = "bd_unions.js পার্স করার সময় মেমরি পূর্ণ হয়েছে",
                            attempts = res.attempts,
                        ),
                    )
                } catch (e: Exception) {
                    errors.add(
                        LoadErrorEntry(
                            district = "ALL",
                            sourceId = "bd_unions_remote",
                            fileType = "bd_unions",
                            url = res.url,
                            httpCode = res.httpCode,
                            errorType = "DECODE_ERROR",
                            message = "bd_unions.js পার্স ব্যর্থ: ${e.message}",
                            attempts = res.attempts,
                        ),
                    )
                }
            }
            is FetchResult.Failure -> {
                errors.add(
                    LoadErrorEntry(
                        district = "ALL",
                        sourceId = "bd_unions_remote",
                        fileType = "bd_unions",
                        url = res.url,
                        httpCode = res.httpCode,
                        errorType = res.errorType,
                        message = "bd_unions.js লোড ব্যর্থ: ${res.message}",
                        attempts = res.attempts,
                    ),
                )
            }
        }

        val finalMap = merged.mapValues { (_, upMap) ->
            upMap.mapValues { (_, set) -> set.toList() }
        }
        val totalUnions = finalMap.values.sumOf { upMap -> upMap.values.sumOf { it.size } }
        val statusLabel = when {
            remoteLoaded -> "ইউনিয়ন ডাটা প্রস্তুত ($remoteSourceUsed)"
            localLoaded -> "স্থানীয় ইউনিয়ন ডাটা চালু (রিমোট ব্যর্থ)"
            else -> "ইউনিয়ন ডাটা পাওয়া যায়নি"
        }
        UnionLoadResult(
            unions = finalMap,
            state = UnionLoadState(
                isLoading = false,
                localLoaded = localLoaded,
                remoteLoaded = remoteLoaded,
                remoteSourceUsed = remoteSourceUsed,
                totalDistricts = finalMap.size,
                totalUnions = totalUnions,
                errorMessage = if (!remoteLoaded) errors.lastOrNull()?.message else null,
                statusLabel = statusLabel,
            ),
            errors = errors,
        )
    }

    fun buildCandidateSources(districtBn: String): List<DistrictSource> {
        val en = BangladeshData.BN_TO_EN[districtBn] ?: return emptyList()
        val list = mutableListOf<DistrictSource>()
        list.add(
            DistrictSource(
                sourceId = "main",
                repoName = "main",
                primaryBase = "${BangladeshData.MAIN_PAGES_BASE}$en/",
                mirrorBase = "${BangladeshData.MAIN_RAW_BASE}$en/",
                folder = en,
            ),
        )
        for (n in 1..config.totalDatabases) {
            val repo = "Bangladesh-voter-database-$n"
            val fallback = if (districtBn == "মানিকগঞ্জ" && n == 14) {
                "https://raw.githubusercontent.com/${BangladeshData.REPO_OWNER}/$repo/${BangladeshData.MANIKGANJ_SHA}/$en/"
            } else null
            list.add(
                DistrictSource(
                    sourceId = "db-$n",
                    repoName = repo,
                    primaryBase = "https://raw.githubusercontent.com/${BangladeshData.REPO_OWNER}/$repo/main/$en/",
                    mirrorBase = "https://${BangladeshData.REPO_OWNER}.github.io/$repo/$en/",
                    fallbackBase = fallback,
                    folder = en,
                ),
            )
        }
        return list
    }

    suspend fun findAllDistrictSources(
        districtBn: String,
        onError: (LoadErrorEntry) -> Unit = {},
    ): Pair<List<DistrictSource>, Int> = coroutineScope {
        val candidates = buildCandidateSources(districtBn)
        if (candidates.isEmpty()) return@coroutineScope emptyList<DistrictSource>() to 0
        val batchSize = config.maxConcurrency.coerceIn(2, 5)
        val hits = mutableListOf<DistrictSource>()

        for (batch in candidates.chunked(batchSize)) {
            val batchHits = batch.map { src ->
                async {
                    val probes = listOf("meta-${src.folder}.js", "manifest.json", "sample-${src.folder}.js")
                    var found = false
                    var lastErr: LoadErrorEntry? = null
                    for (probe in probes) {
                        val res = fetchWithDiagnostics(
                            primaryUrl = src.primaryBase + probe,
                            mirrorUrl = src.mirrorBase + probe,
                            maxRetries = 1,
                        )
                        if (res is FetchResult.Success) {
                            found = true
                            break
                        } else if (res is FetchResult.Failure && !res.isNotFound) {
                            lastErr = LoadErrorEntry(
                                district = districtBn,
                                sourceId = src.sourceId,
                                fileType = "probe",
                                url = res.url,
                                httpCode = res.httpCode,
                                errorType = res.errorType,
                                message = res.message,
                                attempts = res.attempts,
                            )
                        }
                    }
                    if (!found && src.fallbackBase != null) {
                        val fb = fetchWithDiagnostics(
                            primaryUrl = src.fallbackBase + "meta-${src.folder}.js",
                            maxRetries = 1,
                            allowMirrorFallback = false,
                        )
                        if (fb is FetchResult.Success) found = true
                    }
                    if (!found && lastErr != null) onError(lastErr)
                    if (found) src else null
                }
            }.awaitAll().filterNotNull()
            hits.addAll(batchHits)
        }
        hits to candidates.size
    }

    /**
     * Streams every decoded chunk directly to Room via [onChunkRecords] so heap usage stays tiny
     * even for huge districts across all 16 databases.
     */
    suspend fun loadDistrictAggregatedStreaming(
        districtBn: String,
        divisionBn: String,
        onChunkRecords: suspend (List<VoterRecord>) -> Unit,
        getCurrentDbCount: suspend () -> Int,
        onProgress: (LoaderProgress) -> Unit = {},
    ): DistrictSyncReport = coroutineScope {
        val overallStart = System.currentTimeMillis()
        val allErrors = mutableListOf<LoadErrorEntry>()
        val errorMutex = Mutex()
        val mergedUpMap = mutableMapOf<String, MutableSet<String>>()
        val placeMutex = Mutex()
        val dbWriteMutex = Mutex()

        suspend fun logError(e: LoadErrorEntry) {
            errorMutex.withLock {
                if (allErrors.size < MAX_ERROR_LOGS_IN_RAM) {
                    allErrors.add(e)
                }
            }
        }

        suspend fun persistChunkAndPlaces(records: List<VoterRecord>, places: Map<String, Set<String>>) {
            if (records.isNotEmpty()) {
                dbWriteMutex.withLock { onChunkRecords(records) }
            }
            if (places.isNotEmpty()) {
                placeMutex.withLock {
                    places.forEach { (up, unions) ->
                        mergedUpMap.getOrPut(up) { mutableSetOf() }.addAll(unions)
                    }
                }
            }
        }

        onProgress(
            LoaderProgress(
                active = true,
                district = districtBn,
                phaseLabel = "$districtBn: ১৬টি ডাটাবেজ + main স্ক্যান হচ্ছে...",
                progress = 0.08f,
            ),
        )

        val (sources, totalChecked) = findAllDistrictSources(districtBn) { e ->
            if (allErrors.size < MAX_ERROR_LOGS_IN_RAM) allErrors.add(e)
        }

        BangladeshData.BD_DATA[divisionBn]?.get(districtBn).orEmpty()
            .forEach { mergedUpMap.getOrPut(it) { mutableSetOf() } }

        if (sources.isEmpty()) {
            val summary = DistrictManifestSummary(
                district = districtBn,
                totalSourcesChecked = totalChecked,
                sourcesFound = 0,
                sourcesSucceeded = 0,
                expectedFiles = 0,
                loadedFiles = 0,
                failedFiles = allErrors.count { it.errorType != "MISSING" },
                notFoundFiles = 0,
                totalRawRecords = 0,
                uniqueRecords = getCurrentDbCount(),
                totalUpazilas = mergedUpMap.size,
                totalUnions = mergedUpMap.values.sumOf { it.size },
                durationMs = System.currentTimeMillis() - overallStart,
                lastSyncedAt = System.currentTimeMillis(),
                status = VerificationStatus.FAILED,
                sourceReports = emptyList(),
            )
            onProgress(LoaderProgress(active = false))
            return@coroutineScope DistrictSyncReport(
                uniqueRecordsInDb = summary.uniqueRecords,
                upazilaUnions = mergedUpMap,
                manifestSummary = summary,
                errors = allErrors,
            )
        }

        val sourceReports = mutableListOf<SourceLoadReport>()
        var totalExpectedFiles = 0
        var totalLoadedFiles = 0
        var totalFailedFiles = 0
        var totalNotFoundFiles = 0
        var totalRawRecords = 0
        val workerLimit = config.maxConcurrency.coerceIn(2, 6)
        val sem = Semaphore(workerLimit)
        val activeWorkers = AtomicInteger(0)

        for ((sIdx, src) in sources.withIndex()) {
            val srcStart = System.currentTimeMillis()
            var mirrorUsed = false
            var manifestFound = false
            var loadedMeta = 0
            val expectedMeta = 2
            var loadedSample = 0
            var failedCount = 0
            var notFoundCount = 0
            var retriedCount = 0
            var srcRecordsParsed = 0
            var combinedHint = VoterDecoder.ManifestHint()
            var activePrimaryBase = src.primaryBase
            var activeMirrorBase = src.mirrorBase

            val progressBase = 0.12f + (sIdx.toFloat() / sources.size) * 0.85f
            val progressSpan = 0.85f / sources.size

            onProgress(
                LoaderProgress(
                    active = true,
                    district = districtBn,
                    phaseLabel = "$districtBn [${src.sourceId}]: meta/manifest যাচাই (${sIdx + 1}/${sources.size})",
                    progress = progressBase,
                    currentSourceIndex = sIdx + 1,
                    totalSourcesFound = sources.size,
                    recordsSoFar = totalRawRecords,
                ),
            )

            // 1) meta-<folder>.js + manifest.json
            for (mf in listOf("meta-${src.folder}.js", "manifest.json")) {
                val res = fetchWithDiagnostics(
                    primaryUrl = activePrimaryBase + mf,
                    mirrorUrl = activeMirrorBase + mf,
                    maxRetries = config.maxRetries,
                )
                when (res) {
                    is FetchResult.Success -> {
                        if (res.usedMirror) mirrorUsed = true
                        if (res.attempts > 1) retriedCount += (res.attempts - 1)
                        loadedMeta++
                        manifestFound = true
                        try {
                            val decoded = VoterDecoder.decodePayload(res.data, src.sourceId, res.url, districtBn, divisionBn)
                            srcRecordsParsed += decoded.records.size
                            combinedHint = VoterDecoder.ManifestHint(
                                explicitChunkPaths = (combinedHint.explicitChunkPaths + decoded.manifestHint.explicitChunkPaths).distinct(),
                                totalChunks = listOfNotNull(combinedHint.totalChunks, decoded.manifestHint.totalChunks).maxOrNull(),
                                samplePaths = (combinedHint.samplePaths + decoded.manifestHint.samplePaths).distinct(),
                                hasManifestInfo = combinedHint.hasManifestInfo || decoded.manifestHint.hasManifestInfo,
                            )
                            persistChunkAndPlaces(decoded.records, decoded.upazilaUnions)
                        } catch (oom: OutOfMemoryError) {
                            System.gc()
                            failedCount++
                            logError(
                                LoadErrorEntry(
                                    district = districtBn,
                                    sourceId = src.sourceId,
                                    fileType = "meta",
                                    url = res.url,
                                    httpCode = res.httpCode,
                                    errorType = "OUT_OF_MEMORY",
                                    message = "মেমরি পূর্ণ: meta ডিকোড বাদ দেওয়া হয়েছে",
                                    attempts = res.attempts,
                                ),
                            )
                        } catch (e: Exception) {
                            failedCount++
                            logError(
                                LoadErrorEntry(
                                    district = districtBn,
                                    sourceId = src.sourceId,
                                    fileType = "meta",
                                    url = res.url,
                                    httpCode = res.httpCode,
                                    errorType = "DECODE_ERROR",
                                    message = e.message ?: "Meta decode failed",
                                    attempts = res.attempts,
                                ),
                            )
                        }
                    }
                    is FetchResult.Failure -> {
                        if (res.isNotFound) {
                            notFoundCount++
                            if (mf.startsWith("meta-") && src.fallbackBase != null) {
                                val fb = fetchWithDiagnostics(
                                    primaryUrl = src.fallbackBase + mf,
                                    maxRetries = 2,
                                    allowMirrorFallback = false,
                                )
                                if (fb is FetchResult.Success) {
                                    activePrimaryBase = src.fallbackBase
                                    loadedMeta++
                                    manifestFound = true
                                    runCatching {
                                        VoterDecoder.decodePayload(fb.data, src.sourceId, fb.url, districtBn, divisionBn)
                                    }.onSuccess { decoded ->
                                        srcRecordsParsed += decoded.records.size
                                        combinedHint = decoded.manifestHint
                                        persistChunkAndPlaces(decoded.records, decoded.upazilaUnions)
                                    }
                                }
                            }
                        } else {
                            failedCount++
                            logError(
                                LoadErrorEntry(
                                    district = districtBn,
                                    sourceId = src.sourceId,
                                    fileType = "meta",
                                    url = res.url,
                                    httpCode = res.httpCode,
                                    errorType = res.errorType,
                                    message = res.message,
                                    attempts = res.attempts,
                                ),
                            )
                        }
                    }
                }
            }

            // 2) sample-<folder>.js + manifest samples
            val sampleList = (listOf("sample-${src.folder}.js") + combinedHint.samplePaths).distinct()
            val expectedSample = sampleList.size
            for (sf in sampleList) {
                val res = fetchWithDiagnostics(
                    primaryUrl = activePrimaryBase + sf,
                    mirrorUrl = activeMirrorBase + sf,
                    maxRetries = config.maxRetries,
                )
                when (res) {
                    is FetchResult.Success -> {
                        if (res.usedMirror) mirrorUsed = true
                        if (res.attempts > 1) retriedCount += (res.attempts - 1)
                        loadedSample++
                        try {
                            val decoded = VoterDecoder.decodePayload(res.data, src.sourceId, res.url, districtBn, divisionBn)
                            srcRecordsParsed += decoded.records.size
                            persistChunkAndPlaces(decoded.records, decoded.upazilaUnions)
                        } catch (oom: OutOfMemoryError) {
                            System.gc()
                            failedCount++
                            logError(
                                LoadErrorEntry(
                                    district = districtBn,
                                    sourceId = src.sourceId,
                                    fileType = "sample",
                                    url = res.url,
                                    httpCode = res.httpCode,
                                    errorType = "OUT_OF_MEMORY",
                                    message = "মেমরি পূর্ণ: sample ডিকোড বাদ দেওয়া হয়েছে",
                                    attempts = res.attempts,
                                ),
                            )
                        } catch (e: Exception) {
                            failedCount++
                            logError(
                                LoadErrorEntry(
                                    district = districtBn,
                                    sourceId = src.sourceId,
                                    fileType = "sample",
                                    url = res.url,
                                    httpCode = res.httpCode,
                                    errorType = "DECODE_ERROR",
                                    message = e.message ?: "Sample decode failed",
                                    attempts = res.attempts,
                                ),
                            )
                        }
                    }
                    is FetchResult.Failure -> {
                        if (res.isNotFound) notFoundCount++
                        else {
                            failedCount++
                            logError(
                                LoadErrorEntry(
                                    district = districtBn,
                                    sourceId = src.sourceId,
                                    fileType = "sample",
                                    url = res.url,
                                    httpCode = res.httpCode,
                                    errorType = res.errorType,
                                    message = res.message,
                                    attempts = res.attempts,
                                ),
                            )
                        }
                    }
                }
            }

            // 3) Chunked manifest execution OR adaptive probing (bounded batches = flat RAM!)
            val hintTotal = combinedHint.totalChunks
            val explicitChunks: List<String> = when {
                combinedHint.explicitChunkPaths.isNotEmpty() -> combinedHint.explicitChunkPaths
                hintTotal != null && hintTotal > 0 -> (0 until hintTotal).map { "data/c$it.js" }
                else -> emptyList()
            }

            val discoveryMode: String
            val expectedChunks: Int
            var loadedChunks = 0

            if (explicitChunks.isNotEmpty()) {
                discoveryMode = "manifest"
                expectedChunks = explicitChunks.size
                val doneCounter = AtomicInteger(0)
                val loadedCounter = AtomicInteger(0)
                val failCounter = AtomicInteger(0)
                val nfCounter = AtomicInteger(0)
                val retryCounter = AtomicInteger(0)
                val parsedCounter = AtomicInteger(0)
                val mirrorHit = AtomicBoolean(mirrorUsed)

                for (batch in explicitChunks.chunked(workerLimit)) {
                    batch.map { relPath ->
                        async {
                            sem.withPermit {
                                val w = activeWorkers.incrementAndGet()
                                try {
                                    val res = fetchWithDiagnostics(
                                        primaryUrl = activePrimaryBase + relPath,
                                        mirrorUrl = activeMirrorBase + relPath,
                                        maxRetries = config.maxRetries,
                                    )
                                    when (res) {
                                        is FetchResult.Success -> {
                                            if (res.usedMirror) mirrorHit.set(true)
                                            if (res.attempts > 1) retryCounter.addAndGet(res.attempts - 1)
                                            loadedCounter.incrementAndGet()
                                            try {
                                                val decoded = VoterDecoder.decodePayload(res.data, src.sourceId, res.url, districtBn, divisionBn)
                                                parsedCounter.addAndGet(decoded.records.size)
                                                persistChunkAndPlaces(decoded.records, decoded.upazilaUnions)
                                            } catch (oom: OutOfMemoryError) {
                                                System.gc()
                                                failCounter.incrementAndGet()
                                                logError(
                                                    LoadErrorEntry(
                                                        district = districtBn,
                                                        sourceId = src.sourceId,
                                                        fileType = "data",
                                                        url = res.url,
                                                        httpCode = res.httpCode,
                                                        errorType = "OUT_OF_MEMORY",
                                                        message = "চাঙ্ক ডিকোডে মেমরি পূর্ণ",
                                                        attempts = res.attempts,
                                                    ),
                                                )
                                            } catch (e: Exception) {
                                                failCounter.incrementAndGet()
                                                logError(
                                                    LoadErrorEntry(
                                                        district = districtBn,
                                                        sourceId = src.sourceId,
                                                        fileType = "data",
                                                        url = res.url,
                                                        httpCode = res.httpCode,
                                                        errorType = "DECODE_ERROR",
                                                        message = e.message ?: "Chunk decode failed",
                                                        attempts = res.attempts,
                                                    ),
                                                )
                                            }
                                        }
                                        is FetchResult.Failure -> {
                                            if (res.isNotFound) nfCounter.incrementAndGet()
                                            else failCounter.incrementAndGet()
                                            logError(
                                                LoadErrorEntry(
                                                    district = districtBn,
                                                    sourceId = src.sourceId,
                                                    fileType = "data",
                                                    url = res.url,
                                                    httpCode = res.httpCode,
                                                    errorType = res.errorType,
                                                    message = res.message,
                                                    attempts = res.attempts,
                                                ),
                                            )
                                        }
                                    }
                                } finally {
                                    activeWorkers.decrementAndGet()
                                    val d = doneCounter.incrementAndGet()
                                    if (d % 4 == 0 || d == expectedChunks) {
                                        onProgress(
                                            LoaderProgress(
                                                active = true,
                                                district = districtBn,
                                                phaseLabel = "$districtBn [${src.sourceId}]: $d/$expectedChunks চাঙ্ক (ম্যানিফেস্ট)",
                                                progress = progressBase + (d.toFloat() / expectedChunks) * progressSpan,
                                                currentSourceIndex = sIdx + 1,
                                                totalSourcesFound = sources.size,
                                                loadedFiles = totalLoadedFiles + loadedMeta + loadedSample + loadedCounter.get(),
                                                expectedFiles = totalExpectedFiles + expectedMeta + expectedSample + expectedChunks,
                                                failedFiles = totalFailedFiles + failedCount + failCounter.get(),
                                                recordsSoFar = totalRawRecords + srcRecordsParsed + parsedCounter.get(),
                                                activeWorkers = w,
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                    }.awaitAll()
                }

                loadedChunks += loadedCounter.get()
                failedCount += failCounter.get()
                notFoundCount += nfCounter.get()
                retriedCount += retryCounter.get()
                srcRecordsParsed += parsedCounter.get()
                if (mirrorHit.get()) mirrorUsed = true
            } else {
                discoveryMode = "adaptive_probe"
                var nextIdx = 0
                var consecutive404 = 0
                var maxDiscovered = 0
                val hardSafetyLimit = 5000

                while (nextIdx < hardSafetyLimit && consecutive404 < config.adaptiveConsecutive404Stop) {
                    val batchIndices = (nextIdx until minOf(nextIdx + workerLimit, hardSafetyLimit)).toList()
                    nextIdx += batchIndices.size

                    val batchOutcomes = batchIndices.map { i ->
                        async {
                            sem.withPermit {
                                activeWorkers.incrementAndGet()
                                try {
                                    val relPath = "data/c$i.js"
                                    val res = fetchWithDiagnostics(
                                        primaryUrl = activePrimaryBase + relPath,
                                        mirrorUrl = activeMirrorBase + relPath,
                                        maxRetries = config.maxRetries,
                                    )
                                    if (res is FetchResult.Success) {
                                        var parsedCount = 0
                                        var decodeErr: LoadErrorEntry? = null
                                        try {
                                            val decoded = VoterDecoder.decodePayload(res.data, src.sourceId, res.url, districtBn, divisionBn)
                                            parsedCount = decoded.records.size
                                            persistChunkAndPlaces(decoded.records, decoded.upazilaUnions)
                                        } catch (oom: OutOfMemoryError) {
                                            System.gc()
                                            decodeErr = LoadErrorEntry(
                                                district = districtBn,
                                                sourceId = src.sourceId,
                                                fileType = "data",
                                                url = res.url,
                                                httpCode = res.httpCode,
                                                errorType = "OUT_OF_MEMORY",
                                                message = "চাঙ্ক ডিকোডে মেমরি পূর্ণ",
                                                attempts = res.attempts,
                                            )
                                        } catch (e: Exception) {
                                            decodeErr = LoadErrorEntry(
                                                district = districtBn,
                                                sourceId = src.sourceId,
                                                fileType = "data",
                                                url = res.url,
                                                httpCode = res.httpCode,
                                                errorType = "DECODE_ERROR",
                                                message = e.message ?: "Chunk decode failed",
                                                attempts = res.attempts,
                                            )
                                        }
                                        // Release raw response body immediately!
                                        ChunkOutcome.Loaded(i, res.usedMirror, (res.attempts - 1).coerceAtLeast(0), parsedCount, decodeErr)
                                    } else {
                                        val fail = res as FetchResult.Failure
                                        ChunkOutcome.Failed(i, fail)
                                    }
                                } finally {
                                    activeWorkers.decrementAndGet()
                                }
                            }
                        }
                    }.awaitAll().sortedBy { it.index }

                    for (out in batchOutcomes) {
                        when (out) {
                            is ChunkOutcome.Loaded -> {
                                consecutive404 = 0
                                maxDiscovered = out.index + 1
                                if (out.usedMirror) mirrorUsed = true
                                retriedCount += out.retries
                                loadedChunks++
                                srcRecordsParsed += out.parsedCount
                                out.decodeError?.let {
                                    failedCount++
                                    logError(it)
                                }
                            }
                            is ChunkOutcome.Failed -> {
                                val res = out.failure
                                if (res.isNotFound) {
                                    consecutive404++
                                    if (maxDiscovered == 0 || consecutive404 <= 3) notFoundCount++
                                } else {
                                    consecutive404 = 0
                                    failedCount++
                                    logError(
                                        LoadErrorEntry(
                                            district = districtBn,
                                            sourceId = src.sourceId,
                                            fileType = "data",
                                            url = res.url,
                                            httpCode = res.httpCode,
                                            errorType = res.errorType,
                                            message = res.message,
                                            attempts = res.attempts,
                                        ),
                                    )
                                }
                            }
                        }
                    }

                    onProgress(
                        LoaderProgress(
                            active = true,
                            district = districtBn,
                            phaseLabel = "$districtBn [${src.sourceId}]: স্ক্যান #$nextIdx ($loadedChunks লোড, ${totalRawRecords + srcRecordsParsed} রেকর্ড)",
                            progress = progressBase + (minOf(nextIdx, 200).toFloat() / 200f) * progressSpan * 0.9f,
                            currentSourceIndex = sIdx + 1,
                            totalSourcesFound = sources.size,
                            loadedFiles = totalLoadedFiles + loadedMeta + loadedSample + loadedChunks,
                            expectedFiles = totalExpectedFiles + expectedMeta + expectedSample + maxDiscovered,
                            failedFiles = totalFailedFiles + failedCount,
                            recordsSoFar = totalRawRecords + srcRecordsParsed,
                            activeWorkers = workerLimit,
                        ),
                    )
                }
                expectedChunks = maxDiscovered
            }

            val srcStatus = when {
                srcRecordsParsed > 0 && failedCount == 0 && discoveryMode == "manifest" -> VerificationStatus.VERIFIED
                srcRecordsParsed > 0 && failedCount == 0 -> VerificationStatus.ADAPTIVE
                srcRecordsParsed > 0 && failedCount > 0 -> VerificationStatus.PARTIAL
                else -> VerificationStatus.FAILED
            }

            sourceReports.add(
                SourceLoadReport(
                    sourceId = src.sourceId,
                    repoName = src.repoName,
                    primaryUrl = activePrimaryBase,
                    mirrorUsed = mirrorUsed,
                    manifestFound = manifestFound,
                    discoveryMode = discoveryMode,
                    expectedMetaCount = expectedMeta,
                    loadedMetaCount = loadedMeta,
                    expectedSampleCount = expectedSample,
                    loadedSampleCount = loadedSample,
                    expectedDataChunks = expectedChunks,
                    loadedDataChunks = loadedChunks,
                    failedCount = failedCount,
                    notFoundCount = notFoundCount,
                    retriedCount = retriedCount,
                    recordsParsed = srcRecordsParsed,
                    durationMs = System.currentTimeMillis() - srcStart,
                    status = srcStatus,
                ),
            )

            totalExpectedFiles += expectedMeta + expectedSample + expectedChunks
            totalLoadedFiles += loadedMeta + loadedSample + loadedChunks
            totalFailedFiles += failedCount
            totalNotFoundFiles += notFoundCount
            totalRawRecords += srcRecordsParsed
        }

        val uniqueDbCount = getCurrentDbCount()
        val succeededSources = sourceReports.count { it.recordsParsed > 0 }
        val overallStatus = when {
            succeededSources > 0 && totalFailedFiles == 0 && sourceReports.all { it.discoveryMode == "manifest" } ->
                VerificationStatus.VERIFIED
            succeededSources > 0 && totalFailedFiles == 0 -> VerificationStatus.ADAPTIVE
            succeededSources > 0 -> VerificationStatus.PARTIAL
            else -> VerificationStatus.FAILED
        }

        val summary = DistrictManifestSummary(
            district = districtBn,
            totalSourcesChecked = totalChecked,
            sourcesFound = sources.size,
            sourcesSucceeded = succeededSources,
            expectedFiles = totalExpectedFiles,
            loadedFiles = totalLoadedFiles,
            failedFiles = totalFailedFiles,
            notFoundFiles = totalNotFoundFiles,
            totalRawRecords = totalRawRecords,
            uniqueRecords = uniqueDbCount,
            totalUpazilas = mergedUpMap.size,
            totalUnions = mergedUpMap.values.sumOf { it.size },
            durationMs = System.currentTimeMillis() - overallStart,
            lastSyncedAt = System.currentTimeMillis(),
            status = overallStatus,
            sourceReports = sourceReports,
        )

        onProgress(LoaderProgress(active = false))

        DistrictSyncReport(
            uniqueRecordsInDb = uniqueDbCount,
            upazilaUnions = mergedUpMap,
            manifestSummary = summary,
            errors = allErrors,
        )
    }

    private sealed class ChunkOutcome(val index: Int) {
        class Loaded(
            index: Int,
            val usedMirror: Boolean,
            val retries: Int,
            val parsedCount: Int,
            val decodeError: LoadErrorEntry?,
        ) : ChunkOutcome(index)

        class Failed(index: Int, val failure: FetchResult.Failure) : ChunkOutcome(index)
    }

    suspend fun retryFailedUrlsStreaming(
        districtBn: String,
        divisionBn: String,
        failedEntries: List<LoadErrorEntry>,
        onChunkRecords: suspend (List<VoterRecord>) -> Unit,
    ): Pair<Int, List<LoadErrorEntry>> = coroutineScope {
        val batchSize = config.maxConcurrency.coerceIn(2, 5)
        val recoveredCount = AtomicInteger(0)
        val stillFailed = mutableListOf<LoadErrorEntry>()
        val mutex = Mutex()
        val dbMutex = Mutex()

        val retryable = failedEntries.filter { it.url.startsWith("http") && it.errorType != "MISSING" }
        for (batch in retryable.chunked(batchSize)) {
            batch.map { entry ->
                async {
                    val res = fetchWithDiagnostics(entry.url, maxRetries = 2, allowMirrorFallback = false)
                    when (res) {
                        is FetchResult.Success -> {
                            try {
                                val decoded = VoterDecoder.decodePayload(res.data, entry.sourceId, res.url, districtBn, divisionBn)
                                if (decoded.records.isNotEmpty()) {
                                    dbMutex.withLock { onChunkRecords(decoded.records) }
                                    recoveredCount.addAndGet(decoded.records.size)
                                }
                            } catch (e: Throwable) {
                                mutex.withLock {
                                    stillFailed.add(
                                        entry.copy(
                                            errorType = if (e is OutOfMemoryError) "OUT_OF_MEMORY" else "DECODE_ERROR",
                                            message = e.message ?: "Decode failed",
                                            timestamp = System.currentTimeMillis(),
                                        ),
                                    )
                                }
                            }
                        }
                        is FetchResult.Failure -> {
                            mutex.withLock {
                                stillFailed.add(
                                    entry.copy(
                                        httpCode = res.httpCode,
                                        errorType = res.errorType,
                                        message = res.message,
                                        attempts = entry.attempts + res.attempts,
                                        timestamp = System.currentTimeMillis(),
                                    ),
                                )
                            }
                        }
                    }
                }
            }.awaitAll()
        }
        recoveredCount.get() to stillFailed
    }
}
