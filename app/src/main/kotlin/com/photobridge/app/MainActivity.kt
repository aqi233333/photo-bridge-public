package com.photobridge.app

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.render.BitmapFrame
import com.photobridge.core.render.RenderLimit
import com.photobridge.core.render.RenderPurpose
import com.photobridge.core.render.RenderRequest
import com.photobridge.engine.jpeg.JpegBackend
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val backend = JpegBackend()
    private val worker = Executors.newSingleThreadExecutor()

    private lateinit var status: TextView
    private lateinit var imageView: ImageView
    private lateinit var progress: ProgressBar

    @Volatile private var generation = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pick = Button(this).apply {
            text = "选择照片"
            setOnClickListener { pickImage() }
        }
        progress = ProgressBar(this).apply { visibility = View.GONE }
        status = TextView(this).apply {
            text = "尚未选择照片（maxSide 2048，默认配方）"
            setTextIsSelectable(true)
        }
        imageView = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            addView(pick)
            addView(progress)
            addView(status)
            addView(imageView)
        }
        setContentView(ScrollView(this).apply { addView(column) })

        if (intent?.getBooleanExtra("demo", false) == true) renderDemo()
    }

    private fun pickImage() {
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
            },
            PICK_REQUEST,
        )
    }

    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?,
    ) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_REQUEST || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        startBusy("正在读取…")
        worker.execute {
            val file =
                try {
                    copyToCache(uri)
                } catch (t: Throwable) {
                    postFailure(t)
                    return@execute
                }
            render(file)
        }
    }

    private fun renderDemo() {
        val file = File(cacheDir, "demo-gradient.jpg")
        val bitmap = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
        val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader =
                    LinearGradient(
                        0f, 0f, 1600f, 1200f,
                        intArrayOf(Color.rgb(24, 60, 120), Color.rgb(230, 120, 60), Color.rgb(240, 230, 200)),
                        null,
                        Shader.TileMode.CLAMP,
                    )
            }
        Canvas(bitmap).drawRect(0f, 0f, 1600f, 1200f, paint)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        bitmap.recycle()
        startBusy("渲染中…")
        worker.execute { render(file) }
    }

    private fun startBusy(message: String) {
        progress.visibility = View.VISIBLE
        status.text = message
    }

    private fun render(file: File) {
        val gen = ++generation
        val started = System.nanoTime()
        try {
            val frame =
                backend.render(
                    RenderRequest(
                        source = file,
                        sourceRevision = "app:${file.name}",
                        recipe = RecipeDocument.empty(),
                        maxSide = 2048,
                        purpose = RenderPurpose.PREVIEW,
                    ),
                ) { generation == gen }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            runOnUiThread {
                if (generation != gen) return@runOnUiThread
                progress.visibility = View.GONE
                imageView.setImageBitmap(frame.bitmap)
                status.text = summarize(frame, elapsedMs, file)
            }
        } catch (e: CancellationException) {
        } catch (t: Throwable) {
            postFailure(t, gen)
        }
    }

    private fun summarize(
        frame: BitmapFrame,
        elapsedMs: Long,
        file: File,
    ): String {
        val d = frame.descriptor
        return buildString {
            appendLine("源文件: ${file.name} (${file.length() / 1024} KB)")
            appendLine("输出: ${d.width}×${d.height} ${d.colorSpace} ${d.precision}")
            appendLine("耗时: $elapsedMs ms")
            appendLine("geometry: ${if (frame.geometry != null) "已记录" else "无"}，approximate: ${frame.approximate}")
            append("backend: ${backend.profileId}")
        }
    }

    private fun postFailure(
        t: Throwable,
        gen: Int = generation,
    ) {
        runOnUiThread {
            if (generation != gen) return@runOnUiThread
            progress.visibility = View.GONE
            val code = (t as? RenderLimit)?.code?.let { " [$it]" } ?: ""
            status.text = "渲染失败$code：${t.message ?: t.javaClass.simpleName}"
        }
    }

    private fun copyToCache(uri: Uri): File {
        val name =
            contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                ?: "source.jpg"
        val target = File(cacheDir, "input-${System.currentTimeMillis()}-${name.substringAfterLast('/')}")
        contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "无法打开所选文件" }
            target.outputStream().use { input.copyTo(it) }
        }
        return target
    }

    override fun onDestroy() {
        ++generation
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private companion object {
        const val PICK_REQUEST = 1
    }
}
