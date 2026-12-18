package com.indidevs.virtumic.core.internal.platform.policy

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.os.Build
import android.os.Looper
import android.util.Log
import com.indidevs.virtumic.core.AudioMission
import com.indidevs.virtumic.core.CaptureSession
import com.indidevs.virtumic.core.PlaybackSession

/**
 * Loopback AudioPolicy session.
 *
 * android.media.audiopolicy.* is a @SystemApi surface: it is not in the
 * public SDK, so every call goes through reflection. At runtime this code
 * executes as the shell user (via Shizuku), which is exempt from hidden-API
 * restrictions and holds MODIFY_AUDIO_ROUTING.
 *
 * Based on VirtuMic (MIT), adapted to reflection for PocoyiMic.
 */
internal class StandardLoopbackPolicySession(
    context: Context,
    val mission: AudioMission,
    val captureUid: Int = -1,
    val targetUids: Set<Int> = mission.targetUids,
    val excludedUids: Set<Int> = mission.excludedUids
) : PlaybackSession, CaptureSession {

    companion object {
        private const val TAG = "StandardLoopbackPolicy"

        private val mixingRuleClass =
            Class.forName("android.media.audiopolicy.AudioMixingRule")
        private val mixingRuleBuilderClass =
            Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
        private val mixClass = Class.forName("android.media.audiopolicy.AudioMix")
        private val mixBuilderClass =
            Class.forName("android.media.audiopolicy.AudioMix\$Builder")
        private val policyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
        private val policyBuilderClass =
            Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")

        private fun constant(clazz: Class<*>, name: String): Int =
            clazz.getField(name).getInt(null)
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val policy: Any
    private val injectionMix: Any
    private val captureMix: Any?

    init {
        Log.i(
            TAG,
            "Initializing session captureUid=$captureUid targetUids=$targetUids excludedUids=$excludedUids"
        )

        // Injection rule: replace what target apps record as microphone.
        val injectionRuleBuilder = mixingRuleBuilderClass
            .getDeclaredConstructor().newInstance()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            mixingRuleBuilderClass
                .getMethod("setTargetMixRole", Int::class.javaPrimitiveType)
                .invoke(injectionRuleBuilder, constant(mixingRuleClass, "MIX_ROLE_INJECTOR"))
        }
        val ruleMatchPreset = constant(mixingRuleClass, "RULE_MATCH_ATTRIBUTE_CAPTURE_PRESET")
        val ruleMatchUid = constant(mixingRuleClass, "RULE_MATCH_UID")
        val addMixRule = mixingRuleBuilderClass.getMethod(
            "addMixRule", Int::class.javaPrimitiveType, Any::class.java
        )
        for (preset in mission.presets) {
            val attributes = AudioAttributes.Builder()
            // setCapturePreset is @SystemApi too.
            AudioAttributes.Builder::class.java
                .getMethod("setCapturePreset", Int::class.javaPrimitiveType)
                .invoke(attributes, preset)
            addMixRule.invoke(injectionRuleBuilder, ruleMatchPreset, attributes.build())
        }
        for (uid in targetUids) {
            addMixRule.invoke(injectionRuleBuilder, ruleMatchUid, uid)
        }
        val excludeMixRule = mixingRuleBuilderClass.getMethod(
            "excludeMixRule", Int::class.javaPrimitiveType, Any::class.java
        )
        for (uid in excludedUids) {
            excludeMixRule.invoke(injectionRuleBuilder, ruleMatchUid, uid)
        }
        val injectionRule = mixingRuleBuilderClass.getMethod("build")
            .invoke(injectionRuleBuilder)
        injectionMix = buildMix(injectionRule, mission.format)

        val policyBuilder = policyBuilderClass
            .getDeclaredConstructor(Context::class.java).newInstance(context)
        policyBuilderClass.getMethod("setLooper", Looper::class.java)
            .invoke(policyBuilder, Looper.getMainLooper())
        val addMix = policyBuilderClass.getMethod("addMix", mixClass)
        addMix.invoke(policyBuilder, injectionMix)

        captureMix = if (captureUid != -1) {
            val captureRuleBuilder = mixingRuleBuilderClass
                .getDeclaredConstructor().newInstance()
            addMixRule.invoke(captureRuleBuilder, ruleMatchUid, captureUid)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                mixingRuleBuilderClass
                    .getMethod("setTargetMixRole", Int::class.javaPrimitiveType)
                    .invoke(captureRuleBuilder, constant(mixingRuleClass, "MIX_ROLE_PLAYERS"))
            }
            val captureRule = mixingRuleBuilderClass.getMethod("build")
                .invoke(captureRuleBuilder)
            val captureFormat = AudioFormat.Builder()
                .setSampleRate(mission.format.sampleRate)
                .setChannelMask(mission.format.channelMask)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()
            val mix = buildMix(captureRule, captureFormat)
            addMix.invoke(policyBuilder, mix)
            mix
        } else {
            null
        }

        policy = policyBuilderClass.getMethod("build").invoke(policyBuilder)
            ?: throw IllegalStateException("AudioPolicy.Builder.build() devolvió null")
        val result = AudioManager::class.java
            .getMethod("registerAudioPolicy", policyClass)
            .invoke(audioManager, policy) as Int
        if (result != 0) {
            throw IllegalStateException("No se pudo registrar la política de audio: $result")
        }
        Log.i(TAG, "Loopback AudioPolicy registrada")
    }

    private fun buildMix(rule: Any?, format: AudioFormat): Any {
        val builder = mixBuilderClass
            .getDeclaredConstructor(mixingRuleClass).newInstance(rule)
        mixBuilderClass.getMethod("setFormat", AudioFormat::class.java)
            .invoke(builder, format)
        mixBuilderClass.getMethod("setRouteFlags", Int::class.javaPrimitiveType)
            .invoke(builder, constant(mixClass, "ROUTE_FLAG_LOOP_BACK"))
        return mixBuilderClass.getMethod("build").invoke(builder)
            ?: throw IllegalStateException("AudioMix.Builder.build() devolvió null")
    }

    override fun createTrack(): AudioTrack? = try {
        policyClass.getMethod("createAudioTrackSource", mixClass)
            .invoke(policy, injectionMix) as AudioTrack
    } catch (e: Exception) {
        Log.e(TAG, "createAudioTrackSource falló", e)
        null
    }

    override fun createRecord(): AudioRecord? {
        val mix = captureMix ?: return null
        return try {
            policyClass.getMethod("createAudioRecordSink", mixClass)
                .invoke(policy, mix) as AudioRecord
        } catch (e: Exception) {
            Log.e(TAG, "createAudioRecordSink falló", e)
            null
        }
    }

    override fun close() {
        runCatching {
            AudioManager::class.java
                .getMethod("unregisterAudioPolicy", policyClass)
                .invoke(audioManager, policy)
        }
    }
}
