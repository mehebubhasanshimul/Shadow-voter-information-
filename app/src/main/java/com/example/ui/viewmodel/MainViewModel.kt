package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.bangladesh.BangladeshData
import com.example.data.bangladesh.BanglaUtils
import com.example.data.model.CandidateProfile
import com.example.data.model.ClockState
import com.example.data.model.DistrictManifestSummary
import com.example.data.model.LoadErrorEntry
import com.example.data.model.LoaderConfig
import com.example.data.model.LoaderProgress
import com.example.data.model.PreloadProgress
import com.example.data.model.SearchFilter
import com.example.data.model.SearchHistoryEntry
import com.example.data.model.SearchResultItem
import com.example.data.model.UnionLoadState
import com.example.data.model.UserProfile
import com.example.data.model.VoterRecord
import com.example.data.repository.VoterRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ActiveModal {
    NONE,
    PRELOAD,
    DIAGNOSTICS,
    SEAT_INFO,
    CANDIDATES,
    SAVED_VOTERS,
    NOTICES,
    SPEED_INFO,
    CONTACT,
    HISTORY,
    HELP,
    PROFILE_EDIT,
    VOTER_SLIP,
    FAMILY,
}

data class MainUiState(
    val clock: ClockState = BanglaUtils.getClockState(),
    val filter: SearchFilter = SearchFilter(),
    val extraOpen: Boolean = false,
    val divisions: List<String> = BangladeshData.BD_DATA.keys.toList(),
    val districtOptions: List<String> = BangladeshData.ALL_DISTRICTS,
    val seatOptions: List<String> = emptyList(),
    val upazilaOptions: List<String> = emptyList(),
    val unionOptions: List<String> = emptyList(),
    val unionState: UnionLoadState = UnionLoadState(),
    val loadedRecordsCount: Int = 0,
    val statusText: String = "প্রস্তুত — বিভাগ ও জেলা নির্বাচন করুন",
    val lastLoadMs: Long = 0L,
    val lastSearchMs: Long = 0L,
    val hasSearched: Boolean = false,
    val isSearching: Boolean = false,
    val results: List<SearchResultItem> = emptyList(),
    val shownCount: Int = 50,
    val loaderProgress: LoaderProgress = LoaderProgress(),
    val preloadProgress: PreloadProgress = PreloadProgress(),
    val activeManifest: DistrictManifestSummary? = null,
    val loaderConfig: LoaderConfig = LoaderConfig(),
    val userProfile: UserProfile = UserProfile(),
    val noticesRead: Boolean = false,
    val activeModal: ActiveModal = ActiveModal.NONE,
    val selectedVoterForModal: VoterRecord? = null,
    val familyMembers: List<VoterRecord> = emptyList(),
    val snackMessage: String? = null,
    val isRetryingErrors: Boolean = false,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = VoterRepository(application)

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    val savedVoters: StateFlow<List<VoterRecord>> = repository.savedVoters
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val candidates: StateFlow<List<CandidateProfile>> = repository.candidates
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val searchHistory: StateFlow<List<SearchHistoryEntry>> = repository.searchHistory
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allManifests: StateFlow<List<DistrictManifestSummary>> = repository.allManifests
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentErrors: StateFlow<List<LoadErrorEntry>> = repository.recentErrors
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val cachedDistricts: StateFlow<List<String>> = repository.cachedDistrictNames
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private var activeUpMap: Map<String, Set<String>> = emptyMap()
    private var remoteUnions: Map<String, Map<String, List<String>>> = BangladeshData.BUNDLED_UNIONS
    private var loadJob: Job? = null
    private var preloadJob: Job? = null
    private var preloadStopRequested = false

    companion object {
        const val PAGE_SIZE = 50
    }

    init {
        startClock()
        bootstrap()
    }

    private fun startClock() {
        viewModelScope.launch {
            while (isActive) {
                _uiState.update { it.copy(clock = BanglaUtils.getClockState()) }
                delay(1000L)
            }
        }
    }

    private fun bootstrap() {
        viewModelScope.launch {
            val profile = repository.loadUserProfile()
            val noticesRead = repository.isNoticesRead()
            val cfg = repository.loadConfig()
            repository.networkLoader.updateConfig(cfg)
            _uiState.update {
                it.copy(
                    userProfile = profile,
                    noticesRead = noticesRead,
                    loaderConfig = cfg,
                    unionState = it.unionState.copy(isLoading = true, statusLabel = "ইউনিয়ন ডাটা লোড হচ্ছে..."),
                )
            }
            // Read only lightweight SQLite count & distinct place index (zero OOM risk!)
            loadAllCachedDistricts(silent = true)

            // Load bd_unions.js with full status/error diagnostics
            val (unions, unionState) = repository.loadUnions()
            remoteUnions = unions
            _uiState.update { state ->
                state.copy(
                    unionState = unionState,
                    unionOptions = computeUnions(state.filter.district, state.filter.upazila),
                )
            }
        }
    }

    fun selectDivision(division: String) {
        loadJob?.cancel()
        val districts = if (division.isBlank()) {
            BangladeshData.ALL_DISTRICTS
        } else {
            BangladeshData.BD_DATA[division]?.keys?.toList().orEmpty()
        }
        activeUpMap = emptyMap()
        _uiState.update {
            it.copy(
                filter = it.filter.copy(division = division, district = "", seat = "", upazila = "", union = ""),
                districtOptions = districts,
                seatOptions = emptyList(),
                upazilaOptions = emptyList(),
                unionOptions = emptyList(),
                loadedRecordsCount = 0,
                hasSearched = false,
                results = emptyList(),
                shownCount = PAGE_SIZE,
                activeManifest = null,
                loaderProgress = LoaderProgress(active = false),
                statusText = if (division.isBlank()) "সকল বিভাগ নির্বাচিত — জেলা নির্বাচন করুন" else "$division বিভাগ নির্বাচিত — জেলা নির্বাচন করুন",
            )
        }
    }

    fun selectDistrict(district: String) {
        loadJob?.cancel()
        val seats = BangladeshData.BD_SEATS[district]?.keys?.toList().orEmpty()
        val upazilas = computeUpazilas(district, "")
        _uiState.update {
            it.copy(
                filter = it.filter.copy(district = district, seat = "", upazila = "", union = ""),
                seatOptions = seats,
                upazilaOptions = upazilas,
                unionOptions = emptyList(),
                hasSearched = false,
                results = emptyList(),
                shownCount = PAGE_SIZE,
            )
        }
        if (district.isBlank()) {
            viewModelScope.launch { loadAllCachedDistricts(silent = false) }
        } else {
            loadDistrict(district, forceRefresh = false)
        }
    }

    fun refreshCurrentDistrict() {
        val dis = _uiState.value.filter.district
        if (dis.isBlank()) {
            showMessage("প্রথমে একটি জেলা নির্বাচন করুন")
            return
        }
        loadDistrict(dis, forceRefresh = true)
    }

    fun selectSeat(seat: String) {
        val dis = _uiState.value.filter.district
        val upazilas = computeUpazilas(dis, seat)
        _uiState.update {
            it.copy(
                filter = it.filter.copy(seat = seat, upazila = "", union = ""),
                upazilaOptions = upazilas,
                unionOptions = emptyList(),
            )
        }
        if (_uiState.value.hasSearched) performSearch(recordHistory = false)
    }

    fun selectUpazila(upazila: String) {
        val dis = _uiState.value.filter.district
        val unions = computeUnions(dis, upazila)
        _uiState.update {
            it.copy(
                filter = it.filter.copy(upazila = upazila, union = ""),
                unionOptions = unions,
            )
        }
        if (_uiState.value.hasSearched) performSearch(recordHistory = false)
    }

    fun selectUnion(union: String) {
        _uiState.update { it.copy(filter = it.filter.copy(union = union)) }
        if (_uiState.value.hasSearched) performSearch(recordHistory = false)
    }

    fun selectGender(gender: String) {
        _uiState.update { it.copy(filter = it.filter.copy(gender = gender)) }
        if (_uiState.value.hasSearched) performSearch(recordHistory = false)
    }

    fun updateField(update: SearchFilter.() -> SearchFilter) {
        _uiState.update { it.copy(filter = it.filter.update()) }
    }

    fun toggleExtraPanel() {
        _uiState.update { it.copy(extraOpen = !it.extraOpen) }
    }

    fun performSearch(recordHistory: Boolean = true) {
        val filter = _uiState.value.filter
        val totalLoaded = _uiState.value.loadedRecordsCount
        _uiState.update { it.copy(hasSearched = true, isSearching = true) }

        viewModelScope.launch {
            if (totalLoaded == 0) {
                _uiState.update {
                    it.copy(
                        isSearching = false,
                        results = emptyList(),
                        shownCount = PAGE_SIZE,
                        statusText = "কোনো ডাটা লোড নেই — জেলা নির্বাচন করুন বা ক্যাশ লোড করুন",
                    )
                }
                return@launch
            }
            val (matched, elapsedMs) = repository.searchVoters(filter)
            _uiState.update {
                it.copy(
                    isSearching = false,
                    results = matched,
                    shownCount = PAGE_SIZE,
                    lastSearchMs = elapsedMs,
                    statusText = "মোট ${BanglaUtils.toBnNum(totalLoaded)} রেকর্ড থেকে ${BanglaUtils.toBnNum(matched.size)} মিলেছে (${BanglaUtils.toBnNum(elapsedMs)}ms)",
                )
            }
            if (recordHistory && (filter.name.isNotBlank() || filter.father.isNotBlank() || filter.voterNo.isNotBlank())) {
                val timeStr = SimpleDateFormat("hh:mm a", Locale.US).format(Date())
                repository.saveHistory(
                    SearchHistoryEntry(
                        division = filter.division,
                        district = filter.district,
                        upazila = filter.upazila,
                        union = filter.union,
                        name = filter.name.trim(),
                        father = filter.father.trim(),
                        mother = filter.mother.trim(),
                        voterNo = filter.voterNo.trim(),
                        timeLabel = BanglaUtils.toBnNum(timeStr),
                    ),
                )
            }
        }
    }

    fun loadMore() {
        _uiState.update { it.copy(shownCount = it.shownCount + PAGE_SIZE) }
    }

    fun resetAll() {
        loadJob?.cancel()
        activeUpMap = emptyMap()
        _uiState.update {
            it.copy(
                filter = SearchFilter(),
                districtOptions = BangladeshData.ALL_DISTRICTS,
                seatOptions = emptyList(),
                upazilaOptions = emptyList(),
                unionOptions = emptyList(),
                loadedRecordsCount = 0,
                hasSearched = false,
                results = emptyList(),
                shownCount = PAGE_SIZE,
                activeManifest = null,
                loaderProgress = LoaderProgress(active = false),
                statusText = "রিসেট হয়েছে — বিভাগ ও জেলা নির্বাচন করুন",
            )
        }
    }

    private fun loadDistrict(district: String, forceRefresh: Boolean) {
        loadJob = viewModelScope.launch {
            val t0 = System.currentTimeMillis()
            val division = _uiState.value.filter.division.ifBlank {
                BangladeshData.DISTRICT_TO_DIVISION[district] ?: ""
            }

            if (!forceRefresh) {
                val summary = repository.getDistrictCacheSummary(district)
                if (summary.recordCount > 0) {
                    activeUpMap = summary.upazilaUnions
                    val elapsed = System.currentTimeMillis() - t0
                    _uiState.update {
                        it.copy(
                            loadedRecordsCount = summary.recordCount,
                            lastLoadMs = elapsed,
                            activeManifest = summary.manifest,
                            upazilaOptions = computeUpazilas(district, it.filter.seat),
                            unionOptions = computeUnions(district, it.filter.upazila),
                            statusText = "$district (ক্যাশ): ${BanglaUtils.toBnNum(summary.recordCount)} ভোটার প্রস্তুত (${BanglaUtils.toBnNum(elapsed)}ms)",
                        )
                    }
                    return@launch
                }
            }

            _uiState.update {
                it.copy(
                    statusText = "$district: ১৬টি ডাটাবেজ + main থেকে লোড হচ্ছে...",
                    loaderProgress = LoaderProgress(active = true, district = district, phaseLabel = "সোর্স খোঁজা হচ্ছে...", progress = 0.05f),
                )
            }

            val report = repository.syncDistrictFromNetwork(district, division) { prog ->
                _uiState.update { it.copy(loaderProgress = prog, statusText = prog.phaseLabel) }
            }

            activeUpMap = report.upazilaUnions
            val elapsed = System.currentTimeMillis() - t0
            val m = report.manifestSummary
            val msg = if (report.uniqueRecordsInDb > 0) {
                "$district: ${BanglaUtils.toBnNum(report.uniqueRecordsInDb)} ভোটার (${BanglaUtils.toBnNum(m.sourcesSucceeded)}/${BanglaUtils.toBnNum(m.sourcesFound)} সোর্স, ${BanglaUtils.toBnNum(m.failedFiles)} ত্রুটি)"
            } else {
                "$district: অনলাইন ডাটা পাওয়া যায়নি (${BanglaUtils.toBnNum(m.failedFiles)} ত্রুটি — ডায়াগনস্টিকস দেখুন)"
            }
            _uiState.update {
                it.copy(
                    loadedRecordsCount = report.uniqueRecordsInDb,
                    lastLoadMs = elapsed,
                    activeManifest = m,
                    loaderProgress = LoaderProgress(active = false),
                    upazilaOptions = computeUpazilas(district, it.filter.seat),
                    unionOptions = computeUnions(district, it.filter.upazila),
                    statusText = msg,
                )
            }
            if (_uiState.value.hasSearched) performSearch(recordHistory = false)
        }
    }

    fun loadAllCachedDistricts(silent: Boolean = false) {
        viewModelScope.launch {
            val merged = repository.getAllCacheSummary()
            activeUpMap = merged.upazilaUnions
            _uiState.update { state ->
                state.copy(
                    loadedRecordsCount = merged.totalRecords,
                    statusText = when {
                        merged.totalRecords > 0 ->
                            "সকল ক্যাশড জেলা (${BanglaUtils.toBnNum(merged.cachedDistricts.size)}টি): ${BanglaUtils.toBnNum(merged.totalRecords)} ভোটার প্রস্তুত"
                        silent -> "প্রস্তুত — বিভাগ ও জেলা নির্বাচন করুন"
                        else -> "কোনো জেলা ক্যাশ করা নেই — প্রথমে জেলা লোড করুন"
                    },
                )
            }
            if (!silent && merged.totalRecords > 0) {
                showMessage("${BanglaUtils.toBnNum(merged.cachedDistricts.size)}টি ক্যাশড জেলা একত্রিত হয়েছে")
            }
            if (_uiState.value.hasSearched) performSearch(recordHistory = false)
        }
    }

    fun startPreload64() {
        if (preloadJob?.isActive == true) return
        preloadStopRequested = false
        val all = BangladeshData.ALL_DISTRICTS
        preloadJob = viewModelScope.launch {
            var okCount = 0
            var failCount = 0
            var totalRecords = 0
            for (i in all.indices) {
                if (preloadStopRequested) {
                    _uiState.update {
                        it.copy(
                            preloadProgress = it.preloadProgress.copy(
                                running = false,
                                stoppedByUser = true,
                                statusMessage = "ব্যবহারকারী দ্বারা বন্ধ করা হয়েছে (${BanglaUtils.toBnNum(i)}/${BanglaUtils.toBnNum(all.size)})",
                            ),
                        )
                    }
                    break
                }
                val dis = all[i]
                val div = BangladeshData.DISTRICT_TO_DIVISION[dis] ?: ""
                _uiState.update {
                    it.copy(
                        preloadProgress = PreloadProgress(
                            running = true,
                            currentIndex = i + 1,
                            totalDistricts = all.size,
                            currentDistrict = dis,
                            succeededDistricts = okCount,
                            failedDistricts = failCount,
                            totalRecordsCached = totalRecords,
                            statusMessage = "(${BanglaUtils.toBnNum(i + 1)}/${BanglaUtils.toBnNum(all.size)}) $dis লোড হচ্ছে...",
                        ),
                    )
                }
                val report = repository.syncDistrictFromNetwork(dis, div)
                if (report.uniqueRecordsInDb > 0) {
                    okCount++
                    totalRecords += report.uniqueRecordsInDb
                } else {
                    failCount++
                }
            }
            if (!preloadStopRequested) {
                _uiState.update {
                    it.copy(
                        preloadProgress = PreloadProgress(
                            running = false,
                            currentIndex = all.size,
                            totalDistricts = all.size,
                            succeededDistricts = okCount,
                            failedDistricts = failCount,
                            totalRecordsCached = totalRecords,
                            statusMessage = "✅ সম্পন্ন! সফল: ${BanglaUtils.toBnNum(okCount)} জেলা, ব্যর্থ: ${BanglaUtils.toBnNum(failCount)} জেলা",
                        ),
                    )
                }
                loadAllCachedDistricts(silent = true)
            }
        }
    }

    fun stopPreload() {
        preloadStopRequested = true
    }

    fun retryUnions() {
        viewModelScope.launch {
            _uiState.update { it.copy(unionState = it.unionState.copy(isLoading = true, statusLabel = "bd_unions.js পুনরায় লোড হচ্ছে...")) }
            val (unions, state) = repository.loadUnions()
            remoteUnions = unions
            _uiState.update {
                it.copy(
                    unionState = state,
                    unionOptions = computeUnions(it.filter.district, it.filter.upazila),
                )
            }
            showMessage(state.statusLabel)
        }
    }

    fun retryFailedChunksForCurrentOrAll() {
        val targetDis = _uiState.value.filter.district
        viewModelScope.launch {
            _uiState.update { it.copy(isRetryingErrors = true) }
            val recovered = if (targetDis.isNotBlank()) {
                repository.retryFailedForDistrict(targetDis)
            } else {
                var sum = 0
                recentErrors.value.map { it.district }.distinct().filter { it != "ALL" }.forEach { dis ->
                    sum += repository.retryFailedForDistrict(dis)
                }
                sum
            }
            if (targetDis.isNotBlank()) loadDistrict(targetDis, forceRefresh = false)
            else loadAllCachedDistricts(silent = true)
            _uiState.update { it.copy(isRetryingErrors = false) }
            showMessage("পুনঃচেষ্টা সম্পন্ন — ${BanglaUtils.toBnNum(recovered)}টি নতুন রেকর্ড উদ্ধার হয়েছে")
        }
    }

    fun clearErrorLogs() {
        viewModelScope.launch {
            repository.clearAllErrors()
            showMessage("ত্রুটির লগ পরিষ্কার করা হয়েছে")
        }
    }

    fun updateLoaderConfig(config: LoaderConfig) {
        viewModelScope.launch {
            repository.saveConfig(config)
            _uiState.update { it.copy(loaderConfig = config.copy(maxConcurrency = config.maxConcurrency.coerceIn(2, 6))) }
            showMessage("লোডার সেটিংস সংরক্ষিত (Worker: ${BanglaUtils.toBnNum(config.maxConcurrency.coerceIn(2, 6))}, Timeout: ${BanglaUtils.toBnNum(config.readTimeoutSeconds)}s)")
        }
    }

    fun toggleBookmark(voter: VoterRecord) {
        viewModelScope.launch {
            val isSaved = savedVoters.value.any { it.uniqueKey == voter.uniqueKey }
            repository.toggleSavedVoter(voter, isSaved)
            showMessage(if (isSaved) "বুকমার্ক থেকে সরানো হয়েছে" else "সংরক্ষিত ভোটার তালিকায় যুক্ত হয়েছে")
        }
    }

    fun removeSavedVoter(key: String) {
        viewModelScope.launch { repository.removeSavedVoter(key) }
    }

    fun addCandidate(name: String, symbol: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            repository.addCandidate(name, symbol)
            showMessage("প্রার্থী সংরক্ষিত হয়েছে")
        }
    }

    fun deleteCandidate(id: Long) {
        viewModelScope.launch { repository.deleteCandidate(id) }
    }

    fun saveUserProfile(name: String, subtitle: String) {
        val prof = UserProfile(
            name = name.trim().ifEmpty { "SHADOW Voter User" },
            subtitle = subtitle.trim().ifEmpty { "২০২৭ প্রো" },
        )
        viewModelScope.launch {
            repository.saveUserProfile(prof)
            _uiState.update { it.copy(userProfile = prof, activeModal = ActiveModal.NONE) }
            showMessage("প্রোফাইল আপডেট হয়েছে")
        }
    }

    fun applyHistory(entry: SearchHistoryEntry) {
        _uiState.update {
            it.copy(
                activeModal = ActiveModal.NONE,
                filter = it.filter.copy(
                    name = entry.name,
                    father = entry.father,
                    mother = entry.mother,
                    voterNo = entry.voterNo,
                ),
            )
        }
        performSearch(recordHistory = false)
    }

    fun clearHistory() {
        viewModelScope.launch { repository.clearHistory() }
    }

    fun openModal(modal: ActiveModal, voter: VoterRecord? = null) {
        if (modal == ActiveModal.NOTICES && !_uiState.value.noticesRead) {
            viewModelScope.launch { repository.markNoticesRead() }
            _uiState.update { it.copy(noticesRead = true) }
        }
        if (modal == ActiveModal.FAMILY && voter != null) {
            _uiState.update { it.copy(activeModal = modal, selectedVoterForModal = voter, familyMembers = emptyList()) }
            viewModelScope.launch {
                val members = repository.findFamilyMembers(voter)
                _uiState.update { it.copy(familyMembers = members) }
            }
            return
        }
        _uiState.update { it.copy(activeModal = modal, selectedVoterForModal = voter) }
    }

    fun closeModal() {
        _uiState.update { it.copy(activeModal = ActiveModal.NONE) }
    }

    fun showMessage(msg: String) {
        _uiState.update { it.copy(snackMessage = msg) }
    }

    fun clearMessage() {
        _uiState.update { it.copy(snackMessage = null) }
    }

    private fun computeUpazilas(district: String, seat: String): List<String> {
        val result = linkedSetOf<String>()
        if (district.isNotBlank() && seat.isNotBlank()) {
            BangladeshData.BD_SEATS[district]?.get(seat)?.let { result.addAll(it) }
        } else {
            val div = _uiState.value.filter.division.ifBlank { BangladeshData.DISTRICT_TO_DIVISION[district] ?: "" }
            if (district.isNotBlank() && div.isNotBlank()) {
                BangladeshData.BD_DATA[div]?.get(district)?.let { result.addAll(it) }
            }
            activeUpMap.keys.forEach { up ->
                if (up != "অন্যান্য" && result.none { BanglaUtils.normPlace(it) == BanglaUtils.normPlace(up) }) {
                    result.add(up)
                }
            }
        }
        return result.toList()
    }

    private fun computeUnions(district: String, upazila: String): List<String> {
        if (upazila.isBlank()) return emptyList()
        val normUp = BanglaUtils.normPlace(upazila)
        val set = linkedSetOf<String>()
        val disUnions = remoteUnions[district] ?: BangladeshData.BUNDLED_UNIONS[district]
        disUnions?.forEach { (upKey, list) ->
            if (BanglaUtils.normPlace(upKey) == normUp) set.addAll(list)
        }
        activeUpMap.forEach { (upKey, unions) ->
            val nu = BanglaUtils.normPlace(upKey)
            if (nu == normUp || nu.contains(normUp) || normUp.contains(nu)) set.addAll(unions)
        }
        return set.filter { it.isNotBlank() }
    }
}
