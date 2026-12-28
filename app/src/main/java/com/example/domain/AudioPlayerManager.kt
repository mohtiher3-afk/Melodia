package com.example.domain

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.util.Log
import com.example.service.PlaybackIslandService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

private const val TAG = "AudioPlayerManager"

enum class RepeatMode { OFF, ALL, ONE }

/** One playable item in the player's queue. */
data class PlayerTrack(
    val url: String,
    val title: String = "Melodia Track",
    val artist: String = "Melodia Studio",
    val lyrics: String = "",
    val coverPath: String? = null
)

/**
 * Pure end-of-track selection so Repeat/Shuffle behaviour is unit-testable
 * without a MediaPlayer.
 *
 * - Repeat ONE always replays the current track.
 * - Shuffle picks an unplayed track other than the current one; when every
 *   track has played it stops unless Repeat ALL starts a fresh shuffled pass.
 * - Sequential playback advances by one, wrapping only under Repeat ALL.
 * Returns null when playback should stop at the end of the queue.
 */
object PlaybackQueuePolicy {
    fun nextIndex(
        currentIndex: Int,
        queueSize: Int,
        repeatMode: RepeatMode,
        shuffle: Boolean,
        playedIndices: Set<Int> = emptySet(),
        random: Random = Random.Default
    ): Int? {
        if (queueSize <= 0 || currentIndex !in 0 until queueSize) return null
        if (repeatMode == RepeatMode.ONE) return currentIndex
        if (shuffle) {
            val unplayed = (0 until queueSize).filter { it != currentIndex && it !in playedIndices }
            if (unplayed.isNotEmpty()) return unplayed[random.nextInt(unplayed.size)]
            if (repeatMode != RepeatMode.ALL) return null
            if (queueSize == 1) return currentIndex
            val others = (0 until queueSize).filter { it != currentIndex }
            return others[random.nextInt(others.size)]
        }
        val next = currentIndex + 1
        return when {
            next < queueSize -> next
            repeatMode == RepeatMode.ALL -> 0
            else -> null
        }
    }
}

/**
 * Generation token guarding asynchronous player callbacks. Every new track
 * and every stop advances the generation; a `prepareAsync`/completion/error
 * callback captured for an older generation must not start, stop, or
 * otherwise disturb the track that superseded it.
 */
class GenerationGuard {
    private val generation = AtomicLong(0)
    fun next(): Long = generation.incrementAndGet()
    fun invalidate(): Long = generation.incrementAndGet()
    fun isCurrent(candidate: Long): Boolean = generation.get() == candidate
    fun current(): Long = generation.get()
}

class AudioPlayerManager private constructor(private val context: Context) {
    private var mediaPlayer: MediaPlayer? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /**
     * F-7: melodic playback must respect audio focus. Focus is requested when a
     * track starts and abandoned when playback stops. On loss we pause instead
     * of fighting the other app (calls, navigation, other players).
     */
    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                try {
                    mediaPlayer?.let { mp ->
                        if (mp.isPlaying) {
                            mp.pause()
                            _isPlaying.value = false
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error pausing on audio focus loss", e)
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                try {
                    mediaPlayer?.setVolume(0.2f, 0.2f)
                } catch (e: Exception) {
                    Log.e(TAG, "Error ducking volume", e)
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                try {
                    mediaPlayer?.setVolume(1f, 1f)
                } catch (e: Exception) {
                    Log.e(TAG, "Error restoring volume", e)
                }
            }
        }
    }

    private fun requestAudioFocus(): Boolean {
        val request = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build()
            )
            .setOnAudioFocusChangeListener(focusChangeListener)
            .setWillPauseWhenDucked(true)
            .build()
            .also { audioFocusRequest = it }
        return audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocus() {
        try {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } catch (e: Exception) {
            Log.e(TAG, "Error abandoning audio focus", e)
        }
    }

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _currentPosition = MutableStateFlow(0)
    val currentPosition: StateFlow<Int> = _currentPosition.asStateFlow()

    private val _duration = MutableStateFlow(0)
    val duration: StateFlow<Int> = _duration.asStateFlow()

    private val _currentUrl = MutableStateFlow<String?>(null)
    val currentUrl: StateFlow<String?> = _currentUrl.asStateFlow()

    private val _currentTitle = MutableStateFlow("Untitled Track")
    val currentTitle: StateFlow<String> = _currentTitle.asStateFlow()

    private val _currentArtist = MutableStateFlow("Melodia Studio")
    val currentArtist: StateFlow<String> = _currentArtist.asStateFlow()

    private val _currentLyrics = MutableStateFlow("")
    val currentLyrics: StateFlow<String> = _currentLyrics.asStateFlow()

    private val _currentCoverPath = MutableStateFlow<String?>(null)
    val currentCoverPath: StateFlow<String?> = _currentCoverPath.asStateFlow()

    // Shuffle/Repeat/Volume
    private val _shuffleMode = MutableStateFlow(false)
    val shuffleMode: StateFlow<Boolean> = _shuffleMode.asStateFlow()

    private val _repeatMode = MutableStateFlow(RepeatMode.OFF)
    val repeatMode: StateFlow<RepeatMode> = _repeatMode.asStateFlow()

    private val _volume = MutableStateFlow(1.0f)
    val volume: StateFlow<Float> = _volume.asStateFlow()

    private var positionJob: Job? = null

    private val generationGuard = GenerationGuard()
    @Volatile
    private var preparedGeneration: Long = -1L
    private var queue: List<PlayerTrack> = emptyList()
    private var queueIndex: Int = -1
    private val playedIndices = mutableSetOf<Int>()

    fun playTrack(
        url: String,
        title: String = "Melodia Track",
        artist: String = "Melodia Studio",
        lyrics: String = "",
        coverPath: String? = null
    ) {
        playQueue(listOf(PlayerTrack(url, title, artist, lyrics, coverPath)), 0)
    }

    /**
     * Plays [tracks] starting at [startIndex]; Repeat/Shuffle then decide
     * what happens at the end of each track. Tapping the track that is
     * already loaded toggles pause/resume (existing UI behaviour) while
     * still adopting the new queue.
     */
    fun playQueue(tracks: List<PlayerTrack>, startIndex: Int) {
        if (tracks.isEmpty() || startIndex !in tracks.indices) return
        queue = tracks
        queueIndex = startIndex
        playedIndices.clear()
        playedIndices.add(startIndex)
        val track = tracks[startIndex]
        applyTrackMetadata(track)
        if (_currentUrl.value == track.url && mediaPlayer != null) {
            PlaybackIslandService.start(context)
            togglePlayPause()
            return
        }
        playAudioInternal(track.url)
    }

    private fun applyTrackMetadata(track: PlayerTrack) {
        _currentTitle.value = track.title
        _currentArtist.value = track.artist
        _currentLyrics.value = track.lyrics
        _currentCoverPath.value = track.coverPath
    }

    fun playAudio(url: String) {
        if (_currentUrl.value == url && mediaPlayer != null) {
            PlaybackIslandService.start(context)
            togglePlayPause()
            return
        }
        // A bare URL has no queue context: it becomes a one-track queue so
        // Repeat ONE still works and Shuffle/Repeat ALL end cleanly.
        queue = listOf(
            PlayerTrack(url, _currentTitle.value, _currentArtist.value, _currentLyrics.value, _currentCoverPath.value)
        )
        queueIndex = 0
        playedIndices.clear()
        playedIndices.add(0)
        playAudioInternal(url)
    }

    private fun playAudioInternal(url: String) {
        try {
            stopAudio()
            val generation = generationGuard.next()
            // Do not start a new track while another app holds audio focus.
            if (!requestAudioFocus()) {
                Log.w(TAG, "Audio focus not granted; playback postponed")
                return
            }
            _currentUrl.value = url
            PlaybackIslandService.start(context)

            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build()
                )
                val uri = android.net.Uri.parse(url)
                if (uri.scheme == "http" || uri.scheme == "https" || uri.scheme == "content") {
                    setDataSource(context, uri)
                } else {
                    // Local file: stored paths are relative to filesDir, and
                    // legacy absolute paths may point at another device's
                    // profile, so resolve before handing to MediaPlayer.
                    val rawPath = if (uri.scheme == "file") {
                        uri.path ?: url.removePrefix("file://")
                    } else {
                        url
                    }
                    setDataSource(AppPaths.resolvePath(context, rawPath))
                }
                // Listeners are registered before prepareAsync and capture
                // this track's generation: a superseded/stopped track can
                // neither start itself nor stop its replacement.
                setOnPreparedListener { mp ->
                    if (!generationGuard.isCurrent(generation) || mediaPlayer !== mp) return@setOnPreparedListener
                    preparedGeneration = generation
                    mp.start()
                    mp.setVolume(_volume.value, _volume.value)
                    _isPlaying.value = true
                    _currentUrl.value = url
                    _duration.value = mp.duration.coerceAtLeast(0)
                    startPositionUpdates(generation)
                }
                setOnCompletionListener { mp ->
                    if (!generationGuard.isCurrent(generation) || mediaPlayer !== mp) return@setOnCompletionListener
                    onTrackCompleted(mp)
                }
                setOnErrorListener { mp, what, extra ->
                    Log.e(TAG, "MediaPlayer error: what=$what, extra=$extra")
                    if (generationGuard.isCurrent(generation) && mediaPlayer === mp) {
                        stopAudio()
                    }
                    true
                }
                prepareAsync()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to play audio stream from URL: $url", e)
            stopAudio()
        }
    }

    private fun onTrackCompleted(mp: MediaPlayer) {
        positionJob?.cancel()
        val nextIndex = PlaybackQueuePolicy.nextIndex(
            currentIndex = queueIndex,
            queueSize = queue.size,
            repeatMode = _repeatMode.value,
            shuffle = _shuffleMode.value,
            playedIndices = playedIndices
        )
        when {
            nextIndex == null -> {
                _isPlaying.value = false
                _currentPosition.value = mp.duration.coerceAtLeast(0)
            }
            nextIndex == queueIndex -> {
                // Repeat ONE (or a one-track Repeat ALL/Shuffle queue).
                try {
                    mp.seekTo(0)
                    _currentPosition.value = 0
                    mp.start()
                    _isPlaying.value = true
                    startPositionUpdates(preparedGeneration)
                } catch (e: Exception) {
                    Log.e(TAG, "Error repeating track", e)
                    _isPlaying.value = false
                }
            }
            else -> {
                if (_shuffleMode.value && _repeatMode.value == RepeatMode.ALL &&
                    playedIndices.size >= queue.size
                ) {
                    // Fresh shuffled pass.
                    playedIndices.clear()
                    playedIndices.add(queueIndex)
                }
                queueIndex = nextIndex
                playedIndices.add(nextIndex)
                val track = queue[nextIndex]
                applyTrackMetadata(track)
                playAudioInternal(track.url)
            }
        }
    }

    private fun startPositionUpdates(generation: Long) {
        positionJob?.cancel()
        positionJob = CoroutineScope(Dispatchers.Default).launch {
            while (_isPlaying.value && generationGuard.isCurrent(generation)) {
                mediaPlayer?.let { mp ->
                    if (mp.isPlaying) {
                        _currentPosition.value = mp.currentPosition
                        if (_duration.value == 0 && mp.duration > 0) {
                            _duration.value = mp.duration
                        }
                    }
                }
                delay(250)
            }
        }
    }

    fun restartTrack() {
        try {
            mediaPlayer?.let { mp ->
                mp.seekTo(0)
                _currentPosition.value = 0
                if (!_isPlaying.value) {
                    mp.start()
                    _isPlaying.value = true
                    startPositionUpdates(preparedGeneration)
                }
            } ?: run {
                _currentUrl.value?.let { url ->
                    playAudio(url)
                }
            }
        } catch (e: Exception) {
            Log.e("AudioPlayerManager", "Error restarting track", e)
        }
    }

    fun seekTo(positionMs: Int) {
        try {
            mediaPlayer?.let { mp ->
                val targetMs = positionMs.coerceIn(0, mp.duration.coerceAtLeast(0))
                mp.seekTo(targetMs)
                _currentPosition.value = targetMs
            }
        } catch (e: Exception) {
            Log.e("AudioPlayerManager", "Error seeking to $positionMs", e)
        }
    }

    /** Pauses playback. Never starts a paused track (see [togglePlayPause]). */
    fun pauseAudio() {
        try {
            mediaPlayer?.let {
                if (it.isPlaying) {
                    it.pause()
                    _isPlaying.value = false
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error pausing playback", e)
        }
    }

    /** Resumes a prepared, paused track. Never pauses a playing track. */
    fun resumeAudio() {
        try {
            mediaPlayer?.let { mp ->
                if (!mp.isPlaying && preparedGeneration >= 0 &&
                    generationGuard.isCurrent(preparedGeneration)
                ) {
                    if (_currentPosition.value >= _duration.value.coerceAtLeast(100) - 500 &&
                        _duration.value > 0
                    ) {
                        mp.seekTo(0)
                        _currentPosition.value = 0
                    }
                    mp.start()
                    _isPlaying.value = true
                    startPositionUpdates(preparedGeneration)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error resuming playback", e)
        }
    }

    /** Play/pause toggle for UI buttons and the media-session play-pause action. */
    fun togglePlayPause() {
        val mp = mediaPlayer ?: return
        try {
            when {
                mp.isPlaying -> pauseAudio()
                preparedGeneration >= 0 && generationGuard.isCurrent(preparedGeneration) -> resumeAudio()
                else -> {
                    // Still preparing: toggling cancels the pending track
                    // instead of calling start() before onPrepared.
                    stopAudio()
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error toggling playback", e)
        }
    }

    fun stopAudio() {
        // Invalidate first so any in-flight prepare/completion callback for
        // the outgoing track is ignored when it eventually fires.
        generationGuard.invalidate()
        preparedGeneration = -1L
        try {
            positionJob?.cancel()
            mediaPlayer?.apply {
                if (isPlaying) {
                    stop()
                }
                release()
            }
        } catch (e: Exception) {
            Log.e("AudioPlayerManager", "Error releasing MediaPlayer", e)
        } finally {
            mediaPlayer = null
            _isPlaying.value = false
            _currentUrl.value = null
            _currentPosition.value = 0
            _duration.value = 0
            abandonAudioFocus()
        }
    }

    fun toggleShuffle() {
        _shuffleMode.value = !_shuffleMode.value
    }

    fun toggleRepeat() {
        _repeatMode.value = when (_repeatMode.value) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
    }

    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _volume.value = clamped
        mediaPlayer?.setVolume(clamped, clamped)
    }

    companion object {
        @Volatile
        private var instance: AudioPlayerManager? = null

        fun getInstance(context: Context): AudioPlayerManager {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: AudioPlayerManager(context.applicationContext).also { instance = it }
            }
        }
    }
}

