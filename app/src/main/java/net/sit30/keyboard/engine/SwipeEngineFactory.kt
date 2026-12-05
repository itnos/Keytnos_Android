package net.sit30.keyboard.engine

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import net.sit30.keyboard.layout.KeyboardLanguage
import net.sit30.keyboard.layout.LetterCenters

/**
 * Создаёт нативный движок FUTO Swipe: модель из ассетов, словарь языка, центры клавиш.
 * null - собрана заготовка без ExecuTorch (ThirdParty/ExecuTorch/build.sh не запускали): клавиатура
 * работает без свайпа. Ошибка загрузки - исключение. Вызывается только с потока SwipeService.
 */
object SwipeEngineFactory {
    /** Модель-энкодер FUTO Swipe (ThirdParty/FutoSwipeModel): одна на все языки и раскладки. */
    const val MODEL_NAME = "honorable_sturgeon"

    fun create(context: Context, language: KeyboardLanguage, centers: LetterCenters): SwipeEngine? {
        if (!NativeSwipe.loaded || !NativeSwipe.available()) return null
        val model = modelFile(context)
        return NativeSwipeEngine.open(context.assets, model.path, language.dictionaryName, centers)
    }

    /**
     * Модель - файл: ExecuTorch открывает её по пути и ищет рядом `<имя>.json`. Ассеты копируются
     * в noBackupFilesDir/swipe один раз после установки или обновления приложения (метка - время установки).
     */
    private fun modelFile(context: Context): File {
        val dir = File(context.noBackupFilesDir, "swipe")
        val model = File(dir, "$MODEL_NAME.pte")
        val stamp = File(dir, "$MODEL_NAME.installed")
        val installed = installTime(context)
        val names = listOf("$MODEL_NAME.pte", "$MODEL_NAME.json")
        if (stamp.isFile && stamp.readText() == installed && names.all { File(dir, it).isFile }) return model
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("не создать папку $dir")
        for (name in names) {
            val temp = File(dir, "$name.tmp")
            context.assets.open(name).use { input -> temp.outputStream().use { input.copyTo(it, 64 * 1024) } }
            if (!temp.renameTo(File(dir, name))) throw IOException("не записать $name")
        }
        stamp.writeText(installed)
        Log.i(SwipeService.TAG, "модель скопирована из ассетов: ${model.length() / 1024} КБ")
        return model
    }

    /** Когда приложение поставлено или обновлено: после обновления модель копируется заново. */
    private fun installTime(context: Context): String {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return "${info.lastUpdateTime}"
    }
}
