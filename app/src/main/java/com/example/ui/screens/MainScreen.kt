package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.bangladesh.BanglaUtils
import com.example.data.model.VerificationStatus
import com.example.data.model.VoterRecord
import com.example.ui.components.AppDrawerContent
import com.example.ui.components.AppModalHost
import com.example.ui.components.FilterPanel
import com.example.ui.components.HeroSection
import com.example.ui.components.MidnightTopBar
import com.example.ui.components.VoterResultCard
import com.example.ui.theme.DangerBg
import com.example.ui.theme.DangerDark
import com.example.ui.theme.DangerSoft
import com.example.ui.theme.EmeraldBorder
import com.example.ui.theme.EmeraldBright
import com.example.ui.theme.EmeraldDark
import com.example.ui.theme.EmeraldGlow
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.EmeraldSoft
import com.example.ui.theme.EmeraldTint
import com.example.ui.theme.GoldBright
import com.example.ui.theme.GoldDark
import com.example.ui.theme.GoldPale
import com.example.ui.theme.GoldTint
import com.example.ui.theme.SurfaceBg
import com.example.ui.theme.SurfaceFooter
import com.example.ui.theme.TealDark
import com.example.ui.theme.TealSoft
import com.example.ui.theme.TealTint
import com.example.ui.theme.TextDim
import com.example.ui.viewmodel.ActiveModal
import com.example.ui.viewmodel.MainViewModel
import com.example.util.SlipGenerator
import kotlinx.coroutines.launch

@Composable
fun MainScreen(viewModel: MainViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val snackbarHostState = remember { SnackbarHostState() }

    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val savedVoters by viewModel.savedVoters.collectAsStateWithLifecycle()
    val candidates by viewModel.candidates.collectAsStateWithLifecycle()
    val history by viewModel.searchHistory.collectAsStateWithLifecycle()
    val manifests by viewModel.allManifests.collectAsStateWithLifecycle()
    val errors by viewModel.recentErrors.collectAsStateWithLifecycle()
    val cachedDistricts by viewModel.cachedDistricts.collectAsStateWithLifecycle()

    val savedKeys = remember(savedVoters) { savedVoters.map { it.uniqueKey }.toSet() }
    val activeCandidate = candidates.firstOrNull()
    val unreadNoticeCount = if (state.noticesRead) 0 else 3

    BackHandler(enabled = drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }

    LaunchedEffect(state.snackMessage) {
        state.snackMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearMessage()
        }
    }

    val copyVoter: (VoterRecord) -> Unit = { voter ->
        val txt = SlipGenerator.formatVoterText(voter, activeCandidate)
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Voter Info", txt))
        viewModel.showMessage("ভোটার তথ্য কপি হয়েছে")
    }

    val shareVoterText: (VoterRecord) -> Unit = { voter ->
        val txt = SlipGenerator.formatVoterText(voter, activeCandidate)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, txt)
        }
        context.startActivity(Intent.createChooser(intent, "ভোটার তথ্য শেয়ার করুন"))
    }

    val downloadPng: (VoterRecord) -> Unit = { voter ->
        SlipGenerator.saveSlipToGallery(context, voter, activeCandidate)
            .onSuccess { viewModel.showMessage("PNG স্লিপ গ্যালারিতে সেভ হয়েছে (Pictures/ShadowVoter)") }
            .onFailure { viewModel.showMessage("PNG সেভ ব্যর্থ: ${it.message}") }
    }

    val shareSlipPng: (VoterRecord) -> Unit = { voter ->
        SlipGenerator.shareSlipPng(context, voter, activeCandidate)
            .onFailure { viewModel.showMessage("স্লিপ শেয়ার ব্যর্থ: ${it.message}") }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            AppDrawerContent(
                profile = state.userProfile,
                activeSeatLabel = state.filter.seat.ifBlank { state.filter.district.ifBlank { "নির্বাচন করুন" } },
                loadedCount = state.loadedRecordsCount,
                cachedDistrictCount = cachedDistricts.size,
                savedVotersCount = savedVoters.size,
                candidatesCount = candidates.size,
                historyCount = history.size,
                errorCount = errors.size,
                noticesRead = state.noticesRead,
                onClose = { scope.launch { drawerState.close() } },
                onOpenModal = { modal ->
                    scope.launch { drawerState.close() }
                    viewModel.openModal(modal)
                },
            )
        },
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = SurfaceBg,
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars),
                )
            },
            topBar = {
                MidnightTopBar(
                    errorCount = errors.size,
                    onOpenMenu = { scope.launch { drawerState.open() } },
                    onOpenDiagnostics = { viewModel.openModal(ActiveModal.DIAGNOSTICS) },
                )
            },
        ) { innerPadding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = innerPadding.calculateTopPadding()),
                contentPadding = PaddingValues(bottom = 0.dp),
            ) {
                // Hero Banner with live clock
                item(key = "hero") {
                    HeroSection(
                        clock = state.clock,
                        unreadNotices = unreadNoticeCount,
                        onOpenMenu = { scope.launch { drawerState.open() } },
                    )
                }

                // Overlapping Filter Panel
                item(key = "filter_panel") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .offset(y = (-22).dp),
                    ) {
                        FilterPanel(
                            state = state,
                            onSelectDivision = viewModel::selectDivision,
                            onSelectDistrict = viewModel::selectDistrict,
                            onSelectSeat = viewModel::selectSeat,
                            onSelectUpazila = viewModel::selectUpazila,
                            onSelectUnion = viewModel::selectUnion,
                            onSelectGender = viewModel::selectGender,
                            onUpdateField = viewModel::updateField,
                            onToggleExtra = viewModel::toggleExtraPanel,
                            onSearch = { viewModel.performSearch(recordHistory = true) },
                            onReset = viewModel::resetAll,
                            onRetryUnions = viewModel::retryUnions,
                            modifier = Modifier
                                .widthIn(max = 600.dp)
                                .align(Alignment.Center),
                        )
                    }
                }

                // Progress bar + Status bar + Manifest pill
                item(key = "status_strip") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .widthIn(max = 600.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        AnimatedVisibility(visible = state.loaderProgress.active) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = Color.White,
                                border = BorderStroke(1.dp, EmeraldBorder),
                                shadowElevation = 2.dp,
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = state.loaderProgress.phaseLabel,
                                            style = MaterialTheme.typography.labelMedium.copy(color = EmeraldPrimary, fontWeight = FontWeight.Bold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = "${BanglaUtils.toBnNum((state.loaderProgress.progress * 100).toInt().coerceIn(0, 100))}%",
                                            style = MaterialTheme.typography.labelMedium.copy(color = EmeraldDark, fontWeight = FontWeight.Bold),
                                        )
                                    }
                                    LinearProgressIndicator(
                                        progress = { state.loaderProgress.progress.coerceIn(0f, 1f) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(9.dp)
                                            .clip(RoundedCornerShape(999.dp)),
                                        color = EmeraldBright,
                                        trackColor = Color(0xFFE2E8F0),
                                    )
                                    Text(
                                        text = "সোর্স: ${BanglaUtils.toBnNum(state.loaderProgress.currentSourceIndex)}/${BanglaUtils.toBnNum(state.loaderProgress.totalSourcesFound)} • ফাইল: ${BanglaUtils.toBnNum(state.loaderProgress.loadedFiles)} • রেকর্ড: ${BanglaUtils.toBnNum(state.loaderProgress.recordsSoFar)} • ত্রুটি: ${BanglaUtils.toBnNum(state.loaderProgress.failedFiles)}",
                                        style = MaterialTheme.typography.labelSmall.copy(color = TextDim),
                                    )
                                }
                            }
                        }

                        // Status Pill
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = Color.White,
                            border = BorderStroke(1.dp, EmeraldBorder),
                            shadowElevation = 1.dp,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 13.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(9.dp)
                                        .clip(CircleShape)
                                        .background(EmeraldGlow),
                                )
                                Text(
                                    text = state.statusText,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        color = Color(0xFF334E47),
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                )
                            }
                        }

                        // Active Manifest Quick Bar (tappable to open full Diagnostics)
                        state.activeManifest?.let { m ->
                            val isGood = m.status == VerificationStatus.VERIFIED || m.status == VerificationStatus.ADAPTIVE
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (isGood) TealTint else GoldTint)
                                    .border(1.dp, if (isGood) TealSoft else Color(0xFFFDE68A), RoundedCornerShape(14.dp))
                                    .clickable { viewModel.openModal(ActiveModal.DIAGNOSTICS) }
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(
                                        imageVector = if (isGood) Icons.Default.CheckCircle else Icons.Default.WarningAmber,
                                        contentDescription = null,
                                        tint = if (isGood) TealDark else GoldDark,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = "ম্যানিফেস্ট: ${m.status.labelBn} • সোর্স ${BanglaUtils.toBnNum(m.sourcesSucceeded)}/${BanglaUtils.toBnNum(m.sourcesFound)} • ত্রুটি ${BanglaUtils.toBnNum(m.failedFiles)}",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = if (isGood) TealDark else GoldDark,
                                            fontWeight = FontWeight.Bold,
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Default.BugReport,
                                    contentDescription = "বিস্তারিত",
                                    tint = if (isGood) TealDark else GoldDark,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }

                        Spacer(Modifier.height(4.dp))
                    }
                }

                // Results area
                if (!state.hasSearched) {
                    item(key = "privacy_hint") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(Brush.linearGradient(listOf(EmeraldTint, GoldTint)))
                                .border(1.5.dp, EmeraldSoft, RoundedCornerShape(16.dp))
                                .padding(horizontal = 16.dp, vertical = 20.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (state.loadedRecordsCount > 0) {
                                    "✅ ${BanglaUtils.toBnNum(state.loadedRecordsCount)} জন ভোটারের ডাটা প্রস্তুত!\nএখন নাম, পিতা, মাতা বা ফিল্টার দিয়ে অনুসন্ধান করুন বাটনে চাপ দিন।"
                                } else {
                                    "🔍 জেলা নির্বাচন করে তথ্য দিন এবং অনুসন্ধান করুন বাটনে ক্লিক করুন। অনুসন্ধানের আগে কোনো ডাটা প্রদর্শিত হবে না।"
                                },
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    color = EmeraldPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                } else if (state.loadedRecordsCount == 0) {
                    item(key = "empty_no_data") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(DangerBg)
                                .border(1.dp, DangerSoft, RoundedCornerShape(14.dp))
                                .padding(18.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "প্রথমে জেলা নির্বাচন করুন অথবা মেনু থেকে ক্যাশ করা জেলা লোড করুন।",
                                style = MaterialTheme.typography.bodyMedium.copy(color = DangerDark, fontWeight = FontWeight.SemiBold),
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                } else {
                    item(key = "results_summary") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "মোট ${BanglaUtils.toBnNum(state.results.size)} জন ভোটার পাওয়া গেছে",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    color = EmeraldDark,
                                    fontWeight = FontWeight.Bold,
                                ),
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(GoldPale)
                                    .padding(horizontal = 9.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = "⚡ ${BanglaUtils.toBnNum(state.lastSearchMs)}ms",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        color = GoldDark,
                                        fontWeight = FontWeight.Bold,
                                    ),
                                )
                            }
                        }
                    }

                    if (state.results.isEmpty()) {
                        item(key = "empty_no_match") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(DangerBg)
                                    .border(1.dp, DangerSoft, RoundedCornerShape(14.dp))
                                    .padding(18.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "কোনো ভোটার তথ্য মেলেনি।\nনাম/পিতা/মাতা বা ফিল্টার পরিবর্তন করে আবার অনুসন্ধান করুন।",
                                    style = MaterialTheme.typography.bodyMedium.copy(color = DangerDark, fontWeight = FontWeight.SemiBold),
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    } else {
                        val visible = state.results.take(state.shownCount)
                        items(visible, key = { it.row.uniqueKey }) { item ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                VoterResultCard(
                                    item = item,
                                    isSaved = savedKeys.contains(item.row.uniqueKey),
                                    onOpenSlip = { viewModel.openModal(ActiveModal.VOTER_SLIP, it) },
                                    onCopy = copyVoter,
                                    onShare = shareVoterText,
                                    onShowFamily = { viewModel.openModal(ActiveModal.FAMILY, it) },
                                    onDownloadPng = downloadPng,
                                    onToggleBookmark = viewModel::toggleBookmark,
                                )
                            }
                        }

                        if (state.shownCount < state.results.size) {
                            item(key = "load_more") {
                                OutlinedButton(
                                    onClick = viewModel::loadMore,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp)
                                        .height(48.dp)
                                        .testTag("load_more_button"),
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(1.5.dp, EmeraldSoft),
                                ) {
                                    Text(
                                        text = "আরও দেখাও (${BanglaUtils.toBnNum(state.shownCount)}/${BanglaUtils.toBnNum(state.results.size)})",
                                        style = MaterialTheme.typography.labelLarge.copy(color = EmeraldPrimary),
                                    )
                                }
                            }
                        }
                    }
                }

                // Footer
                item(key = "footer") {
                    Spacer(Modifier.height(18.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(SurfaceFooter)
                            .border(width = 0.5.dp, color = EmeraldBorder)
                            .windowInsetsPadding(WindowInsets.navigationBars)
                            .padding(horizontal = 16.dp, vertical = 18.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.footer_text),
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = TextDim,
                                fontSize = 11.5.sp,
                            ),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }

    // Active Modal Dialog Host
    AppModalHost(
        state = state,
        savedVoters = savedVoters,
        candidates = candidates,
        history = history,
        manifests = manifests,
        errors = errors,
        cachedDistrictCount = cachedDistricts.size,
        onDismiss = viewModel::closeModal,
        onStartPreload = viewModel::startPreload64,
        onStopPreload = viewModel::stopPreload,
        onUseAllCached = { viewModel.loadAllCachedDistricts(silent = false) },
        onRefreshCurrentDistrict = viewModel::refreshCurrentDistrict,
        onRetryUnions = viewModel::retryUnions,
        onRetryFailedChunks = viewModel::retryFailedChunksForCurrentOrAll,
        onClearErrors = viewModel::clearErrorLogs,
        onSaveConfig = viewModel::updateLoaderConfig,
        onAddCandidate = viewModel::addCandidate,
        onDeleteCandidate = viewModel::deleteCandidate,
        onRemoveSavedVoter = viewModel::removeSavedVoter,
        onApplyHistory = viewModel::applyHistory,
        onClearHistory = viewModel::clearHistory,
        onSaveProfile = viewModel::saveUserProfile,
        onDownloadPng = downloadPng,
        onShareSlipPng = shareSlipPng,
    )
}
