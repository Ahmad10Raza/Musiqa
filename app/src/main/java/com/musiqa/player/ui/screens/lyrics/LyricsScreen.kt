package com.musiqa.player.ui.screens.lyrics

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PictureInPicture
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.musiqa.player.audio.PlayerController
import com.musiqa.player.lyrics.FloatingLyricService
import com.musiqa.player.lyrics.LrcParser
import com.musiqa.player.lyrics.LyricLine
import com.musiqa.player.lyrics.MultiLevelLyricsFetcher
import com.musiqa.player.ui.theme.CrimsonPrimary
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val currentSong by PlayerController.currentSong.collectAsState()
    val currentPosition by PlayerController.currentPosition.collectAsState()
    val liveDuration by PlayerController.duration.collectAsState()

    var lyrics by remember { mutableStateOf<List<LyricLine>>(emptyList()) }
    var isLoadingLyrics by remember { mutableStateOf(false) }
    var showEditQueryDialog by remember { mutableStateOf(false) }
    var customTitle by remember(currentSong?.id) { mutableStateOf(currentSong?.title ?: "") }
    var customArtist by remember(currentSong?.id) { mutableStateOf(currentSong?.artist ?: "") }
    val coroutineScope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    fun triggerLyricsFetch(title: String, artist: String) {
        val song = currentSong ?: return
        coroutineScope.launch {
            isLoadingLyrics = true
            val durationSec = if (liveDuration > 0) liveDuration / 1000 else song.duration / 1000
            val videoId = if (song.uri.toString().startsWith("online://")) {
                song.uri.toString().removePrefix("online://")
            } else if (song.path.startsWith("online://")) {
                song.path.removePrefix("online://")
            } else null

            lyrics = MultiLevelLyricsFetcher.fetchLyrics(
                songPath = song.path,
                trackTitle = title,
                artistName = artist,
                durationSec = durationSec,
                videoId = videoId
            )
            isLoadingLyrics = false
        }
    }

    LaunchedEffect(currentSong?.id, liveDuration) {
        val song = currentSong
        if (song != null) {
            customTitle = song.title
            customArtist = song.artist
            triggerLyricsFetch(song.title, song.artist)
        } else {
            lyrics = emptyList()
            isLoadingLyrics = false
        }
    }

    val activeIndex = remember(currentPosition, lyrics) {
        LrcParser.getActiveIndex(lyrics, currentPosition)
    }

    // Auto-scroll to active lyric
    LaunchedEffect(activeIndex) {
        if (activeIndex in lyrics.indices) {
            listState.animateScrollToItem((activeIndex - 2).coerceAtLeast(0))
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(currentSong?.title ?: "Lyrics", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text(currentSong?.artist ?: "", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { showEditQueryDialog = true }) {
                        Icon(
                            Icons.Default.Edit,
                            contentDescription = "Search custom lyrics",
                            tint = Color.White
                        )
                    }
                    // Floating desktop lyric toggle
                    IconButton(onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                            context.startActivity(intent)
                        } else {
                            val serviceIntent = Intent(context, FloatingLyricService::class.java)
                            context.startService(serviceIntent)
                        }
                    }) {
                        Icon(
                            Icons.Default.PictureInPicture,
                            contentDescription = "Desktop Lyrics",
                            tint = CrimsonPrimary
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
        modifier = modifier.fillMaxSize()
    ) { padding ->
        if (isLoadingLyrics) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = CrimsonPrimary)
                    Spacer(modifier = Modifier.height(12.dp))
                    Text("Searching lyrics across multiple sources...", color = Color.Gray, fontSize = 13.sp)
                }
            }
        } else if (lyrics.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "No lyrics found",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Try editing the song title or artist name if this track has extra labels.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.Gray,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(
                        onClick = { showEditQueryDialog = true },
                        colors = ButtonDefaults.buttonColors(containerColor = CrimsonPrimary)
                    ) {
                        Text("Edit Title & Retry", color = Color.White)
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 24.dp),
                contentPadding = PaddingValues(vertical = 120.dp)
            ) {
                itemsIndexed(lyrics) { index, line ->
                    val isActive = index == activeIndex
                    val textColor by animateColorAsState(
                        targetValue = if (isActive) CrimsonPrimary else Color(0x66FFFFFF),
                        label = "lyric_color"
                    )
                    val fontSize = if (isActive) 22.sp else 16.sp
                    val fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal

                    Text(
                        text = line.text,
                        fontSize = fontSize,
                        fontWeight = fontWeight,
                        color = textColor,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 14.dp)
                            .clickable {
                                PlayerController.seekTo(line.timeMs)
                            }
                    )
                }
            }
        }
    }

    if (showEditQueryDialog) {
        AlertDialog(
            onDismissRequest = { showEditQueryDialog = false },
            title = { Text("Search Lyrics") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = customTitle,
                        onValueChange = { customTitle = it },
                        label = { Text("Song Title") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = customArtist,
                        onValueChange = { customArtist = it },
                        label = { Text("Artist Name") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showEditQueryDialog = false
                        triggerLyricsFetch(customTitle, customArtist)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CrimsonPrimary)
                ) {
                    Text("Search", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showEditQueryDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}
