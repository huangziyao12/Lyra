package com.yunting.app

import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.naman14.androidlame.AndroidLame
import com.naman14.androidlame.LameBuilder
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors

/** 把已下载的音频解码成 PCM，再用 LAME 转成 MP3；原文件保持不变。 */
object Mp3Converter {
    private val executor = Executors.newSingleThreadExecutor()

    fun convertAll(
        context: Context,
        records: List<DownloadRecord>,
        onProgress: (done: Int, total: Int) -> Unit,
        onFinish: (ok: Int, failed: Int) -> Unit,
    ) {
        val app = context.applicationContext
        executor.execute {
            var ok = 0
            var failed = 0
            for ((index, record) in records.withIndex()) {
                val success = runCatching { convertOne(app, record) }.isSuccess
                if (success) ok++ else failed++
                val done = index + 1
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    onProgress(done, records.size)
                }
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                onFinish(ok, failed)
            }
        }
    }

    private fun convertOne(context: Context, record: DownloadRecord): String {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
        val uri = dm.getUriForDownloadedFile(record.id)
            ?: throw IllegalStateException("找不到下载文件")
        val base = record.file.substringBeforeLast('.').replace(Regex("[\\\\/:*?\"<>|]"), "_")
        val fileName = "$base - MP3.mp3"
        val streamInfo = openOutput(context, fileName)
        try {
            decodeToMp3(context, uri, streamInfo.stream, record)
            streamInfo.uri?.let { uriOut ->
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                context.contentResolver.update(uriOut, values, null, null)
            }
            if (Build.VERSION.SDK_INT < 29) {
                android.media.MediaScannerConnection.scanFile(
                    context,
                    arrayOf(streamInfo.path),
                    arrayOf("audio/mpeg"),
                    null,
                )
            }
            return streamInfo.path
        } catch (e: Exception) {
            try {
                streamInfo.stream.close()
            } catch (_: Exception) {
            }
            streamInfo.uri?.let { context.contentResolver.delete(it, null, null) }
            throw e
        }
    }

    private data class OutputInfo(val uri: Uri?, val stream: OutputStream, val path: String)

    private fun openOutput(context: Context, fileName: String): OutputInfo {
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "audio/mpeg")
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/" + Downloads.DIR + "/mp3",
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("无法创建 MP3 文件")
            val stream = resolver.openOutputStream(uri)
                ?: throw IllegalStateException("无法写入 MP3 文件")
            return OutputInfo(uri, stream, "Download/${Downloads.DIR}/mp3/$fileName")
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "${Downloads.DIR}/mp3",
            )
            dir.mkdirs()
            var file = File(dir, fileName)
            var i = 1
            while (file.exists()) {
                file = File(dir, "${fileName.substringBeforeLast('.')} (${i++}).mp3")
            }
            return OutputInfo(null, FileOutputStream(file), file.absolutePath)
        }
    }

    private fun decodeToMp3(context: Context, uri: Uri, os: OutputStream, record: DownloadRecord) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var lame: AndroidLame? = null
        try {
            extractor.setDataSource(context, uri, null)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            if (trackIndex < 0 || format == null) throw IllegalStateException("没有音频轨道")
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalStateException("音频格式不支持")
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val sourceChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            val outChannels = if (sourceChannels == 1) 1 else 2
            val decimation = when {
                sampleRate >= 176400 -> 4
                sampleRate > 48000 -> 2
                else -> 1
            }
            val lameRate = sampleRate / decimation
            extractor.selectTrack(trackIndex)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            lame = LameBuilder()
                .setInSampleRate(lameRate)
                .setOutSampleRate(lameRate)
                .setOutChannels(outChannels)
                .setOutBitrate(320)
                .setQuality(3)
                .setMode(if (outChannels == 1) LameBuilder.Mode.MONO else LameBuilder.Mode.JSTEREO)
                .setId3tagTitle(record.name)
                .setId3tagArtist(record.artists)
                .setId3tagAlbum(record.quality)
                .build()

            val bufferInfo = MediaCodec.BufferInfo()
            val mp3Buffer = ByteArray(64 * 1024)
            var inputDone = false
            var outputDone = false
            var pcmFloat = false
            while (!outputDone) {
                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(10_000L)
                    if (inputIndex >= 0) {
                        val input = codec.getInputBuffer(inputIndex) ?: continue
                        input.clear()
                        val size = extractor.readSampleData(input, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(
                                inputIndex, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inputIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outputIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val outFormat = codec.outputFormat
                    if (outFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        pcmFloat = outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING) ==
                            AudioFormat.ENCODING_PCM_FLOAT
                    }
                } else if (outputIndex >= 0) {
                    val output = codec.getOutputBuffer(outputIndex)
                    if (output != null && bufferInfo.size > 0) {
                        output.position(bufferInfo.offset)
                        output.limit(bufferInfo.offset + bufferInfo.size)
                        encodePcm(
                            lame, output, bufferInfo, sourceChannels, outChannels,
                            mp3Buffer, os, pcmFloat, decimation,
                        )
                    }
                    codec.releaseOutputBuffer(outputIndex, false)
                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        outputDone = true
                    }
                }
            }
            val flushed = lame.flush(mp3Buffer)
            if (flushed > 0) os.write(mp3Buffer, 0, flushed)
            os.flush()
        } finally {
            runCatching { lame?.close() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
            runCatching { os.close() }
        }
    }

    private fun encodePcm(
        lame: AndroidLame,
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        sourceChannels: Int,
        outChannels: Int,
        mp3Buffer: ByteArray,
        os: OutputStream,
        isFloat: Boolean,
        decimation: Int,
    ) {
        val bytes = info.size
        if (isFloat) {
            buffer.order(ByteOrder.LITTLE_ENDIAN)
            val floats = FloatArray(bytes / 4)
            buffer.asFloatBuffer().get(floats)
            val frames = floats.size / sourceChannels
            if (frames <= 0) return
            val outFrames = frames / decimation
            if (outFrames <= 0) return
            val pcm = ShortArray(outFrames * outChannels)
            for (f in 0 until outFrames) {
                val sf = f * decimation
                for (c in 0 until outChannels) {
                    val src = if (sourceChannels == 1) sf else sf * sourceChannels + c
                    val v = (floats.getOrElse(src) { 0f } * 32767f).toInt().coerceIn(-32768, 32767)
                    pcm[f * outChannels + c] = v.toShort()
                }
            }
            val encoded = lame.encodeBufferInterLeaved(pcm, outFrames, mp3Buffer)
            if (encoded > 0) os.write(mp3Buffer, 0, encoded)
        } else {
            buffer.order(ByteOrder.LITTLE_ENDIAN)
            val shorts = ShortArray(bytes / 2)
            buffer.asShortBuffer().get(shorts)
            val frames = shorts.size / sourceChannels
            if (frames <= 0) return
            val outFrames = frames / decimation
            if (outFrames <= 0) return
            val pcm = ShortArray(outFrames * outChannels)
            for (f in 0 until outFrames) {
                val sf = f * decimation
                for (c in 0 until outChannels) {
                    val src = if (sourceChannels == 1) sf else sf * sourceChannels + c.coerceAtMost(sourceChannels - 1)
                    pcm[f * outChannels + c] = shorts.getOrElse(src) { 0 }
                }
            }
            val encoded = lame.encodeBufferInterLeaved(pcm, outFrames, mp3Buffer)
            if (encoded > 0) os.write(mp3Buffer, 0, encoded)
        }
    }
}
