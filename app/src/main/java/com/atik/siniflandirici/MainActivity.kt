package com.atik.siniflandirici

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

class MainActivity : AppCompatActivity() {

    private val inputSize = 224
    private var interpreter: Interpreter? = null
    private var labels: List<String> = emptyList()

    private lateinit var imagePreview: ImageView
    private lateinit var tvResultTitle: TextView
    private lateinit var tvConfidence: TextView
    private lateinit var progressConfidence: LinearProgressIndicator
    private lateinit var tvBinAdvice: TextView
    private lateinit var tvTopPredictions: TextView

    private val cameraLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicturePreview()
    ) { bitmap: Bitmap? ->
        if (bitmap != null) {
            processBitmap(bitmap)
        }
    }

    private val galleryLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            val bitmap = uriToBitmap(uri)
            if (bitmap != null) {
                processBitmap(bitmap)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        imagePreview = findViewById(R.id.imagePreview)
        tvResultTitle = findViewById(R.id.tvResultTitle)
        tvConfidence = findViewById(R.id.tvConfidence)
        progressConfidence = findViewById(R.id.progressConfidence)
        tvBinAdvice = findViewById(R.id.tvBinAdvice)
        tvTopPredictions = findViewById(R.id.tvTopPredictions)

        loadModelAndLabels()

        findViewById<MaterialButton>(R.id.btnCamera).setOnClickListener {
            cameraLauncher.launch(null)
        }

        findViewById<MaterialButton>(R.id.btnGallery).setOnClickListener {
            galleryLauncher.launch("image/*")
        }
    }

    private fun loadModelAndLabels() {
        try {
            labels = assets.open("labels.txt").bufferedReader().useLines { lines ->
                lines.map { it.trim() }.filter { it.isNotEmpty() }.toList()
            }
            val modelBuffer = loadModelFile("atik_model.tflite")
            interpreter = Interpreter(modelBuffer)
            tvConfidence.text = "Model hazır (${labels.size} sınıf yüklendi)"
        } catch (e: Exception) {
            tvResultTitle.text = "Model Yüklenemedi"
            tvConfidence.text = "Hata: ${e.localizedMessage}"
            tvBinAdvice.text = "atik_model.tflite ve labels.txt dosyalarının app/src/main/assets klasöründe olduğundan emin olun."
        }
    }

    private fun loadModelFile(filename: String): MappedByteBuffer {
        val fileDescriptor = assets.openFd(filename)
        val inputStream = FileInputStream(fileDescriptor.fileDescriptor)
        val fileChannel = inputStream.channel
        return fileChannel.map(
            FileChannel.MapMode.READ_ONLY,
            fileDescriptor.startOffset,
            fileDescriptor.declaredLength
        )
    }

    private fun uriToBitmap(uri: Uri): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(contentResolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isMutableRequired = true
                }
            } else {
                @Suppress("DEPRECATION")
                MediaStore.Images.Media.getBitmap(contentResolver, uri)
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun processBitmap(bitmap: Bitmap) {
        val softwareBitmap = if (bitmap.config == Bitmap.Config.ARGB_8888) {
            bitmap
        } else {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        }
        imagePreview.setImageBitmap(softwareBitmap)

        val tflite = interpreter ?: return
        if (labels.isEmpty()) return

        val resized = Bitmap.createScaledBitmap(softwareBitmap, inputSize, inputSize, true)
        val inputBuffer = ByteBuffer.allocateDirect(4 * inputSize * inputSize * 3)
        inputBuffer.order(ByteOrder.nativeOrder())

        val pixels = IntArray(inputSize * inputSize)
        resized.getPixels(pixels, 0, inputSize, 0, 0, inputSize, inputSize)

        // Rescaling katmanı modelin içinde olduğu için ham 0..255 float RGB değerleri verilir
        for (pixel in pixels) {
            val r = ((pixel shr 16) and 0xFF).toFloat()
            val g = ((pixel shr 8) and 0xFF).toFloat()
            val b = (pixel and 0xFF).toFloat()
            inputBuffer.putFloat(r)
            inputBuffer.putFloat(g)
            inputBuffer.putFloat(b)
        }

        val output = Array(1) { FloatArray(labels.size) }
        tflite.run(inputBuffer, output)

        val scores = output[0]
        val ranked = scores.indices
            .map { idx -> labels[idx] to scores[idx] }
            .sortedByDescending { it.second }

        val (bestLabel, bestScore) = ranked.first()
        val percent = (bestScore * 100f).coerceIn(0f, 100f)

        val (turkishName, advice) = getTurkishInfo(bestLabel)
        tvResultTitle.text = turkishName
        tvConfidence.text = String.format("Güven Oranı: %% %.1f", percent)
        progressConfidence.setProgress(percent.toInt(), true)
        tvBinAdvice.text = advice

        val top3Text = ranked.take(3).joinToString("\n") { (lbl, sc) ->
            val (trName, _) = getTurkishInfo(lbl)
            String.format("• %s: %% %.1f", trName, sc * 100f)
        }
        tvTopPredictions.text = "En Yakın 3 Tahmin:\n$top3Text"
    }

    private fun getTurkishInfo(rawLabel: String): Pair<String, String> {
        return when (rawLabel.lowercase()) {
            "plastic" -> "Plastik" to "Sarı geri dönüşüm kutusuna (Plastik) atabilirsiniz."
            "glass" -> "Cam" to "Yeşil cam kumbarasına atabilirsiniz."
            "paper" -> "Kağıt" to "Mavi geri dönüşüm kutusuna (Kağıt/Karton) atabilirsiniz."
            "cardboard" -> "Karton" to "Kartonu katlayıp mavi geri dönüşüm kutusuna atabilirsiniz."
            "metal" -> "Metal" to "Gri/metal geri dönüşüm kutusuna atabilirsiniz."
            "trash" -> "Genel Çöp" to "Geri dönüştürülemeyen evsel atık kutusuna atabilirsiniz."
            else -> rawLabel.replaceFirstChar { it.uppercase() } to "Uygun atık kutusuna ayırabilirsiniz."
        }
    }

    override fun onDestroy() {
        interpreter?.close()
        super.onDestroy()
    }
}
