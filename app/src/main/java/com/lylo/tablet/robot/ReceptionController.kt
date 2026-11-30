package com.lylo.tablet.robot

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.lylo.tablet.data.Brand
import com.lylo.tablet.data.LocalPrefs
import com.lylo.tablet.data.model.TranscriptMessage
import com.lylo.tablet.data.model.TranscriptSender
import com.lylo.tablet.data.remote.ApiClient
import com.lylo.tablet.data.remote.StartSessionRequest
import io.livekit.android.LiveKit
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.room.Room
import io.livekit.android.room.track.DataPublishReliability
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

private const val TAG = "Reception"
/** Fenêtre d'écoute locale (gratuite) après le message d'accueil. */
private const val LOCAL_LISTEN_MS = 6_000L
/** Personne perdue par le suivi du regard : délai avant de couper la conversation. */
private const val PERSON_LOST_GRACE_MS = 10_000L
/** Garde-fou côté tablette (l'agent coupe aussi à 3 min). */
private const val MAX_CONVERSATION_MS = 190_000L
/** Plafond de conversations payantes par heure glissante. */
private const val MAX_SESSIONS_PER_HOUR = 20

/**
 * Mode réception (Configuration du robot) : quand une personne est accueillie, écoute locale
 * gratuite ; à sa première phrase, ouverture d'une session vocale légère `mode=reception`
 * (sans avatar, sans quiz, sans décompte de crédit) sur sa propre Room LiveKit.
 * Fermée au départ de la personne, au silence (côté agent), au plafond de durée, ou avant
 * le lancement du quiz ([stopForQuiz]) : jamais deux agents en même temps.
 */
object ReceptionController {
    enum class State { OFF, IDLE, LISTENING_LOCAL, CONNECTING, CONVERSING }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var appContext: Context
    private lateinit var prefs: LocalPrefs
    private var gate: LocalSpeechGate? = null

    @Volatile var enabled = false
        private set

    private val _state = MutableStateFlow(State.OFF)
    val state: StateFlow<State> = _state.asStateFlow()

    /** Transcription de la conversation en cours (bulle d'aperçu, voir ReceptionOverlay). */
    private val _transcripts = MutableStateFlow<List<TranscriptMessage>>(emptyList())
    val transcripts: StateFlow<List<TranscriptMessage>> = _transcripts.asStateFlow()

    val agentName: String
        get() = if (::prefs.isInitialized && prefs.getString(LocalPrefs.KEY_PERSONA) == "male") "Florian" else "Rose"

    private fun upsertTranscript(msg: TranscriptMessage) {
        val list = _transcripts.value
        val idx = list.indexOfFirst { it.id == msg.id }
        _transcripts.value = if (idx >= 0) {
            list.toMutableList().also { it[idx] = it[idx].copy(text = msg.text) }
        } else list + msg
    }

    private var room: Room? = null
    private var sessionId: String? = null
    private var sessionJob: Job? = null
    private var lostJob: Job? = null
    private val sessionStarts = ArrayDeque<Long>()

    fun init(context: Context) {
        appContext = context.applicationContext
        prefs = LocalPrefs(appContext)
        gate = LocalSpeechGate(appContext)
        enabled = prefs.getString(LocalPrefs.KEY_RECEPTION_ENABLED) == "true"
        _state.value = if (enabled) State.IDLE else State.OFF
    }

    fun setEnabled(context: Context, value: Boolean) {
        enabled = value
        LocalPrefs(context).putString(LocalPrefs.KEY_RECEPTION_ENABLED, value.toString())
        if (value) {
            if (_state.value == State.OFF) _state.value = State.IDLE
        } else {
            stop("disabled")
            _state.value = State.OFF
        }
        RobotAgent.refresh()
    }

    /** Prêt à accueillir quelqu'un (pas déjà en écoute / en conversation). */
    fun canEngage(): Boolean = enabled && !RobotAgent.isRobotAi && _state.value == State.IDLE

    /** Message d'accueil terminé : on écoute si la personne répond. */
    fun onPersonEngaged(language: String) = scope.launch {
        if (!canEngage() || !RobotMode.enabled.value) return@launch
        lostJob?.cancel()
        val g = gate
        if (g == null || !g.isAvailable) {
            // Pas de reconnaissance locale sur l'appareil : session directe, bornée par le
            // silence côté agent (~20 s), le cooldown d'accueil et le plafond horaire.
            Log.w(TAG, "SpeechRecognizer indisponible — ouverture directe")
            openSession(language, firstUtterance = null)
            return@launch
        }
        _state.value = State.LISTENING_LOCAL
        g.listen(language, LOCAL_LISTEN_MS) { text ->
            if (_state.value != State.LISTENING_LOCAL) return@listen
            if (text == null) {
                Log.d(TAG, "Pas de réponse — retour au repos")
                _state.value = State.IDLE
            } else {
                Log.d(TAG, "Réponse locale : $text")
                scope.launch { openSession(language, text) }
            }
        }
    }

    /** Le suivi du regard a perdu la personne. */
    fun onPersonLost() {
        if (_state.value == State.IDLE || _state.value == State.OFF) return
        lostJob?.cancel()
        lostJob = scope.launch {
            delay(PERSON_LOST_GRACE_MS)
            stop("person_lost")
        }
    }

    /** Appelé juste avant d'ouvrir la session quiz. */
    fun stopForQuiz() = stop("quiz_start")

    fun stop(reason: String) {
        scope.launch {
            lostJob?.cancel()
            gate?.cancel()
            sessionJob?.cancel()
            sessionJob = null
            room?.let { r ->
                Log.d(TAG, "Fermeture ($reason)")
                runCatching {
                    r.localParticipant.publishData(
                        """{"type":"reception_stop"}""".toByteArray(),
                        DataPublishReliability.RELIABLE,
                        "control",
                    )
                }
                r.disconnect()
                r.release()
            }
            room = null
            sessionId?.let { id -> scope.launch(Dispatchers.IO) { runCatching { ApiClient.service.deleteSession(id) } } }
            sessionId = null
            _state.value = if (enabled) State.IDLE else State.OFF
        }
    }

    @OptIn(io.livekit.android.annotations.Beta::class)
    private suspend fun openSession(language: String, firstUtterance: String?) {
        val now = SystemClock.elapsedRealtime()
        while (sessionStarts.isNotEmpty() && now - sessionStarts.first() > 3_600_000L) sessionStarts.removeFirst()
        if (sessionStarts.size >= MAX_SESSIONS_PER_HOUR) {
            Log.w(TAG, "Plafond horaire atteint — pas de session")
            _state.value = State.IDLE
            return
        }
        sessionStarts.addLast(now)
        _state.value = State.CONNECTING
        _transcripts.value = firstUtterance?.let {
            listOf(TranscriptMessage(id = "local-first", sender = TranscriptSender.USER, text = it, timestamp = System.currentTimeMillis()))
        } ?: emptyList()

        val voiceGender = if (prefs.getString(LocalPrefs.KEY_PERSONA) == "male") "male" else "female"
        val res = runCatching {
            ApiClient.service.startSession(
                StartSessionRequest(
                    language = language,
                    voiceGender = voiceGender,
                    questionCount = 1,
                    mode = "reception",
                    inputMode = "voice",
                    brand = Brand.active.id,
                    avatar = false,
                )
            )
        }.getOrNull()
        val body = res?.body()
        if (_state.value != State.CONNECTING) return // coupé entre-temps
        if (res == null || !res.isSuccessful || body == null) {
            Log.w(TAG, "Création de session impossible (code=${res?.code()})")
            _state.value = State.IDLE
            return
        }
        sessionId = body.sessionId

        val r = LiveKit.create(appContext = appContext)
        room = r
        sessionJob = scope.launch {
            launch {
                r.events.collect { event ->
                    when (event) {
                        is RoomEvent.ParticipantConnected -> {
                            // L'agent a rejoint : on lui passe la phrase captée localement.
                            if (firstUtterance != null) {
                                val payload = JSONObject()
                                    .put("type", "reception_first_utterance")
                                    .put("text", firstUtterance)
                                    .toString()
                                runCatching {
                                    r.localParticipant.publishData(
                                        payload.toByteArray(), DataPublishReliability.RELIABLE, "control",
                                    )
                                }
                            }
                        }
                        is RoomEvent.TranscriptionReceived -> event.transcriptionSegments.forEach { seg ->
                            val sender = if (event.participant?.sid == r.localParticipant.sid) TranscriptSender.USER else TranscriptSender.AGENT
                            upsertTranscript(TranscriptMessage(id = seg.id, sender = sender, text = seg.text, timestamp = seg.firstReceivedTime))
                        }
                        is RoomEvent.ParticipantDisconnected,
                        is RoomEvent.Disconnected -> stop("agent_left")
                        else -> Unit
                    }
                }
            }
            launch {
                delay(MAX_CONVERSATION_MS)
                stop("max_duration")
            }
            try {
                r.connect(url = body.livekitUrl, token = body.token)
                r.localParticipant.setMicrophoneEnabled(true)
                _state.value = State.CONVERSING
                Log.d(TAG, "Conversation ouverte session=${body.sessionId}")
            } catch (e: Exception) {
                Log.w(TAG, "Connexion LiveKit impossible", e)
                stop("connect_failed")
            }
        }
    }
}
