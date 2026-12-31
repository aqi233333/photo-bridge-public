package com.photobridge.core.model.precision

import com.photobridge.core.model.OutputFormat
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean


enum class Primaries { SRGB, REC2020 }

enum class WhitePoint { D65, D50 }

enum class Transfer { SRGB_ENCODED, LINEAR }

enum class AlphaMode { PRESERVED_LEGACY, STRAIGHT, OPAQUE }

enum class PixelFormat(
    val bytesPerChannel: Int,
) {
    RGBA8(1),
    RGBA16(2),
    RGBA_F32(4),
}

enum class CoordinateSpace { BASE, FINAL_VIEWPORT, SOURCE_NORMALIZED, EDIT_BASE_ANCHORED }

class PrecisionError(
    val code: String,
    message: String,
) : Exception(message) {
    companion object {
        const val PRECISION_UNSUPPORTED = "PRECISION_UNSUPPORTED"
        const val STAGE_PRECISION_MISMATCH = "STAGE_PRECISION_MISMATCH"
        const val ENCODER_FORMAT_UNSUPPORTED = "ENCODER_FORMAT_UNSUPPORTED"
        const val ENCODER_PRECISION_UNSUPPORTED = "ENCODER_PRECISION_UNSUPPORTED"
        const val MEMORY_RESERVATION_EXCEEDED = "MEMORY_RESERVATION_EXCEEDED"
        const val RESERVATION_ACCOUNTING_MISMATCH = "RESERVATION_ACCOUNTING_MISMATCH"
        const val RESERVATION_DOUBLE_CLOSE = "RESERVATION_DOUBLE_CLOSE"
        const val PLANE_CLOSED = "PLANE_CLOSED"
        const val PLANE_TOO_LARGE = "PLANE_TOO_LARGE"
        const val HANDLE_CLOSED = "PRECISION_HANDLE_CLOSED"
        const val HANDLE_DOUBLE_CLOSE = "PRECISION_HANDLE_DOUBLE_CLOSE"
        const val IMAGE_CLOSED = "IMAGE_CLOSED"
        const val IMAGE_DOUBLE_CLOSE = "IMAGE_DOUBLE_CLOSE"
        const val IMAGE_SIZE_INVALID = "IMAGE_SIZE_INVALID"
    }
}

data class PrecisionProfile(
    val id: String,
    val primaries: Primaries,
    val whitePoint: WhitePoint,
    val transfer: Transfer,
    val alpha: AlphaMode,
    val format: PixelFormat,
) {
    init {
        require(id.matches(Regex("[a-z0-9][a-z0-9._-]{2,63}"))) { "PRECISION_ID_INVALID" }
        require(primaries != Primaries.REC2020 || whitePoint == WhitePoint.D65) { "PRECISION_WHITE_POINT_INVALID" }
        require(format != PixelFormat.RGBA_F32 || alpha != AlphaMode.PRESERVED_LEGACY) { "PRECISION_ALPHA_UNDECLARED" }
    }

    val bitsPerChannel: Int get() = format.bytesPerChannel * 8
    val channels: Int get() = 4

    fun bytesPerPixel(): Int = format.bytesPerChannel * channels

    fun canonical(): String = "$id|${primaries.name}|${whitePoint.name}|${transfer.name}|${alpha.name}|${format.name}"

    companion object {
        val STANDARD_SRGB8 =
            PrecisionProfile(
                "standard-srgb8",
                Primaries.SRGB,
                WhitePoint.D65,
                Transfer.SRGB_ENCODED,
                AlphaMode.PRESERVED_LEGACY,
                PixelFormat.RGBA8,
            )
        val LINEAR_REC2020_F32 =
            PrecisionProfile(
                "linear-rec2020-f32-straight",
                Primaries.REC2020,
                WhitePoint.D65,
                Transfer.LINEAR,
                AlphaMode.STRAIGHT,
                PixelFormat.RGBA_F32,
            )
    }
}

data class ImageDescriptorV2(
    val width: Int,
    val height: Int,
    val precision: PrecisionProfile,
    val coordinates: CoordinateSpace,
    val contentRevision: String,
) {
    init {
        require(width in 1..100_000 && height in 1..100_000) { "DESCRIPTOR_SIZE_INVALID" }
        require(contentRevision.isNotBlank() && contentRevision.length <= 512) { "DESCRIPTOR_REVISION_INVALID" }
    }

    val pixelBytes: Long get() = width.toLong() * height * precision.bytesPerPixel()

    fun renderKeySuffix(): String = "${precision.id}:${coordinates.name}:${width}x$height@$contentRevision"
}

enum class Locality { POINTWISE, FINITE_NEIGHBORHOOD, GLOBAL_STAT, GLOBAL_GEOMETRY_NON_LOCAL }

data class StageCapability(
    val stage: String,
    val inputs: Set<String>,
    val outputs: Set<String>,
    val locality: Locality,
    val haloPx: Int,
    val maxWorkingBytes: Long,
) {
    init {
        require(stage.isNotBlank() && inputs.isNotEmpty() && outputs.isNotEmpty()) { "STAGE_CAPABILITY_INVALID" }
        require(maxWorkingBytes > 0) { "STAGE_BUDGET_INVALID" }
        require(haloPx in 0..256) { "STAGE_HALO_INVALID" }
        require(locality != Locality.POINTWISE || haloPx == 0) { "STAGE_POINTWISE_HALO" }
    }
}

data class EncoderCapability(
    val format: OutputFormat,
    val inputs: Set<String>,
    val encoderProfile: String,
) {
    init {
        require(inputs.isNotEmpty() && encoderProfile.isNotBlank()) { "ENCODER_CAPABILITY_INVALID" }
    }
}

data class PrecisionRejection(
    val code: String,
    val stage: String?,
    val message: String,
) {
    override fun toString(): String = "$code@${stage ?: "plan"}: $message"
}

object PrecisionCompiler {
    fun checkStages(
        precisionId: String,
        stages: List<StageCapability>,
    ): PrecisionRejection? {
        if (stages.isEmpty()) return PrecisionRejection(PrecisionError.PRECISION_UNSUPPORTED, null, "no stages declared")
        for (stage in stages) {
            if (precisionId !in
                stage.inputs
            ) {
                return PrecisionRejection(PrecisionError.PRECISION_UNSUPPORTED, stage.stage, "stage does not accept $precisionId")
            }
            if (precisionId !in
                stage.outputs
            ) {
                return PrecisionRejection(
                    PrecisionError.STAGE_PRECISION_MISMATCH,
                    stage.stage,
                    "stage would change precision of $precisionId",
                )
            }
        }
        return null
    }

    fun checkEncoders(
        precisionId: String,
        encoders: List<EncoderCapability>,
        output: OutputFormat,
    ): PrecisionRejection? {
        val forFormat = encoders.filter { it.format == output }
        if (forFormat.isEmpty()) return PrecisionRejection(PrecisionError.ENCODER_FORMAT_UNSUPPORTED, null, "no encoder for ${output.name}")
        if (forFormat.none {
                precisionId in it.inputs
            }
        ) {
            return PrecisionRejection(
                PrecisionError.ENCODER_PRECISION_UNSUPPORTED,
                null,
                "no ${output.name} encoder accepts $precisionId",
            )
        }
        return null
    }

    fun check(
        descriptor: ImageDescriptorV2,
        stages: List<StageCapability>,
        encoders: List<EncoderCapability>,
        output: OutputFormat,
    ): PrecisionRejection? = checkStages(descriptor.precision.id, stages) ?: checkEncoders(descriptor.precision.id, encoders, output)
}

data class PrecisionPlan(
    val precisionId: String,
    val rejection: PrecisionRejection?,
) {
    val accepted: Boolean get() = rejection == null
}

class ReservationLedger(
    val capacityBytes: Long,
) {
    init {
        require(capacityBytes > 0) { "RESERVATION_CAPACITY_INVALID" }
    }

    private var held = 0L
    private var peak = 0L

    @Synchronized
    fun acquire(
        bytes: Long,
        label: String,
    ): Reservation {
        require(bytes > 0 && label.isNotBlank()) { "RESERVATION_REQUEST_INVALID" }
        if (bytes > capacityBytes - held) {
            throw PrecisionError(
                PrecisionError.MEMORY_RESERVATION_EXCEEDED,
                "reservation '$label' needs $bytes bytes, held=$held capacity=$capacityBytes",
            )
        }
        held += bytes
        if (held > peak) peak = held
        return Reservation(this, bytes, label)
    }

    @Synchronized
    fun currentBytes(): Long = held

    @Synchronized
    fun peakBytes(): Long = peak

    @Synchronized
    internal fun release(bytes: Long) {
        if (bytes > held) throw PrecisionError(PrecisionError.RESERVATION_ACCOUNTING_MISMATCH, "release $bytes exceeds held $held")
        held -= bytes
    }
}

class Reservation internal constructor(
    private val ledger: ReservationLedger,
    private val bytes: Long,
    val label: String,
) : Closeable {
    private var closed = false

    fun bytes(): Long = bytes

    @Synchronized fun isClosed(): Boolean = closed

    @Synchronized
    override fun close() {
        if (closed) throw PrecisionError(PrecisionError.RESERVATION_DOUBLE_CLOSE, "reservation '$label' already closed")
        closed = true
        ledger.release(bytes)
    }
}

class ReadOnlyPlane(
    width: Int,
    height: Int,
    val format: PixelFormat,
    val strideBytes: Int,
    source: ByteBuffer,
) : Closeable {
    val width: Int = width
    val height: Int = height
    private val closed = AtomicBoolean(false)
    private val content: ByteArray

    init {
        require(width > 0 && height > 0) { "PLANE_SIZE_INVALID" }
        require(strideBytes >= width * 4 * format.bytesPerChannel) { "PLANE_STRIDE_INVALID" }
        val size = strideBytes.toLong() * height
        if (size > MAX_BYTES) throw PrecisionError(PrecisionError.PLANE_TOO_LARGE, "plane needs $size bytes, max=$MAX_BYTES")
        require(source.remaining() >= size) { "PLANE_SIZE_INVALID" }
        content = ByteArray(size.toInt())
        source.duplicate().get(content)
    }

    fun bytes(): ByteBuffer {
        if (closed.get()) throw PrecisionError(PrecisionError.PLANE_CLOSED, "plane already closed")
        return ByteBuffer.wrap(content).asReadOnlyBuffer()
    }

    fun isClosed(): Boolean = closed.get()

    override fun close() {
        closed.set(true)
    }

    companion object {
        const val MAX_BYTES = 64L * 1024 * 1024
    }
}

class PrecisionImageHandle(
    val descriptor: ImageDescriptorV2,
    private val reservation: Reservation,
    private val plane: ReadOnlyPlane,
) : Closeable {
    private var refs = 1

    @Synchronized
    fun retain(): PrecisionImageHandle {
        if (refs <= 0) throw PrecisionError(PrecisionError.HANDLE_CLOSED, "handle already closed")
        refs++
        return this
    }

    @Synchronized fun isClosed(): Boolean = refs <= 0

    @Synchronized
    fun plane(): ReadOnlyPlane {
        if (refs <= 0) throw PrecisionError(PrecisionError.HANDLE_CLOSED, "handle already closed")
        return plane
    }

    @Synchronized
    override fun close() {
        if (refs <= 0) throw PrecisionError(PrecisionError.HANDLE_DOUBLE_CLOSE, "handle already closed")
        refs--
        if (refs == 0) {
            plane.close()
            reservation.close()
        }
    }

    companion object {
        fun open(
            descriptor: ImageDescriptorV2,
            ledger: ReservationLedger,
            plane: ReadOnlyPlane,
        ): PrecisionImageHandle {
            val reservation = ledger.acquire(descriptor.pixelBytes, "image-${descriptor.contentRevision.take(40)}")
            return try {
                PrecisionImageHandle(descriptor, reservation, plane)
            } catch (t: Throwable) {
                reservation.close()
                throw t
            }
        }
    }
}
