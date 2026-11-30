package com.lylo.tablet.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.lylo.tablet.R
import com.lylo.tablet.i18n.LocalStringResolver
import com.lylo.tablet.robot.ReceptionController
import com.lylo.tablet.ui.theme.LyloPrimary

/**
 * Aperçu de la conversation d'accueil (mode réception) : bulle en bas à droite qui ouvre
 * le même TranscriptPanel que la session vocale. Visible seulement pendant une conversation.
 */
@Composable
fun ReceptionOverlay() {
    val state by ReceptionController.state.collectAsState()
    val transcripts by ReceptionController.transcripts.collectAsState()
    val active = state == ReceptionController.State.CONNECTING || state == ReceptionController.State.CONVERSING
    var open by remember { mutableStateOf(false) }
    LaunchedEffect(active) { if (!active) open = false }
    if (!active) return

    val strings = LocalStringResolver.current
    Box(modifier = Modifier.fillMaxSize()) {
        TranscriptPanel(
            open = open,
            transcripts = transcripts,
            agentName = ReceptionController.agentName,
            onToggle = { open = !open },
            modifier = Modifier.align(Alignment.CenterEnd),
        )
        FloatingActionButton(
            onClick = { open = !open },
            shape = CircleShape,
            containerColor = LyloPrimary,
            contentColor = Color.White,
            modifier = Modifier.align(Alignment.BottomEnd).padding(24.dp).size(64.dp),
        ) {
            Icon(
                if (open) Icons.Default.Close else Icons.Default.Chat,
                contentDescription = strings.get(R.string.transcript_title),
            )
        }
    }
}
