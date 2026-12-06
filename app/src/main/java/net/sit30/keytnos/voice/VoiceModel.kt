package net.sit30.keytnos.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread

/**
 * Голосовой движок tinyasr: файлы модели, где они лежат, скачаны ли (VoiceModel.swift на iOS).
 * Модель не входит в сборку: она качается при первом включении голосового ввода из релиза репозитория Keytnos_iOS
 * (копия моделей tinyasr с зафиксированного коммита, файлы без изменений) - с того же адреса, что у iPhone, - и
 * сверяется по размеру и SHA-256. Лежит в noBackupFilesDir приложения: клавиатура и приложение - один процесс,
 * в резервную копию файлы не попадают (скачаются снова). Это единственное место, где клавиатура ходит в сеть.
 */
object VoiceModel {
    class ModelFile(
        /** Имя файла после распаковки. */
        val name: String,
        /** Размер и SHA-256 после распаковки. */
        val size: Long,
        val sha256: String,
        /** Размер .gz в релизе: по нему считается загрузка. */
        val gzipSize: Long,
    ) {
        val url: String get() = BASE_URL + name + ".gz"
    }

    /** Коммит tinyasr, с которого взяты модели; тот же, что в ThirdParty/TinyASR/fetch.sh. */
    const val COMMIT = "074a32767c4e9a1088355399156372b38ee09354"

    /**
     * Релиз voice-model-<7 знаков коммита> в github.com/itnos/Keytnos_iOS: файлы .gz из models/ tinyasr этого коммита.
     * Новый коммит - новый релиз с его моделями, иначе загрузка не найдёт файлы.
     */
    val BASE_URL = "https://github.com/itnos/Keytnos_iOS/releases/download/voice-model-${COMMIT.take(7)}/"

    /** Распознавание: английский, русский, украинский, int4. */
    val asr = ModelFile(
        "en-ru-uk.tzf", 38_257_705,
        "78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69", 33_400_935,
    )

    /** Silero VAD: где речь, где тишина. */
    val vad = ModelFile(
        "silero_vad.onnx", 2_204_103,
        "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31", 1_936_861,
    )

    /** Маленький первым: обрыв на нём дешевле. */
    val files = listOf(vad, asr)
    val downloadSize: Long get() = files.sumOf { it.gzipSize }

    /** noBackupFilesDir/voice: всё голосовое, в том числе старые версии движка. */
    fun rootFolder(context: Context): File = File(context.noBackupFilesDir, "voice")

    /** Папка этой версии движка. */
    fun folder(context: Context): File = File(rootFolder(context), COMMIT.take(7))

    fun fileOf(context: Context, file: ModelFile): File = File(folder(context), file.name)

    fun isInstalled(context: Context, file: ModelFile): Boolean = fileOf(context, file).length() == file.size

    /** Движок скачан: оба файла на месте и нужного размера (SHA-256 сверяется при установке). */
    fun isInstalled(context: Context): Boolean = files.all { isInstalled(context, it) }

    /** Сколько места занимает всё голосовое (движок и недокачанное). */
    fun usedBytes(context: Context): Long =
        rootFolder(context).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** Удалить движок и недокачанное (экран «Голосовой ввод» в приложении). Скачается снова при следующем включении. */
    fun remove(context: Context) {
        val root = rootFolder(context)
        if (root.exists() && !root.deleteRecursively()) throw VoiceModelException(VoiceModelException.Kind.DISK, "не удалось удалить ${root.name}")
    }

    fun megabytes(bytes: Long): Int = Math.round(bytes / 1_048_576.0).toInt()

    /**
     * Распаковывает .gz в destination кусками по 256 КБ (весь файл в памяти не держит), по ходу считает SHA-256
     * и сверяет размер и сумму с file. Контрольную сумму самого gzip проверяет GZIPInputStream.
     */
    fun gunzip(source: File, destination: File, file: ModelFile, cancelled: () -> Boolean = { false }) {
        destination.delete()
        val digest = MessageDigest.getInstance("SHA-256")
        var written = 0L
        try {
            GZIPInputStream(FileInputStream(source), 1 shl 16).use { input ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(1 shl 18)
                    while (true) {
                        if (cancelled()) throw VoiceModelException(VoiceModelException.Kind.CANCELLED)
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (n == 0) continue
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        written += n
                    }
                    output.fd.sync()
                }
            }
        } catch (e: VoiceModelException) {
            throw e
        } catch (e: IOException) {
            // ZipException (испорченный gzip) - тоже IOException; нехватку места выдаёт сообщение ENOSPC
            val text = e.message ?: e.toString()
            if (text.contains("ENOSPC") || text.contains("No space")) {
                throw VoiceModelException(VoiceModelException.Kind.DISK, text)
            }
            throw VoiceModelException(VoiceModelException.Kind.BAD_FILE, "${file.name}: $text")
        }
        val sum = digest.digest().joinToString("") { "%02x".format(it) }
        if (written != file.size || sum != file.sha256) {
            throw VoiceModelException(VoiceModelException.Kind.BAD_FILE, "${file.name}: $written байт, сумма не та")
        }
    }
}

/** Почему движок не скачался или не встал на место. */
class VoiceModelException(val kind: Kind, val detail: String = "") : Exception(detail) {
    enum class Kind { NETWORK, BAD_FILE, DISK, CANCELLED }

    override val message: String
        get() = when (kind) {
            Kind.NETWORK -> "Нет сети: $detail"
            Kind.BAD_FILE -> "Файл движка повреждён: $detail"
            Kind.DISK -> "Не хватает места: $detail"
            Kind.CANCELLED -> "Загрузка прервана"
        }
}

/**
 * Скачивает и ставит движок (VoiceModelDownloader на iOS). Один на процесс: клавиатура и экран «Голосовой ввод» видят
 * одну и ту же загрузку. .gz пишется на диск по мере прихода и докачивается после обрыва (Range), распаковка
 * и проверка - когда файл пришёл целиком. Готовые файлы переименовываются на место атомарно.
 * Всё, кроме самой загрузки, - на главном потоке; слушатели зовутся там же.
 */
object VoiceModelDownloader {
    class Progress(
        val received: Long,
        val total: Long,
        /** Сколько ещё секунд, если скорость уже известна. */
        val secondsLeft: Double?,
        /** Скачано, идёт распаковка и проверка. */
        val installing: Boolean,
    )

    interface Listener {
        fun downloadProgressed(progress: Progress)

        /** error - null, если движок скачан и стоит на месте. */
        fun downloadFinished(error: VoiceModelException?)
    }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<Listener>()

    /** Идёт загрузка (главный поток). */
    var isRunning = false
        private set

    /** Последний ход загрузки, пока она идёт (для экрана, открытого посреди загрузки). */
    var lastProgress: Progress? = null
        private set

    @Volatile private var cancelRequested = false
    @Volatile private var connection: HttpURLConnection? = null

    fun addListener(listener: Listener) {
        listeners.add(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun start(context: Context) {
        if (isRunning) return
        isRunning = true
        cancelRequested = false
        lastProgress = Progress(0, VoiceModel.downloadSize, null, false)
        val app = context.applicationContext
        thread(name = "KeytnosVoiceModel") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            val error = try {
                Work(app).run()
                null
            } catch (e: VoiceModelException) {
                e
            } catch (e: Throwable) {
                VoiceModelException(VoiceModelException.Kind.DISK, e.message ?: e.toString())
            }
            if (error != null && error.kind != VoiceModelException.Kind.CANCELLED) {
                Log.e(VoiceEngine.TAG, "загрузка не удалась: ${error.message}")
            }
            main.post {
                isRunning = false
                lastProgress = null
                for (listener in listeners.toList()) listener.downloadFinished(error)
            }
        }
    }

    /** Остановить загрузку: скачанное остаётся и докачается в следующий раз. */
    fun cancel() {
        if (!isRunning) return
        cancelRequested = true
        thread(name = "KeytnosVoiceModelCancel") { connection?.disconnect() }  // disconnect с главного потока - сеть
    }

    private fun publish(progress: Progress) {
        main.post {
            if (!isRunning) return@post
            lastProgress = progress
            for (listener in listeners.toList()) listener.downloadProgressed(progress)
        }
    }

    /** Одна загрузка: файлы по очереди, на своём потоке. */
    private class Work(private val context: Context) {
        private var doneBytes = 0L
        private var received = 0L
        private var speed = 0.0
        private var lastTime = 0L
        private var lastBytes = 0L

        fun run() {
            val folder = VoiceModel.folder(context)
            if (!folder.isDirectory && !folder.mkdirs()) {
                throw VoiceModelException(VoiceModelException.Kind.DISK, "не создать папку ${folder.name}")
            }
            for (file in VoiceModel.files) {
                doneBytes = VoiceModel.files.filter { VoiceModel.isInstalled(context, it) }.sumOf { it.gzipSize }
                if (VoiceModel.isInstalled(context, file)) continue
                checkCancelled()
                val part = File(folder, file.name + ".gz.part")
                download(file, part)
                install(file, part)
            }
        }

        private fun checkCancelled() {
            if (cancelRequested) throw VoiceModelException(VoiceModelException.Kind.CANCELLED)
        }

        private fun download(file: VoiceModel.ModelFile, part: File) {
            received = if (part.exists()) part.length() else 0
            if (received > file.gzipSize) {  // чужой или испорченный хвост
                part.delete()
                received = 0
            }
            if (received == file.gzipSize) return
            Log.i(VoiceEngine.TAG, "качаю ${file.name} с $received байт")
            tick(false)
            val http = try {
                (URL(file.url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = true
                    setRequestProperty("Accept-Encoding", "identity")
                    if (received > 0) setRequestProperty("Range", "bytes=$received-")
                }
            } catch (e: IOException) {
                throw VoiceModelException(VoiceModelException.Kind.NETWORK, e.message ?: e.toString())
            }
            connection = http
            try {
                checkCancelled()
                val code = try {
                    http.responseCode
                } catch (e: IOException) {
                    checkCancelled()
                    throw VoiceModelException(VoiceModelException.Kind.NETWORK, e.message ?: e.toString())
                }
                when (code) {
                    HttpURLConnection.HTTP_PARTIAL -> Unit
                    HttpURLConnection.HTTP_OK -> if (received > 0) {  // сервер не стал докачивать: файл заново
                        RandomAccessFile(part, "rw").use { it.setLength(0) }
                        received = 0
                    }
                    416 -> {  // недокачанный кусок не подходит серверу: в следующий раз заново
                        part.delete()
                        throw VoiceModelException(VoiceModelException.Kind.NETWORK, "ответ 416")
                    }
                    else -> throw VoiceModelException(VoiceModelException.Kind.NETWORK, "ответ $code")
                }
                try {
                    http.inputStream.use { input ->
                        FileOutputStream(part, true).use { output ->
                            val buffer = ByteArray(1 shl 16)
                            while (true) {
                                checkCancelled()
                                val n = input.read(buffer)
                                if (n < 0) break
                                output.write(buffer, 0, n)
                                received += n
                                tick(false)
                            }
                        }
                    }
                } catch (e: IOException) {
                    checkCancelled()
                    val text = e.message ?: e.toString()
                    if (text.contains("ENOSPC") || text.contains("No space")) {
                        throw VoiceModelException(VoiceModelException.Kind.DISK, text)
                    }
                    throw VoiceModelException(VoiceModelException.Kind.NETWORK, text)
                }
            } finally {
                connection = null
                http.disconnect()
            }
            if (received != file.gzipSize) {
                throw VoiceModelException(VoiceModelException.Kind.NETWORK, "пришло $received из ${file.gzipSize} байт")
            }
        }

        /** Распаковка и проверка; хороший файл встаёт на место, плохой удаляется вместе с .gz. */
        private fun install(file: VoiceModel.ModelFile, part: File) {
            tick(true)
            val target = VoiceModel.fileOf(context, file)
            val temporary = File(target.path + ".tmp")
            val started = SystemClock.elapsedRealtime()
            try {
                VoiceModel.gunzip(part, temporary, file) { cancelRequested }
                target.delete()
                if (!temporary.renameTo(target)) {
                    throw VoiceModelException(VoiceModelException.Kind.DISK, "не переименовать ${temporary.name}")
                }
                part.delete()
                Log.i(VoiceEngine.TAG, "${file.name} готов, распаковка ${SystemClock.elapsedRealtime() - started} мс")
            } catch (e: VoiceModelException) {
                temporary.delete()
                if (e.kind == VoiceModelException.Kind.BAD_FILE) part.delete()
                throw e
            }
        }

        private fun tick(installing: Boolean) {
            val now = SystemClock.elapsedRealtime()
            val got = doneBytes + received
            if (lastTime != 0L) {
                val dt = (now - lastTime) / 1000.0
                if (dt < 0.25 && !installing) return
                if (dt > 0) {
                    val rate = (got - lastBytes) / dt
                    speed = if (speed == 0.0) rate else speed * 0.7 + rate * 0.3
                }
            }
            lastTime = now
            lastBytes = got
            val total = VoiceModel.downloadSize
            val left = if (speed > 10_000) (total - got).coerceAtLeast(0) / speed else null
            publish(Progress(got, total, left, installing))
        }
    }
}
