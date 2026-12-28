package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FamilyRestroom
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.bangladesh.BanglaUtils
import com.example.data.model.SearchResultItem
import com.example.data.model.VoterRecord
import com.example.ui.theme.DangerBorder
import com.example.ui.theme.DangerDark
import com.example.ui.theme.EmeraldBorder
import com.example.ui.theme.EmeraldBright
import com.example.ui.theme.EmeraldDark
import com.example.ui.theme.EmeraldPale
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.EmeraldSoft
import com.example.ui.theme.EmeraldTint
import com.example.ui.theme.GoldAccent
import com.example.ui.theme.GoldBright
import com.example.ui.theme.GoldDark
import com.example.ui.theme.GoldPale
import com.example.ui.theme.GoldTint
import com.example.ui.theme.SlateBorder
import com.example.ui.theme.SlateDark
import com.example.ui.theme.SlateMid
import com.example.ui.theme.SlateMuted
import com.example.ui.theme.SlateSoft
import com.example.ui.theme.SurfaceAlt
import com.example.ui.theme.TealDark
import com.example.ui.theme.TealPrimary
import com.example.ui.theme.TealSoft
import com.example.ui.theme.TealText
import com.example.ui.theme.TealTint
import com.example.ui.theme.TextPrimary

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoterResultCard(
    item: SearchResultItem,
    isSaved: Boolean,
    onOpenSlip: (VoterRecord) -> Unit,
    onCopy: (VoterRecord) -> Unit,
    onShare: (VoterRecord) -> Unit,
    onShowFamily: (VoterRecord) -> Unit,
    onDownloadPng: (VoterRecord) -> Unit,
    onToggleBookmark: (VoterRecord) -> Unit,
    modifier: Modifier = Modifier,
) {
    val r = item.row
    val (postcode, postOffice) = BanglaUtils.extractPostInfo(r)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("voter_result_card"),
        shape = RoundedCornerShape(18.dp),
        color = Color.White,
        border = BorderStroke(1.5.dp, EmeraldSoft),
        shadowElevation = 3.dp,
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            // Top-right corner ribbon
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(width = 52.dp, height = 22.dp)
                    .clip(RoundedCornerShape(bottomStart = 16.dp))
                    .background(Brush.linearGradient(listOf(EmeraldBright, GoldBright))),
            )

            Column(modifier = Modifier.padding(14.dp)) {
                // Header: Name + Gender + Voter ID
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 42.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Text(
                        text = r.name.ifBlank { "-" },
                        style = MaterialTheme.typography.titleLarge.copy(
                            color = EmeraldPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                        ),
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (r.gender.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(EmeraldTint)
                                .border(1.dp, EmeraldPale, RoundedCornerShape(999.dp))
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = r.gender,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = EmeraldPrimary,
                                    fontWeight = FontWeight.Bold,
                                ),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(GoldPale)
                            .border(1.dp, Color(0xFFFCD34D), RoundedCornerShape(999.dp))
                            .padding(horizontal = 10.dp, vertical = 3.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Outlined.Badge, contentDescription = null, tint = GoldDark, modifier = Modifier.size(13.dp))
                            Text(
                                text = "ID: ${r.voterNo.ifBlank { "-" }}",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    color = GoldDark,
                                    fontWeight = FontWeight.Bold,
                                ),
                            )
                        }
                    }
                    if (r.sourceId.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(TealTint)
                                .border(1.dp, TealSoft, RoundedCornerShape(999.dp))
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = r.sourceId,
                                style = MaterialTheme.typography.labelSmall.copy(color = TealText),
                            )
                        }
                    }
                }

                // Match status pills
                if (item.hasN || item.hasF || item.hasM) {
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = if (item.allMatched) "✅ সব মিলেছে" else "⚠️ আংশিক মিল",
                            style = MaterialTheme.typography.labelMedium.copy(
                                color = if (item.allMatched) EmeraldPrimary else GoldDark,
                                fontWeight = FontWeight.Bold,
                            ),
                            modifier = Modifier.padding(top = 2.dp),
                        )
                        if (item.hasN) MatchPill("নাম", item.mName)
                        if (item.hasF) MatchPill("পিতা", item.mFather)
                        if (item.hasM) MatchPill("মাতা", item.mMother)
                    }
                }

                Spacer(Modifier.height(10.dp))

                InfoStrip(Icons.Outlined.Person, "পিতা / স্বামী", r.father.ifBlank { "-" })
                InfoStrip(Icons.Outlined.Person, "মাতা", r.mother.ifBlank { "-" })
                InfoStrip(Icons.Outlined.WorkOutline, "পেশা", r.occupation.ifBlank { "-" })
                InfoStrip(
                    Icons.Outlined.CalendarToday,
                    "জন্ম তারিখ",
                    if (r.age.isNotBlank()) "${r.dob.ifBlank { "-" }} (${BanglaUtils.toBnNum(r.age)} বছর)"
                    else r.dob.ifBlank { "-" },
                )

                // Location 3-pill strip
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    LocPill(
                        text = "ওয়ার্ড ${BanglaUtils.toBnNum(r.ward.ifBlank { "-" })}",
                        bg = EmeraldTint,
                        border = EmeraldPale,
                        fg = EmeraldPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    LocPill(
                        text = "কোড $postcode",
                        bg = GoldTint,
                        border = Color(0xFFFDE68A),
                        fg = GoldDark,
                        modifier = Modifier.weight(1f),
                    )
                    LocPill(
                        text = postOffice,
                        bg = TealTint,
                        border = TealSoft,
                        fg = TealText,
                        modifier = Modifier.weight(1f),
                    )
                }

                Spacer(Modifier.height(8.dp))

                // Address bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(GoldTint)
                        .border(1.dp, Color(0xFFFDE68A), RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        Icons.Outlined.Home,
                        contentDescription = null,
                        tint = GoldDark,
                        modifier = Modifier.size(16.dp).padding(top = 2.dp),
                    )
                    Text(
                        text = "ঠিকানা: ${r.address.ifBlank { "-" }}",
                        style = MaterialTheme.typography.bodySmall.copy(
                            color = SlateSoft,
                            fontWeight = FontWeight.Medium,
                            fontSize = 13.sp,
                        ),
                    )
                }

                Spacer(Modifier.height(8.dp))

                // Full slip bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White)
                        .border(1.dp, EmeraldBorder, RoundedCornerShape(12.dp))
                        .clickable { onOpenSlip(r) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Outlined.ReceiptLong, contentDescription = null, tint = EmeraldDark, modifier = Modifier.size(18.dp))
                        Text(
                            text = "সম্পূর্ণ তথ্য দেখুন",
                            style = MaterialTheme.typography.labelLarge.copy(color = TextPrimary),
                        )
                    }
                    Text(
                        text = "বিস্তারিত • PNG স্লিপ",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = TealPrimary,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                }

                Spacer(Modifier.height(10.dp))

                // Action buttons row + Star bookmark
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    FlowRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PillActionButton("কপি", Icons.Default.ContentCopy, listOf(EmeraldBright, EmeraldPrimary)) { onCopy(r) }
                        PillActionButton("শেয়ার", Icons.Default.Share, listOf(TealPrimary, TealDark)) { onShare(r) }
                        PillActionButton("পরিবার", Icons.Default.FamilyRestroom, listOf(GoldAccent, GoldDark)) { onShowFamily(r) }
                        PillActionButton("PNG", Icons.Default.Download, listOf(SlateMid, SlateDark)) { onDownloadPng(r) }
                    }

                    IconButton(
                        onClick = { onToggleBookmark(r) },
                        modifier = Modifier.testTag("bookmark_button"),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(if (isSaved) GoldPale else Color(0xFFF8FAFC))
                                .border(1.5.dp, if (isSaved) GoldBright else SlateBorder, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (isSaved) Icons.Default.Star else Icons.Outlined.StarBorder,
                                contentDescription = if (isSaved) "বুকমার্ক সরান" else "সংরক্ষণ করুন",
                                tint = if (isSaved) GoldDark else SlateMuted,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MatchPill(label: String, matched: Boolean) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (matched) Color(0xFFD1FAE5) else Color(0xFFFEE2E2))
            .border(1.dp, if (matched) EmeraldSoft else DangerBorder, RoundedCornerShape(999.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(
            text = "${if (matched) "✓" else "✗"} $label",
            style = MaterialTheme.typography.labelSmall.copy(
                color = if (matched) EmeraldPrimary else DangerDark,
                fontWeight = FontWeight.Bold,
            ),
        )
    }
}

@Composable
private fun InfoStrip(icon: ImageVector, label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(SurfaceAlt)
            .border(1.dp, Color(0xFFE6EFEC), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = TealDark,
            modifier = Modifier.size(16.dp).padding(top = 2.dp),
        )
        Column {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    color = TealPrimary,
                    fontWeight = FontWeight.Bold,
                ),
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium.copy(
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold,
                ),
            )
        }
    }
}

@Composable
private fun LocPill(
    text: String,
    bg: Color,
    border: Color,
    fg: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(11.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(11.dp))
            .padding(horizontal = 6.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(
                color = fg,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PillActionButton(
    label: String,
    icon: ImageVector,
    gradient: List<Color>,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Brush.horizontalGradient(gradient))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(14.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                color = Color.White,
                fontWeight = FontWeight.Bold,
            ),
        )
    }
}
