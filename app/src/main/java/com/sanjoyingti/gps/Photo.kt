package com.sanjoyingti.gps

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.location.Location
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class StampInfo(
    val lat: Double, val lng: Double, val alt: Double?, val acc: Float?, val heading: Float?,
    val time: Long, val address: String?, val note: String
)

/** Draws the GPS stamp on photos, writes EXIF GPS tags and saves into the phone gallery. */
object Photo {
    const val FOLDER = "Sanjoy Ingti GPS"

    fun infoFrom(loc: Location?, best: PreciseFix?, heading: Float?, address: String?, note: String): StampInfo? {
        if (best == null) return null
        return StampInfo(best.lat, best.lng, best.alt ?: loc?.takeIf { it.hasAltitude() }?.altitude, best.acc,
            heading, System.currentTimeMillis(), address, note)
    }

    fun rotate(b: Bitmap, deg: Int, mirror: Boolean = false): Bitmap {
        if (deg % 360 == 0 && !mirror) return b
        val m = Matrix()
        m.postRotate(deg.toFloat())
        if (mirror) m.postScale(-1f, 1f)
        val r = Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
        if (r != b) b.recycle()
        return r
    }

    /** Loads a gallery photo, upright, scaled to at most ~12 MP to stay safe on low-memory phones. */
    fun loadUpright(ctx: Context, uri: Uri): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        var sample = 1
        while ((opts.outWidth / sample) * (opts.outHeight / sample) > 12_000_000) sample *= 2
        val bmp = ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample; inMutable = true })
        } ?: return null
        val deg = try {
            ctx.contentResolver.openInputStream(uri)?.use { ExifInterface(it).rotationDegrees } ?: 0
        } catch (_: Exception) { 0 }
        return rotate(bmp, deg)
    }

    fun stamp(src: Bitmap, s: StampInfo): Bitmap {
        val bmp = if (src.isMutable) src else src.copy(Bitmap.Config.ARGB_8888, true).also { src.recycle() }
        val c = Canvas(bmp)
        val w = bmp.width.toFloat()
        val h = bmp.height.toFloat()
        val unit = min(w, h) / 36f
        val date = SimpleDateFormat("dd MMM yyyy  hh:mm:ss a  (zzz)", Locale.US).format(Date(s.time))
        val lines = ArrayList<String>()
        lines += String.format(Locale.US, "Lat %.7f°   Long %.7f°", s.lat, s.lng)
        lines += Coords.dms(s.lat, true) + "   " + Coords.dms(s.lng, false)
        val extra = ArrayList<String>()
        s.alt?.let { extra += String.format(Locale.US, "Alt %.0f m", it) }
        s.acc?.let { extra += if (it < 1f) String.format(Locale.US, "±%.0f cm", it * 100) else String.format(Locale.US, "±%.1f m", it) }
        s.heading?.let { extra += String.format(Locale.US, "Facing %.0f° %s", it, Geo.compassName(it)) }
        extra += "Plus " + Coords.plusCode(s.lat, s.lng)
        lines += extra.joinToString("   ")
        if (!s.address.isNullOrBlank()) lines += s.address
        lines += date
        if (s.note.isNotBlank()) lines += "📝 " + s.note

        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = unit; typeface = Typeface.DEFAULT_BOLD }
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = unit * 1.35f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
        }
        val pad = unit * 0.8f
        // Wrap long lines (addresses)
        val wrapped = ArrayList<String>()
        val maxW = w - pad * 4
        for (l in lines) {
            var rest = l
            while (text.measureText(rest) > maxW && rest.length > 10) {
                var cut = text.breakText(rest, true, maxW, null)
                val sp = rest.lastIndexOf(' ', cut)
                if (sp > cut / 2) cut = sp
                wrapped += rest.substring(0, cut).trim()
                rest = rest.substring(cut).trim()
            }
            wrapped += rest
        }
        val lineH = unit * 1.3f
        val boxH = pad * 2 + unit * 1.6f + wrapped.size * lineH
        val top = h - boxH - pad
        val box = RectF(pad, top, w - pad, h - pad)
        c.drawRoundRect(box, unit, unit, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(165, 8, 20, 45) })
        // Gold accent bar
        c.drawRoundRect(RectF(pad, top, pad + unit * 0.35f, h - pad), unit, unit,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 193, 7) })
        val tx = pad * 2.2f
        var y = top + pad + unit * 1.3f
        val brand = "Sanjoy Ingti  ·  Offline GPS / Geotag"
        title.shader = LinearGradient(tx, 0f, tx + title.measureText(brand), 0f,
            intArrayOf(Color.rgb(255, 214, 0), Color.rgb(255, 109, 0), Color.rgb(255, 64, 129)), null, Shader.TileMode.CLAMP)
        title.setShadowLayer(unit * 0.15f, 0f, 0f, Color.BLACK)
        c.drawText(brand, tx, y, title)
        y += unit * 0.4f
        for (l in wrapped) {
            y += lineH
            c.drawText(l, tx, y, text)
        }
        return bmp
    }

    private fun toRational(v: Double): String {
        val a = abs(v)
        val d = a.toInt()
        val mF = (a - d) * 60
        val m = mF.toInt()
        val sec = ((mF - m) * 60 * 10000).toLong()
        return "$d/1,$m/1,$sec/10000"
    }

    private fun writeExif(f: File, s: StampInfo) {
        try {
            val e = ExifInterface(f.absolutePath)
            e.setAttribute(ExifInterface.TAG_GPS_LATITUDE, toRational(s.lat))
            e.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, if (s.lat >= 0) "N" else "S")
            e.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, toRational(s.lng))
            e.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, if (s.lng >= 0) "E" else "W")
            s.alt?.let {
                e.setAttribute(ExifInterface.TAG_GPS_ALTITUDE, "${(abs(it) * 100).toLong()}/100")
                e.setAttribute(ExifInterface.TAG_GPS_ALTITUDE_REF, if (it >= 0) "0" else "1")
            }
            s.heading?.let {
                e.setAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION, "${(it * 100).toLong()}/100")
                e.setAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION_REF, "T")
            }
            val utc = SimpleDateFormat("yyyy:MM:dd", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            val utcT = SimpleDateFormat("HH:mm:ss", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            e.setAttribute(ExifInterface.TAG_GPS_DATESTAMP, utc.format(Date(s.time)))
            val parts = utcT.format(Date(s.time)).split(":")
            e.setAttribute(ExifInterface.TAG_GPS_TIMESTAMP, "${parts[0]}/1,${parts[1]}/1,${parts[2]}/1")
            e.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date(s.time)))
            e.setAttribute(ExifInterface.TAG_DATETIME, SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date(s.time)))
            e.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION,
                "Sanjoy Ingti Offline GPS/Geotag " + Coords.decimal(s.lat, s.lng) + if (s.note.isBlank()) "" else " — " + s.note)
            e.setAttribute(ExifInterface.TAG_SOFTWARE, "Sanjoy Ingti Offline GPS/Geotag")
            e.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            e.saveAttributes()
        } catch (_: Exception) {}
    }

    /** Saves the stamped photo to the gallery (Pictures/Sanjoy Ingti GPS). Returns its Uri. */
    fun saveToGallery(ctx: Context, bmp: Bitmap, s: StampInfo): Uri {
        val name = "GPS_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(s.time)) + ".jpg"
        val tmp = File(ctx.cacheDir, name)
        tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 94, it) }
        writeExif(tmp, s)
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + FOLDER)
                    put(MediaStore.Images.Media.DATE_TAKEN, s.time)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val r = ctx.contentResolver
                val uri = r.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: throw Exception("Gallery not available")
                r.openOutputStream(uri)?.use { out -> tmp.inputStream().use { it.copyTo(out) } }
                cv.clear(); cv.put(MediaStore.Images.Media.IS_PENDING, 0)
                r.update(uri, cv, null, null)
                return uri
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), FOLDER).apply { mkdirs() }
                val f = File(dir, name)
                tmp.copyTo(f, overwrite = true)
                @Suppress("DEPRECATION")
                val cv = ContentValues().apply {
                    put(MediaStore.Images.Media.DATA, f.absolutePath)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.DATE_TAKEN, s.time)
                }
                return try { ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: Uri.fromFile(f) }
                catch (_: Exception) {
                    MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), arrayOf("image/jpeg"), null)
                    Uri.fromFile(f)
                }
            }
        } finally {
            tmp.delete()
        }
    }

    /** Small preview for lists. */
    fun thumb(ctx: Context, uri: String, size: Int = 160): Bitmap? = try {
        val u = Uri.parse(uri)
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, o) }
        var s = 1
        while (max(o.outWidth, o.outHeight) / s > size * 2) s *= 2
        ctx.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s }) }
    } catch (_: Exception) { null }
}
