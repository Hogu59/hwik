package io.github.hogu59.hwik.engine

import java.text.Normalizer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SafePathTest {
    @Test
    fun `상위 폴더와 절대 경로를 없앤다`() {
        assertEquals(listOf("etc", "passwd"), safePath("/etc/passwd"))
        assertEquals(listOf("a.txt"), safePath("../../a.txt"))
        assertEquals(listOf("폴더", "a.txt"), safePath("""폴더\..\a.txt"""))
    }

    @Test
    fun `남는 이름이 없으면 대신할 이름을 쓴다`() {
        for (name in listOf("", ".", "..", "/", "../..", " ")) assertEquals(listOf("untitled"), safePath(name))
    }

    @Test
    fun `저장할 수 없는 글자를 바꾼다`() {
        assertEquals(listOf("a_b_c_.txt"), safePath("a:b\u0000c?.txt"))
        assertTrue('\uD800' !in safePath("깨진\uD800글자.txt").single())
    }

    @Test
    fun `풀어 쓴 한글을 합친다`() {
        assertEquals(listOf("한글.txt"), safePath(Normalizer.normalize("한글.txt", Normalizer.Form.NFD)))
    }

    @Test
    fun `긴 이름은 확장자를 남기고 줄인다`() {
        val name = safePath("가".repeat(200) + "😀".repeat(20) + ".jpeg").single()
        assertTrue(name.encodeToByteArray().size <= 240)
        assertTrue(name.endsWith(".jpeg"))
        assertEquals(name, name.encodeToByteArray().decodeToString())
    }
}
