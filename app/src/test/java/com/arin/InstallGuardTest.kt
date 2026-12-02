package com.arin

import com.arin.design.emphasisEnd
import com.arin.llm.ThinkFilter
import com.arin.terminal.AdbGuard
import com.arin.terminal.DeviceTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phone installs stop after 2 failed tries; signed APKs are found for the Downloads copy. */
class AdbGuardTest {
    @Test fun recognisesInstallAndAdbCommands() {
        assertEquals("install", AdbGuard.kind("adb -s 127.0.0.1:4000 install -r -t /root/files/app.apk"))
        assertEquals("install", AdbGuard.kind("cd /root && adb install-multiple base.apk split.apk"))
        assertEquals("install", AdbGuard.kind("pm install /sdcard/Download/x.apk"))
        assertEquals("pair", AdbGuard.kind("adb pair 127.0.0.1:37000 123456"))
        assertEquals("connect", AdbGuard.kind("adb connect 127.0.0.1:41000"))
        assertEquals("devices", AdbGuard.kind("adb devices -l"))
        assertNull(AdbGuard.kind("apt-get install -y adb"))
        assertNull(AdbGuard.kind("ls /root/files"))
    }

    @Test fun stopsAfterTwoFailedTriesEvenAfterEdits() {
        val g = AdbGuard()
        val cmd = "adb install -r /root/a.apk"
        assertNull(g.check(cmd))
        assertFalse(g.record(cmd, 1, "adb: no devices/emulators found"))
        assertNull(g.check(cmd))
        assertTrue("the second failure reaches the cap", g.record("adb connect 127.0.0.1:5555", 0, "failed to connect to 127.0.0.1:5555"))
        assertNotNull(g.check(cmd))
        assertNotNull(g.check("adb pair 127.0.0.1:1 111111"))
        assertNull("other commands still run", g.check("sed -i 's/a/b/' x.smali"))
        assertTrue(g.exhausted)
    }

    @Test fun anEmptyDeviceListIsAFailure() {
        assertTrue(AdbGuard.noDevice("devices", "List of devices attached\n\n"))
        assertFalse(AdbGuard.noDevice("devices", "List of devices attached\n127.0.0.1:37000\tdevice product:x model:y\n"))
        assertTrue(AdbGuard.noDevice("devices", "List of devices attached\n127.0.0.1:37000\toffline\n"))
    }

    @Test fun successDoesNotCount() {
        val g = AdbGuard()
        repeat(5) { assertFalse(g.record("adb install -r a.apk", 0, "Performing Streamed Install\nSuccess")) }
        assertNull(g.check("adb install -r a.apk"))
    }

    @Test fun findsApkPaths() {
        assertEquals(listOf("/root/files/out/app-signed.apk"), AdbGuard.apkArgs("adb install -r -t '/root/files/out/app-signed.apk'"))
        assertEquals(listOf("build/app.apk"), AdbGuard.apkArgs("adb install build/app.apk && echo ok"))
        assertEquals(listOf("/root/projects/x/app/build/outputs/apk/debug/app-debug.apk"),
            AdbGuard.printedApks("BUILD SUCCESSFUL\nARIN_APK=/root/projects/x/app/build/outputs/apk/debug/app-debug.apk\n"))
        assertTrue(AdbGuard.signs("bash /root/.arin/rebuild-sign.sh /root/files/rea/castle"))
        assertTrue(AdbGuard.signs("apksigner sign --ks k.jks out.apk"))
        assertTrue(AdbGuard.signs("./gradlew assembleDebug"))
        assertFalse(AdbGuard.signs("ls *.apk"))
    }

    @Test fun installFailureIsItsOwnResult() =
        assertEquals(DeviceTest.Kind.INSTALL_FAILED, DeviceTest.parse("ARIN_RESULT INSTALL_FAILED The APK wouldn't install after 2 tries: x").kind)
}

/** The chat renderer and the reasoning filter never drop parts of tags, names or attributes. */
class StreamTextTest {
    private fun italic(t: String): String? = t.indexOfFirst { it == '_' || it == '*' }.takeIf { it >= 0 }
        ?.let { i -> emphasisEnd(t, i).takeIf { it > 0 }?.let { t.substring(i + 1, it) } }

    @Test fun underscoresInNamesAndAttributesAreText() {
        assertNull(italic("""<string name="app_name_1">Arin</string>"""))
        assertNull(italic("""<item id="_1">x</item> and more _text_"""))
        assertNull(italic("snake_case_name"))
        assertNull(italic("a * b * c"))
    }

    @Test fun realEmphasisStillWorks() {
        assertEquals("real italic", italic("this is _real italic_ here"))
        assertEquals("emph", italic("*emph* text"))
    }

    @Test fun reasoningTagWithAttributesIsRemovedWhole() {
        val f = ThinkFilter("test-model-attrs")
        val parts = f.feed("<think id=\"_") + f.feed("1\">secret plan</think>Answer") + f.flush()
        val text = parts.filter { !it.first }.joinToString("") { it.second }
        val thought = parts.filter { it.first }.joinToString("") { it.second }
        assertEquals("Answer", text)
        assertEquals("secret plan", thought)
    }

    @Test fun otherTagsPassThroughUnchanged() {
        val f = ThinkFilter("test-model-other")
        val parts = f.feed("Use <string name=\"a_1\">") + f.feed("x</string>") + f.flush()
        assertEquals("Use <string name=\"a_1\">x</string>", parts.joinToString("") { it.second })
        assertTrue(parts.none { it.first })
    }

    @Test fun cleanRemovesAttributeTags() =
        assertEquals("Answer", ThinkFilter.clean("<think id=\"_1\">plan</think>Answer"))
}
