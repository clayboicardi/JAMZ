package org.akanework.gramophone

import org.junit.Assert.assertEquals
import org.junit.Test
import org.nift4.gramophone.hificore.AudioSystemHiddenApi

/**
 * android.media.AudioSystem.listAudioPorts() gained a port-type argument in Android 17. Looking up
 * only the old signature threw NoSuchMethodException there, which emptied the mix port section of
 * the "Audio signal chain" dialog.
 */
class AudioSystemHiddenApiTest {

    /** Shape of AudioSystem up to Android 16. */
    @Suppress("unused") // called reflectively
    object LegacyAudioSystem {
        @JvmStatic
        fun listAudioPorts(ports: ArrayList<Any?>, generation: IntArray): Int {
            ports.add("legacy")
            generation[0] = 7
            return 0
        }
    }

    /** Shape of AudioSystem since Android 17. */
    @Suppress("unused") // called reflectively
    object Android17AudioSystem {
        @JvmStatic
        fun listAudioPorts(ports: ArrayList<Any?>, generation: IntArray, portType: Int): Int {
            ports.add("portType=$portType")
            generation[0] = 9
            return 0
        }
    }

    private fun call(audioSystem: Class<*>): Pair<List<Any?>, Int> {
        val ports = ArrayList<Any?>()
        val generation = IntArray(1)
        val method = AudioSystemHiddenApi.findListAudioPorts(audioSystem)
        assertEquals(0, AudioSystemHiddenApi.invokeListAudioPorts(method, ports, generation))
        return ports to generation[0]
    }

    @Test
    fun legacySignatureIsStillUsed() {
        assertEquals(listOf("legacy") to 7, call(LegacyAudioSystem::class.java))
    }

    @Test
    fun android17SignatureIsCalledForAllPortTypes() {
        // 0 = every port type, which is what the two-argument version returned
        assertEquals(listOf("portType=0") to 9, call(Android17AudioSystem::class.java))
    }
}
