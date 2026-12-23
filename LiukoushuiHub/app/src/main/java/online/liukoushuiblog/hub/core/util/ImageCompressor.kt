package online.liukoushuiblog.hub.core.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/**
 * 针对便签与日记照片的智能压缩与 Base64 编码工具类：
 * 1. 采用本地临时缓存文件（Single-pass stream copy），彻底避免多次 openInputStream 导致流关闭或权限失效
 * 2. 采用两阶段采样解码（inJustDecodeBounds -> inSampleSize），防止加载超大手机拍照导致内存溢出 (OOM)
 * 3. 自动根据 EXIF 元数据修正照片方向（旋转角度 90/180/270 度修正）
 * 4. 限制最长边不超过 1920px，并在高质量 82% JPEG 格式下压缩，兼顾高清细节与秒级快速上传
 * 5. 转换输出标准的 Base64 编码字符串，对接 Memos v0.31 Attachments API
 */
data class CompressedImageResult(
    val filename: String,
    val mimeType: String,
    val base64Content: String,
    val sizeBytes: Long,
    val bytes: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as CompressedImageResult

        if (filename != other.filename) return false
        if (mimeType != other.mimeType) return false
        if (base64Content != other.base64Content) return false
        if (sizeBytes != other.sizeBytes) return false
        if (!bytes.contentEquals(other.bytes)) return false

        return true
    }

    override fun hashCode(): Int {
        var result = filename.hashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + base64Content.hashCode()
        result = 31 * result + sizeBytes.hashCode()
        result = 31 * result + bytes.contentHashCode()
        return result
    }
}

object ImageCompressor {
    const val MAX_RAW_IMAGE_SIZE_BYTES = 8 * 1024 * 1024L // 8MB 单图硬门槛
    const val MAX_COMPRESSED_IMAGE_SIZE_BYTES = 2 * 1024 * 1024L // 2MB 压缩上限

    fun calculateSampleSize(width: Int, height: Int, maxDimension: Int): Int {
        var sampleSize = 1
        while (width / sampleSize > maxDimension * 2 || height / sampleSize > maxDimension * 2) {
            sampleSize *= 2
        }
        return sampleSize
    }

    suspend fun compressImage(
        context: Context,
        uri: Uri,
        maxDimension: Int = 1920,
        quality: Int = 82
    ): Result<CompressedImageResult> = withContext(Dispatchers.IO) {
        val tempFile = try {
            File.createTempFile("diary_compress_", ".tmp", context.cacheDir)
        } catch (e: Exception) {
            return@withContext Result.failure(IOException("无法创建本地临时缓存文件: ${e.message}", e))
        }

        try {
            val contentResolver = context.contentResolver

            // 1. 落盘前先通过 FileDescriptor 预检文件大小（8MB 门槛拦截，防止超大源文件撑爆 cacheDir）
            try {
                contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    val declaredLength = afd.length
                    if (declaredLength > MAX_RAW_IMAGE_SIZE_BYTES) {
                        return@withContext Result.failure(
                            IllegalArgumentException("照片文件过大（${declaredLength / (1024 * 1024)}MB），超出 8MB 上限，请裁剪或选择较小照片")
                        )
                    }
                }
            } catch (se: SecurityException) {
                return@withContext Result.failure(SecurityException("读取照片被系统拒绝（无相册访问权限）: ${se.localizedMessage}", se))
            } catch (_: Exception) {
                // 部分自定义 ContentProvider 不支持 AssetFileDescriptor，继续由流式带上限拷贝守护
            }

            // 2. 流式拷贝至私有临时缓存并设置 8MB 硬读取上限（未声明长度的流超限即立刻中止删除）
            var totalCopied = 0L
            val copySuccess = try {
                contentResolver.openInputStream(uri)?.use { input ->
                    tempFile.outputStream().use { output ->
                        val buf = ByteArray(16 * 1024)
                        var read: Int
                        while (input.read(buf).also { read = it } != -1) {
                            totalCopied += read
                            if (totalCopied > MAX_RAW_IMAGE_SIZE_BYTES) {
                                return@withContext Result.failure(
                                    IllegalArgumentException("照片文件过大（超过 8MB 上限），请裁剪或选择较小照片")
                                )
                            }
                            output.write(buf, 0, read)
                        }
                        output.flush()
                    }
                } != null
            } catch (se: SecurityException) {
                return@withContext Result.failure(SecurityException("读取照片被系统拒绝（无相册访问权限）: ${se.localizedMessage}", se))
            } catch (ioe: IOException) {
                return@withContext Result.failure(IOException("读取照片流失败: ${ioe.localizedMessage}", ioe))
            }

            if (!copySuccess || tempFile.length() <= 0L) {
                return@withContext Result.failure(IOException("读取到的照片数据为空 (0 字节)，请确认照片是否在相册中正常存在"))
            }

            if (tempFile.length() > MAX_RAW_IMAGE_SIZE_BYTES) {
                return@withContext Result.failure(
                    IllegalArgumentException("照片文件过大（${tempFile.length() / (1024 * 1024)}MB），超出 8MB 上限，请裁剪或选择较小照片")
                )
            }

            // 2. 获取图片原始宽高，计算下采样率
            val boundsOptions = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(tempFile.absolutePath, boundsOptions)

            val originalWidth = boundsOptions.outWidth
            val originalHeight = boundsOptions.outHeight
            if (originalWidth <= 0 || originalHeight <= 0) {
                return@withContext Result.failure(IOException("无法解析该图片的尺寸与格式，可能为损坏文件或暂不支持的格式"))
            }

            // 3. 计算 inSampleSize（以 2 的幂次缩放，防止大图解码占用几十兆内存）
            val sampleSize = calculateSampleSize(originalWidth, originalHeight, maxDimension)

            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }

            val sampledBitmap = BitmapFactory.decodeFile(tempFile.absolutePath, decodeOptions)
                ?: return@withContext Result.failure(IOException("位图解码失败，内存不足或图片数据损坏"))

            // 4. 读取 EXIF 旋转与镜像信息并应用矩阵变换
            val matrix = getExifMatrix(tempFile.absolutePath)

            // 5. 精确缩放至 maxDimension 限制范围内
            val currentW = sampledBitmap.width
            val currentH = sampledBitmap.height
            val longestEdge = maxOf(currentW, currentH)
            if (longestEdge > maxDimension) {
                val scale = maxDimension.toFloat() / longestEdge.toFloat()
                matrix.postScale(scale, scale)
            }

            val finalBitmap = if (!matrix.isIdentity) {
                val transformed = Bitmap.createBitmap(
                    sampledBitmap, 0, 0, currentW, currentH, matrix, true
                )
                if (transformed != sampledBitmap) {
                    sampledBitmap.recycle()
                }
                transformed
            } else {
                sampledBitmap
            }

            // 6. 迭代收敛压缩为 JPEG，确保输出字节严格不超过 2MB 硬门槛（最多 4 轮降采样缩放）
            var workingBitmap = finalBitmap
            var bytes = compressWithQualityFloor(workingBitmap, quality)
            var scaleRound = 0
            while (bytes.size > MAX_COMPRESSED_IMAGE_SIZE_BYTES && scaleRound < 4) {
                val nextW = (workingBitmap.width * 0.75).toInt().coerceAtLeast(1)
                val nextH = (workingBitmap.height * 0.75).toInt().coerceAtLeast(1)
                if (nextW == workingBitmap.width && nextH == workingBitmap.height) {
                    break
                }
                val scaled = Bitmap.createScaledBitmap(workingBitmap, nextW, nextH, true)
                if (workingBitmap !== scaled && !workingBitmap.isRecycled) {
                    workingBitmap.recycle()
                }
                workingBitmap = scaled
                bytes = compressWithQualityFloor(workingBitmap, 70)
                scaleRound++
            }

            if (!workingBitmap.isRecycled) {
                workingBitmap.recycle()
            }

            if (bytes.size > MAX_COMPRESSED_IMAGE_SIZE_BYTES) {
                return@withContext Result.failure(
                    IOException("照片内容过于复杂，多轮压缩后仍为 ${bytes.size / (1024 * 1024)}MB，无法压入 2MB 上限")
                )
            }

            val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            val randomSuffix = (1000..9999).random()
            val filename = "diary_${System.currentTimeMillis()}_$randomSuffix.jpg"

            Result.success(
                CompressedImageResult(
                    filename = filename,
                    mimeType = "image/jpeg",
                    base64Content = base64,
                    sizeBytes = bytes.size.toLong(),
                    bytes = bytes
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            t.printStackTrace()
            Result.failure(if (t is Exception) t else Exception("图片压缩处理失败: ${t.localizedMessage}", t))
        } finally {
            try {
                if (tempFile.exists()) {
                    tempFile.delete()
                }
            } catch (_: Exception) {}
        }
    }

    private fun compressWithQualityFloor(bitmap: Bitmap, initialQuality: Int): ByteArray {
        var currentQuality = initialQuality
        var outputStream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, currentQuality, outputStream)
        var bytes = outputStream.toByteArray()
        while (bytes.size > MAX_COMPRESSED_IMAGE_SIZE_BYTES && currentQuality > 40) {
            currentQuality = (currentQuality - 15).coerceAtLeast(40)
            outputStream = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, currentQuality, outputStream)
            bytes = outputStream.toByteArray()
        }
        return bytes
    }

    private fun getExifMatrix(filePath: String): Matrix {
        val matrix = Matrix()
        try {
            val exif = ExifInterface(filePath)
            when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.postRotate(90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.postRotate(270f)
                    matrix.postScale(-1f, 1f)
                }
            }
        } catch (_: Exception) {}
        return matrix
    }
}
