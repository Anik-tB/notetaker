package com.anik.notetaker.audio

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import com.anik.notetaker.data.Repository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class StrokeTimestamp(val pageId: Long, val itemId: Long, val offsetMs: Long)

data class AudioSessionInfo(
    val id: String,
    val audioFileName: String,
    val createdAt: Long,
    val durationMs: Long,
    val events: List<StrokeTimestamp>
)

data class AudioState(
    val isRecording: Boolean = false,
    val recordDurationMs: Long = 0L,
    val isPlaying: Boolean = false,
    val playPositionMs: Long = 0L,
    val playDurationMs: Long = 0L,
    val activeSession: AudioSessionInfo? = null,
    val sessions: List<AudioSessionInfo> = emptyList(),
)

class AudioSyncManager(
    private val context: Context,
    private val repo: Repository,
    private val notebookId: Long,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(AudioState())
    val state: StateFlow<AudioState> = _state.asStateFlow()

    private var recorder: MediaRecorder? = null
    private var player: MediaPlayer? = null
    private var recordStartTime = 0L
    private var currentRecordingFile: File? = null
    private var recordedEvents = ArrayList<StrokeTimestamp>()
    private var tickerJob: Job? = null

    init {
        loadSessions()
    }

    fun loadSessions() {
        scope.launch(Dispatchers.IO) {
            val dir = repo.audioDir(notebookId)
            val jsonFiles = dir.listFiles { _, name -> name.endsWith(".json") } ?: emptyArray()
            val list = jsonFiles.mapNotNull { file ->
                runCatching {
                    val root = JSONObject(file.readText(Charsets.UTF_8))
                    val id = root.getString("id")
                    val audioFile = root.getString("file")
                    val createdAt = root.getLong("createdAt")
                    val durationMs = root.getLong("durationMs")
                    val evArray = root.getJSONArray("events")
                    val events = (0 until evArray.length()).map { i ->
                        val obj = evArray.getJSONObject(i)
                        StrokeTimestamp(
                            pageId = obj.getLong("pageId"),
                            itemId = obj.getLong("itemId"),
                            offsetMs = obj.getLong("offsetMs")
                        )
                    }
                    AudioSessionInfo(id, audioFile, createdAt, durationMs, events)
                }.getOrNull()
            }.sortedByDescending { it.createdAt }

            _state.value = _state.value.copy(
                sessions = list,
                activeSession = _state.value.activeSession ?: list.firstOrNull()
            )
        }
    }

    fun startRecording(): Boolean {
        if (_state.value.isRecording) return true
        stopPlayback()

        val sessionId = "rec_${System.currentTimeMillis()}"
        val audioFile = repo.audioFile(notebookId, "$sessionId.m4a")
        currentRecordingFile = audioFile
        recordedEvents.clear()
        recordStartTime = System.currentTimeMillis()

        return runCatching {
            @Suppress("DEPRECATION")
            val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                MediaRecorder()
            }
            mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioEncodingBitRate(96000)
            mr.setAudioSamplingRate(44100)
            mr.setOutputFile(audioFile.absolutePath)
            mr.prepare()
            mr.start()
            recorder = mr

            _state.value = _state.value.copy(isRecording = true, recordDurationMs = 0L)
            startTicker()
            true
        }.getOrElse {
            recorder?.release()
            recorder = null
            false
        }
    }

    fun recordStroke(pageId: Long, itemId: Long) {
        if (!_state.value.isRecording) return
        val offset = System.currentTimeMillis() - recordStartTime
        synchronized(recordedEvents) {
            recordedEvents.add(StrokeTimestamp(pageId, itemId, offset))
        }
    }

    fun stopRecording() {
        if (!_state.value.isRecording) return
        tickerJob?.cancel()
        val duration = System.currentTimeMillis() - recordStartTime

        runCatching {
            recorder?.stop()
            recorder?.release()
        }
        recorder = null

        val audioFile = currentRecordingFile
        if (audioFile != null && audioFile.exists() && duration > 1000) {
            val sessionId = audioFile.nameWithoutExtension
            val jsonFile = repo.audioFile(notebookId, "$sessionId.json")
            val root = JSONObject().apply {
                put("id", sessionId)
                put("file", audioFile.name)
                put("createdAt", recordStartTime)
                put("durationMs", duration)
                val arr = JSONArray()
                synchronized(recordedEvents) {
                    for (ev in recordedEvents) {
                        arr.put(JSONObject().apply {
                            put("pageId", ev.pageId)
                            put("itemId", ev.itemId)
                            put("offsetMs", ev.offsetMs)
                        })
                    }
                }
                put("events", arr)
            }
            scope.launch(Dispatchers.IO) {
                runCatching { jsonFile.writeText(root.toString(2), Charsets.UTF_8) }
                loadSessions()
            }
        }

        _state.value = _state.value.copy(isRecording = false, recordDurationMs = 0L)
    }

    fun playSession(session: AudioSessionInfo) {
        stopPlayback()
        val file = repo.audioFile(notebookId, session.audioFileName)
        if (!file.exists()) return

        runCatching {
            val mp = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                prepare()
                setOnCompletionListener {
                    stopPlayback()
                }
            }
            player = mp
            mp.start()
            _state.value = _state.value.copy(
                isPlaying = true,
                activeSession = session,
                playPositionMs = 0L,
                playDurationMs = mp.duration.toLong()
            )
            startTicker()
        }
    }

    fun pausePlayback() {
        player?.let { mp ->
            if (mp.isPlaying) {
                mp.pause()
                _state.value = _state.value.copy(isPlaying = false)
            }
        }
    }

    fun resumePlayback() {
        player?.let { mp ->
            if (!mp.isPlaying) {
                mp.start()
                _state.value = _state.value.copy(isPlaying = true)
                startTicker()
            }
        } ?: _state.value.activeSession?.let { playSession(it) }
    }

    fun seekTo(positionMs: Long) {
        player?.seekTo(positionMs.toInt())
        _state.value = _state.value.copy(playPositionMs = positionMs)
    }

    fun seekToStroke(itemId: Long): Boolean {
        val session = _state.value.activeSession ?: _state.value.sessions.firstOrNull() ?: return false
        val ev = session.events.firstOrNull { it.itemId == itemId } ?: return false
        if (player == null || _state.value.activeSession?.id != session.id) {
            playSession(session)
        }
        seekTo(ev.offsetMs)
        return true
    }

    fun stopPlayback() {
        tickerJob?.cancel()
        runCatching {
            player?.stop()
            player?.release()
        }
        player = null
        _state.value = _state.value.copy(isPlaying = false, playPositionMs = 0L)
    }

    /** Dismiss the audio playback/recording bar completely. */
    fun dismissAudioBar() {
        if (_state.value.isRecording) {
            stopRecording()
        }
        stopPlayback()
        _state.value = _state.value.copy(
            isPlaying = false,
            isRecording = false,
            activeSession = null,
            playPositionMs = 0L
        )
    }

    fun selectSession(session: AudioSessionInfo) {
        if (_state.value.activeSession?.id != session.id) {
            stopPlayback()
            _state.value = _state.value.copy(
                activeSession = session,
                playDurationMs = session.durationMs,
                playPositionMs = 0L
            )
        }
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
                if (_state.value.isRecording) {
                    val dur = System.currentTimeMillis() - recordStartTime
                    _state.value = _state.value.copy(recordDurationMs = dur)
                    delay(300)
                } else if (_state.value.isPlaying) {
                    val pos = player?.currentPosition?.toLong() ?: 0L
                    _state.value = _state.value.copy(playPositionMs = pos)
                    delay(100)
                } else {
                    break
                }
            }
        }
    }

    fun release() {
        stopRecording()
        stopPlayback()
    }
}
