package com.ssonkoict.keyboard

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/** Soft key-press tap (adjustable strength) and soft synthesised typing sound (adjustable volume). */
class Feedback(context: Context, private val prefs: Prefs) {

    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }

    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun onKeyDown(kind: Int) {
        if (prefs.vibrate) vibrate(prefs.vibrateStrength)
        if (prefs.sound) click(kind, prefs.soundVolume)
    }

    /**
     * One soft, rounded "tap" per key press. strength 1–100.
     *
     * Prefers the phone's gentle TICK primitives over the hard CLICK, scaled by
     * strength. Any previous tap is cut off first so fast typing stays a series
     * of separate taps, never a blur.
     */
    fun vibrate(strength: Int) {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        val s = strength.coerceIn(1, 100)
        v.cancel()
        when {
            Build.VERSION.SDK_INT >= 30 && v.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK) -> {
                val scale = (0.2f + 0.6f * s / 100f).coerceIn(0f, 1f)
                v.vibrate(
                    VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, scale)
                        .compose(),
                )
            }
            Build.VERSION.SDK_INT >= 29 -> v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
            Build.VERSION.SDK_INT >= 26 -> {
                val amp = if (v.hasAmplitudeControl()) (40 + s * 110 / 100).coerceIn(1, 255) else VibrationEffect.DEFAULT_AMPLITUDE
                v.vibrate(VibrationEffect.createOneShot(TAP_MS, amp))
            }
            else -> {
                @Suppress("DEPRECATION")
                v.vibrate(TAP_MS)
            }
        }
    }

    private companion object {
        const val TAP_MS = 12L
        const val RATE = 44100
    }

    // ---- Soft typing sound -------------------------------------------------
    // Instead of the phone's sharp system click we synthesise a short, rounded
    // "thock": a low sine with a smooth attack and fast fade, plus a whisper of
    // low-passed noise. Volume still follows the slider; the tone itself is soft.

    private val tracks = HashMap<Int, AudioTrack>()

    private fun synth(freq: Double, ms: Int): ShortArray {
        val n = RATE * ms / 1000
        val out = ShortArray(n)
        var lp = 0.0
        val rnd = java.util.Random(7)
        for (i in 0 until n) {
            val t = i.toDouble() / RATE
            val attack = (i / (RATE * 0.004)).coerceAtMost(1.0)          // 4 ms fade-in: no click
            val decay = Math.exp(-t * 95.0)                               // quick, round fade-out
            val tone = Math.sin(2 * Math.PI * freq * t) + 0.35 * Math.sin(2 * Math.PI * freq * 2.0 * t) * Math.exp(-t * 160.0)
            lp += 0.08 * (rnd.nextGaussian() - lp)                        // heavily low-passed noise
            val v = (tone * 0.8 + lp * 0.5) * attack * decay * 0.55
            out[i] = (v * Short.MAX_VALUE).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun trackFor(kind: Int): AudioTrack? {
        tracks[kind]?.let { return it }
        return try {
            val (freq, ms) = when (kind) {
                KeyCore.KIND_BACKSPACE -> 170.0 to 55
                KeyCore.KIND_SPACE -> 150.0 to 65
                KeyCore.KIND_ENTER -> 190.0 to 65
                else -> 230.0 to 45
            }
            val pcm = synth(freq, ms)
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(pcm.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            t.write(pcm, 0, pcm.size)
            tracks[kind] = t
            t
        } catch (e: Exception) {
            null
        }
    }

    fun click(kind: Int, volume: Int) {
        val t = trackFor(kind)
        if (t == null) { // fallback: system click
            audio.playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD, volume.coerceIn(0, 100) / 100f)
            return
        }
        try {
            t.stop()
            t.setPlaybackHeadPosition(0)
            t.setVolume((volume.coerceIn(0, 100) / 100f).coerceIn(0f, 1f))
            t.play()
        } catch (e: Exception) {
            // ignore: a missed tap sound is harmless
        }
    }

    fun release() {
        tracks.values.forEach { try { it.release() } catch (e: Exception) { } }
        tracks.clear()
    }
}
