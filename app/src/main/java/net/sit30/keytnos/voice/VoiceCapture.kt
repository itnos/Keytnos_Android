package net.sit30.keytnos.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.File
import kotlin.math.max

/**
 * Микрофон прямо в клавиатуре (VoiceCapture на iOS, где для этого нужен WebKit): AudioRecord сразу в 16 кГц моно,
 * источник VOICE_RECOGNITION (без обработки для звонков). Пока окно клавиатуры на экране, Android даёт ей права
 * «во время использования» вслед за приложением, в котором идёт ввод; само разрешение на микрофон спрашивает
 * приложение Keytnos («Жесты и голос» → «Голосовой ввод»): у клавиатуры своего окна вопроса нет.
 * Звук читается на своём потоке кусками по 50 мс и уходит в sink там же; ошибки - на главном потоке.
 */
class VoiceCapture(
    context: Context,
    private val sink: (FloatArray) -> Unit,
    private val onFailure: (Failure) -> Unit,
) {
    sealed interface Failure {
        /** Нет разрешения на микрофон. */
        data object Denied : Failure

        /** Записи нет совсем: микрофон не открылся. */
        data class Unavailable(val reason: String) : Failure

        /** Запись оборвалась: микрофон забрало другое приложение, звонок. */
        data class Interrupted(val reason: String) : Failure
    }

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var worker: Worker? = null

    val isCapturing: Boolean get() = worker != null

    fun start() {
        if (worker != null) return
        if (appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            main.post { onFailure(Failure.Denied) }
            return
        }
        worker = Worker().also { it.start() }
    }

    fun stop() {
        worker?.running = false
        worker = null
    }

    /** Поток записи: открывает микрофон, читает и закрывает его сам. */
    private inner class Worker : Thread("KeytnosVoiceMic") {
        @Volatile var running = true

        @SuppressLint("MissingPermission")  // разрешение проверено в start
        override fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val minBuffer = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuffer <= 0) return fail(Failure.Unavailable("нет записи 16 кГц"))
            val record = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, max(minBuffer, CHUNK * 2 * 8),
                )
            } catch (e: SecurityException) {
                return fail(Failure.Denied)
            } catch (e: IllegalArgumentException) {
                return fail(Failure.Unavailable(e.message ?: "микрофон"))
            }
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                return fail(Failure.Unavailable("микрофон не открылся"))
            }
            val silenced = SilenceWatch(record)
            try {
                record.startRecording()
            } catch (e: IllegalStateException) {
                record.release()
                return fail(Failure.Interrupted("микрофон занят"))
            }
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                record.release()
                return fail(Failure.Interrupted("микрофон занят"))
            }
            Log.i(VoiceEngine.TAG, "микрофон включён, $RATE Гц")
            val shorts = ShortArray(CHUNK)
            try {
                while (running) {
                    val n = record.read(shorts, 0, CHUNK)
                    if (n < 0) {
                        if (running) fail(Failure.Interrupted("ошибка записи $n"))
                        break
                    }
                    if (n == 0 || !running) continue
                    sink(FloatArray(n) { shorts[it] / 32_768f })
                }
            } finally {
                silenced.release()
                try {
                    record.stop()
                } catch (_: IllegalStateException) {
                }
                record.release()
                Log.i(VoiceEngine.TAG, "микрофон выключен")
            }
        }

        private fun fail(failure: Failure) {
            Log.e(VoiceEngine.TAG, "микрофон: $failure")
            main.post {
                if (worker === this) {  // запись ещё нужна (её не остановили раньше)
                    worker = null
                    onFailure(failure)
                }
            }
        }
    }

    /**
     * Android 10+ отдаёт пустой звук, если микрофон держит другое приложение (звонок, диктофон): в журнал,
     * чтобы тишину в записи было чем объяснить.
     */
    private inner class SilenceWatch(record: AudioRecord) {
        private val manager = appContext.getSystemService(AudioManager::class.java)
        private val callback: AudioManager.AudioRecordingCallback? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                object : AudioManager.AudioRecordingCallback() {
                    private var reported = false

                    override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                        val ours = configs.firstOrNull { it.clientAudioSessionId == record.audioSessionId } ?: return
                        if (ours.isClientSilenced != reported) {
                            reported = ours.isClientSilenced
                            Log.w(VoiceEngine.TAG, if (reported) "микрофон отдан другому приложению: звук не идёт" else "микрофон снова наш")
                        }
                    }
                }.also { manager?.registerAudioRecordingCallback(it, main) }
            } else {
                null
            }

        fun release() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && callback != null) {
                main.post { manager?.unregisterAudioRecordingCallback(callback) }
            }
        }
    }

    companion object {
        const val RATE = 16_000

        /** Кусок звука: 50 мс. */
        const val CHUNK = 800
    }
}

/**
 * Отладка без микрофона (как voice_test.wav на iOS): в отладочной сборке, если в папке приложения лежит
 * voice_test.wav (16 кГц, моно, 16 бит), запись берёт звук из него в темпе живого звука, после конца файла - тишина.
 * Путь: /sdcard/Android/data/<ID приложения>/files/voice_test.wav (adb push) или files/ приложения (run-as).
 * Звук идёт с главного потока.
 */
class VoiceFileSource private constructor(private val samples: FloatArray, private val sink: (FloatArray) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var started = 0L
    private var position = 0
    private var delivered = 0L
    private val tick = object : Runnable {
        override fun run() {
            // сколько звука положено к этому времени: кусками по 1024 (64 мс), без накопления отставания
            val due = (SystemClock.uptimeMillis() - started) * 16
            while (delivered + CHUNK <= due) {
                val end = minOf(samples.size, position + CHUNK)
                val piece = FloatArray(CHUNK)
                if (position < end) System.arraycopy(samples, position, piece, 0, end - position)
                position = end
                delivered += CHUNK
                sink(piece)
            }
            main.postDelayed(this, 16)
        }
    }

    fun start() {
        started = SystemClock.uptimeMillis()
        main.post(tick)
    }

    fun stop() {
        main.removeCallbacks(tick)
    }

    companion object {
        private const val CHUNK = 1024

        /** Файл для отладки: в папке приложения на общей памяти (adb push) или во внутренней (run-as). */
        fun testFile(context: Context): File? =
            listOfNotNull(context.getExternalFilesDir(null), context.filesDir)
                .map { File(it, "voice_test.wav") }
                .firstOrNull { it.isFile }

        fun open(file: File, sink: (FloatArray) -> Unit): VoiceFileSource? =
            parse(file.readBytes())?.let { VoiceFileSource(it, sink) }

        /** WAV PCM 16 бит, моно, 16 кГц. */
        private fun parse(bytes: ByteArray): FloatArray? {
            fun u32(i: Int) = (bytes[i].toInt() and 0xFF) or ((bytes[i + 1].toInt() and 0xFF) shl 8) or
                ((bytes[i + 2].toInt() and 0xFF) shl 16) or ((bytes[i + 3].toInt() and 0xFF) shl 24)
            fun u16(i: Int) = (bytes[i].toInt() and 0xFF) or ((bytes[i + 1].toInt() and 0xFF) shl 8)
            fun tag(i: Int) = String(bytes, i, 4, Charsets.US_ASCII)
            if (bytes.size < 12 || tag(0) != "RIFF" || tag(8) != "WAVE") return null
            var i = 12
            var channels = 0
            var rate = 0
            var bits = 0
            while (i + 8 <= bytes.size) {
                val id = tag(i)
                val size = u32(i + 4)
                val body = i + 8
                if (id == "fmt " && body + 16 <= bytes.size) {
                    channels = u16(body + 2)
                    rate = u32(body + 4)
                    bits = u16(body + 14)
                } else if (id == "data" && channels == 1 && rate == 16_000 && bits == 16) {
                    val end = minOf(bytes.size, body + size)
                    val out = FloatArray((end - body) / 2)
                    for (k in out.indices) out[k] = u16(body + 2 * k).toShort() / 32_768f
                    return out
                }
                if (size < 0) return null
                i = body + size + (size and 1)
            }
            return null
        }
    }
}
